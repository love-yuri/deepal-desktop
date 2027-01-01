package dev.deepal.desktop.amap.carlink

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPOutputStream

/** 把车机 GBL 的消息转换为宿主 17.06 规划页接收的路线。只在互联引擎的工作线程调用。 */
internal object CarLinkRoute {
    // 同一个 URI 需要分别经过 Messenger 和 ActivityManager，给 Binder 的其他数据留出空间。
    private const val kMaxUriChars = 240_000

    private class Poi(val lat: Double, val lon: Double, val name: String, val id: String)

    private fun Any?.text(key: String) = Gbl.text(Gbl.field(this, key))
    private fun Any?.items(key: String) = (Gbl.field(this, key) as? List<*>).orEmpty()
    private fun Any?.points(key: String) = Gbl.field(this, key).items("points")
    private fun Any?.hasLinks() = items("paths").let { paths ->
        paths.isNotEmpty() && paths.all { it.items("id").isNotEmpty() }
    }

    fun parse(message: Any, userId: String, lookup: (Long) -> Any?): CarLinkPlan? {
        val recipient = message.text("userId")
        if (userId.isEmpty() || (recipient.isNotEmpty() && recipient != userId)) return null
        val content = Gbl.field(message, "content") ?: return null
        val kind = message.javaClass.simpleName
        val messageId = Gbl.long(Gbl.field(message, "messageId"), 0L)
        val id = message.text("id").ifEmpty { if (messageId > 0L) messageId.toString() else "" }
        val sentAt = parseTime(Gbl.field(message, "createTime")).takeIf { it > 0L }
            ?: parseTime(Gbl.field(message, "sendTime"))

        return when (kind) {
            "AimRoutePushMsg" -> {
                val inline = Gbl.field(content, "path")
                // 消息中可能只有索引。GBL 的默认 path 也是非空对象，要看其中是否真的带了路段。
                val path = if (inline.hasLinks()) inline else {
                    val key = messageId.takeIf { it > 0 } ?: id.toLongOrNull()?.takeIf { it > 0 }
                    key?.let { runCatching { lookup(it) }.getOrNull() }
                }
                restore(content, path, id, sentAt) ?: unavailable()
            }
            "DestinationPushMsg" -> {
                val poi = Gbl.field(content, "endPoi")
                val end = point(Gbl.field(poi, "poiLoc"), poi) ?: return null
                val via = content.items("midPois").map { point(Gbl.field(it, "poiLoc"), it) ?: return unavailable() }
                plan(null, end, via, null, id, sentAt)
            }
            "AimPoiPushMsg" -> {
                // 此类消息用百万分之一度整数，其余类型已经是高德坐标。
                val end = point(content, scale = 1e6) ?: return null
                plan(null, end, emptyList(), null, id, sentAt)
            }
            else -> null
        }
    }

    private fun unavailable() = CarLinkPlan("", null, true, "")

    private fun point(raw: Any?, info: Any? = raw, scale: Double = 1.0): Poi? {
        val lat = Gbl.decimal(Gbl.field(raw, "lat")) / scale
        val lon = Gbl.decimal(Gbl.field(raw, "lon")) / scale
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || (lat == 0.0 && lon == 0.0)) return null
        val name = info.text("name").ifEmpty { raw.text("poiName") }
        val poiId = info.text("poiId").ifEmpty { raw.text("poiId") }.ifEmpty { raw.text("poiID") }
        return Poi(lat, lon, name, poiId)
    }

    private fun restore(content: Any, path: Any?, id: String, sentAt: Long): CarLinkPlan? {
        val paths = path.items("paths")
        if (paths.isEmpty()) return null
        val params = Gbl.field(content, "routeParam")
        val naviId = content.text("naviId").ifEmpty { params.text("naviId") }
        val starts = path.points("startPoints").ifEmpty { params.items("startPoints") }
        val ends = path.points("endPoints").ifEmpty { params.items("endPoints") }
        // idx=0 是显示点，其余为各候选路径的道路投影点，不能把后者当作额外途经点。
        fun display(points: List<*>) = points.firstOrNull { Gbl.integer(Gbl.field(it, "idx")) == 0 } ?: points.firstOrNull()
        val start = point(display(starts), Gbl.field(params, "location")) ?: return null
        val end = point(display(ends), Gbl.field(params, "destination")) ?: return null
        val viaInfo = Gbl.field(path, "routeViaPoints")
        val viaPoints = path.points("viaPoints").ifEmpty { params.items("viaPoints") }
        val via = viaInfo.items("display_points").ifEmpty { params.items("routeViaPoints") }.ifEmpty {
            viaPoints.filter { Gbl.integer(Gbl.field(it, "idx"), 0) == 0 }.ifEmpty { viaPoints }
        }.map { point(it) ?: return null }

        val route = JSONObject()
            .put("type", "phone_car_share")
            .put("encoder_version", "5.1")
            // 取自宿主 RouteRestoreEvent。引擎版本与 APK 版本不同，缺失时起点处可能少一个路段。
            .put("sdk_vers", "17.06.0.1891")
            .put("brief", 1)
            .put("data_source", "0")
            .put("req_source", "hicar-plan")
            .put("start", encodePoints(starts) ?: return null)
            .put("end", (encodePoints(ends) ?: return null).put("name", end.name))
            .put("paths", encodePaths(paths) ?: return null)
            .put("navi_id", naviId)
        params.text("contentOption").takeIf { it.isNotBlank() }?.let { route.put("content_options", it) }
        if (via.isNotEmpty()) {
            val projections = viaInfo.items("path_project_points")
            if (projections.isEmpty() && viaPoints.isNotEmpty()) {
                route.put("via", encodePoints(viaPoints) ?: return null)
            } else {
                route.put("via_info", encodeVia(via, projections) ?: return null)
            }
        }
        // PlanCarAgent 会将外层对象转为 restoreParam，里面的 route 要保留为 JSON 字符串。
        val restore = JSONObject().put("naviId", naviId).put("route", route.toString())
        return plan(start, end, via, restore, id, sentAt)
    }

    private fun encodePoints(points: List<*>): JSONObject? {
        val result = JSONArray()
        for (raw in points) {
            if (point(raw) == null) return null
            result.put(JSONObject()
                .put("idx", Gbl.integer(Gbl.field(raw, "idx"), 0))
                .put("type", Gbl.integer(Gbl.field(raw, "type"), 0))
                .put("lon", raw.text("lon"))
                .put("lat", raw.text("lat")))
        }
        return JSONObject().put("points", result)
    }

    private fun encodeVia(via: List<Poi>, projections: List<*>): JSONObject? {
        val display = JSONArray()
        for (poi in via) {
            display.put(JSONObject().put("lon", poi.lon).put("lat", poi.lat)
                .put("poi_id", poi.id).put("poi_name", poi.name))
        }
        val paths = JSONArray()
        for (projection in projections) {
            val points = JSONArray()
            for (raw in projection.items("via_proj_info")) {
                if (point(raw) == null) return null
                points.put(JSONObject().put("link_id", raw.text("link_id"))
                    .put("lon", raw.text("lon")).put("lat", raw.text("lat")))
            }
            paths.put(JSONObject().put("path_idx", Gbl.integer(Gbl.field(projection, "path_idx"))).put("via_proj_info", points))
        }
        return JSONObject().put("display_points", display).put("path_project_points", paths)
    }

    private fun encodePaths(paths: List<*>): JSONArray? {
        val result = JSONArray()
        for (path in paths) {
            // 17.06 的 id_gzip 是按原顺序逗号拼接后 gzip + Base64 的文本。
            // 首项可超过 2^53，后续可能是有符号差值或零，不能转 Double、排序或去重。
            val ids = path.items("id")
            if (ids.isEmpty() || ids.any { it !is String || it.isBlank() }) return null
            val raw = ids.joinToString(",").toByteArray(Charsets.UTF_8)
            val buffer = ByteArrayOutputStream()
            GZIPOutputStream(buffer).use { it.write(raw) }
            val compressed = JSONObject().put("org_len", raw.size.toString())
                .put("id", Base64.encodeToString(buffer.toByteArray(), Base64.NO_WRAP))
            result.put(JSONObject().put("id_mode", Gbl.integer(Gbl.field(path, "id_mode"), 0)).put("id_gzip", compressed))
        }
        return result
    }

    private fun plan(start: Poi?, end: Poi, via: List<Poi>, restore: JSONObject?, id: String, sentAt: Long): CarLinkPlan {
        val uri = Uri.Builder().scheme("amapuri").authority("route").path("/plan/")
            .appendQueryParameter("sourceApplication", "deepal")
            .appendQueryParameter("dev", "0")
            .appendQueryParameter("t", "0")
        fun addPoint(prefix: String, poi: Poi) {
            uri.appendQueryParameter(prefix + "lat", poi.lat.toString())
            uri.appendQueryParameter(prefix + "lon", poi.lon.toString())
            uri.appendQueryParameter(prefix + "name", poi.name)
            if (poi.id.isNotEmpty()) uri.appendQueryParameter(prefix + "id", poi.id)
        }
        if (start != null) addPoint("s", start)
        addPoint("d", end)
        if (via.isNotEmpty()) {
            val names = via.mapIndexed { i, p -> p.name.ifBlank { "途经点" + (i + 1) }.replace('|', '｜') }
            uri.appendQueryParameter("vian", via.size.toString())
                .appendQueryParameter("vialons", via.joinToString("|") { it.lon.toString() })
                .appendQueryParameter("vialats", via.joinToString("|") { it.lat.toString() })
                .appendQueryParameter("vianames", names.joinToString("|"))
            if (via.any { it.id.isNotEmpty() }) uri.appendQueryParameter("viaids", via.joinToString("|") { it.id })
        }
        if (restore != null) {
            val params = JSONObject().put("deepalCarLink", true).put("routeInfo", restore)
            // PlanPageLoader 看到 %xx 会额外 decodeURIComponent 一次。先用 JSON 转义保护地名中的百分号。
            uri.appendQueryParameter("schemeParams", params.toString().replace("%", "\\u0025"))
        }
        val scheme = uri.build().toString()
        if (scheme.length > kMaxUriChars) return unavailable()
        // 同一秒发来相同终点的不同路线也要能切换。缓存只保存短键，不持有路径或原始坐标。
        val key = if (id.isEmpty() && sentAt == 0L) "" else id + ":" + sentAt + ":" + scheme.hashCode()
        return CarLinkPlan(end.name, scheme, restore != null, key)
    }

    /** 解析消息里的时间字段（秒/毫秒数字或常见日期字符串），失败返回 0。 */
    private fun parseTime(value: Any?): Long {
        if (value == null) {
            return 0L
        }
        if (value is Number) {
            val raw = value.toLong()
            return if (raw in 1L until 1_000_000_000_000L) raw * 1000L else raw.coerceAtLeast(0L)
        }
        val text = value as? String ?: return 0L
        if (text.isEmpty()) {
            return 0L
        }
        text.toLongOrNull()?.let { raw ->
            return if (raw in 1L until 1_000_000_000_000L) raw * 1000L else raw.coerceAtLeast(0L)
        }
        for (pattern in arrayOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX")) {
            try {
                val format = SimpleDateFormat(pattern, Locale.ROOT)
                format.isLenient = false
                format.timeZone = TimeZone.getTimeZone("Asia/Shanghai")
                val position = ParsePosition(0)
                val date = format.parse(text, position) ?: continue
                if (position.index == text.length) {
                    return date.time
                }
            } catch (_: Exception) {
            }
        }
        return 0L
    }
}
