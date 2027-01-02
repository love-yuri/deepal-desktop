package dev.deepal.desktop.amap

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.autonavi.common.model.POI
import dev.deepal.desktop.Native
import dev.deepal.desktop.core.CardKey
import dev.deepal.desktop.core.Channel
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.lang.reflect.Proxy
import java.util.Locale

/** 仅供内置高德的地图点选入口调用。先展示本地点，再按同一 POI 的 ID 补齐信息。 */
internal object MapPoint {
    private const val kTag = "MapPoint"
    private const val kUnavailable = "不可用"
    private val main = Handler(Looper.getMainLooper())
    private var sequence = 0
    private data class Detail(val poi: POI, val hours: String?)

    @JvmStatic
    fun show(point: POI?) {
        if (point == null) return
        main.post {
            val request = ++sequence
            val id = point.id.orEmpty()
            val position = point.point?.let {
                val lat = it.latitude
                val lon = it.longitude
                if (lat in -90.0..90.0 && lon in -180.0..180.0) {
                    String.format(Locale.ROOT, "%.5f°, %.5f°", lat, lon)
                } else null
            }
            val name = point.name.orEmpty().trim().ifBlank { if (position != null) "地图选点" else kUnavailable }
            val address = point.addr.orEmpty().trim().ifBlank { position ?: kUnavailable }
            val lookup = id.isNotBlank()
            val hours = if (lookup) "查询中…" else kUnavailable
            publish(CardKey.MAP_POINT, request, name, address, hours)
            if (!lookup) return@post

            var done = false
            fun complete(result: Detail?) {
                if (done || sequence != request) return
                done = true
                val detail = result?.poi
                Log.i(kTag, "地点查询 matched=${detail != null} address=${!detail?.addr.isNullOrBlank()} hours=${result?.hours != null}")
                publish(CardKey.MAP_POINT_DETAIL, request,
                    detail?.name?.trim().orEmpty().ifBlank { name },
                    detail?.addr?.trim().orEmpty().ifBlank { address },
                    result?.hours ?: kUnavailable)
            }
            main.postDelayed({ complete(null) }, 4000)
            runCatching { query(id) { result -> main.post { complete(result) } } }
                .onFailure { Log.w(kTag, "地点查询不可用", it); complete(null) }
        }
    }

    /** 17.06 的外部 POI 只保留部分字段。原始响应保存在 PoiSearchResult.A，仅取当前 ID 的营业时间。 */
    private fun openingHours(data: Any, point: POI): String? {
        val raw = data.javaClass.getField("A").get(data) as? String
        val list = raw?.takeIf { it.isNotBlank() }?.let { JSONObject(it).optJSONArray("poi_list") }
        val entry = list?.let { items ->
            (0 until items.length()).asSequence().mapNotNull { items.optJSONObject(it) }
                .firstOrNull { it.optString("id") == point.id }
        }
        val deep = entry?.optJSONObject("deepinfo")
        val sources = listOfNotNull(entry, entry?.optJSONObject("business"), entry?.optJSONObject("biz_ext"),
            deep, deep?.optJSONObject("business"), deep?.optJSONObject("biz_ext"))
        val fields = listOf("opentime_display", "opentime_today", "opentime_week", "open_time", "opentime",
            "openTime", "business_hours", "businessTime")
        for (field in fields) {
            val text = (sources.firstNotNullOfOrNull { it.opt(field) as? String }
                ?: point.poiExtra?.get(field) as? String)?.trim() ?: continue
            // 不展示编码、时间戳和营业状态，也不根据类别推测营业时间。
            if (text.contains(':') || text.contains('：') || text.contains("全天") || text.contains("24小时")) {
                if (!text.startsWith("{") && !text.startsWith("[")) return text
            }
        }
        return null
    }

    /** 同高德 17.06 的 AjxModuleSearch.poiSelectSearch，保留原始服务的权限、缓存和网络策略。 */
    private fun query(id: String, callback: (Detail?) -> Unit) {
        val manager = Class.forName("com.autonavi.wing.BundleServiceManager").getMethod("getInstance").invoke(null)
        val service = Class.forName("com.amap.bundle.searchservice.api.ISearchService")
        val api = manager.javaClass.getMethod("getBundleService", Class::class.java).invoke(manager, service)
        val request = Class.forName("com.amap.bundle.searchservice.service.search.param.ex.CommonPoiInfoResquest")
        val params = service.getMethod("createInfoliteParam", request.superclass)
            .invoke(api, request.getConstructor(String::class.java).newInstance(id))
        val listener = Class.forName("com.amap.bundle.searchservice.api.SearchBaseCallback")
        val proxy = Proxy.newProxyInstance(listener.classLoader, arrayOf(listener)) { self, method, args ->
            when (method.name) {
                "equals" -> self === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(self)
                "toString" -> kTag
                "callback" -> {
                    val result = runCatching {
                        val data = args?.firstOrNull() ?: return@runCatching null
                        val info = data.javaClass.getField("y").get(data) ?: return@runCatching null
                        val points = info.javaClass.getField("A").get(info) as? List<*>
                        val point = points?.filterIsInstance<POI>()?.firstOrNull { it.id == id }
                            ?: return@runCatching null
                        Detail(point, runCatching { openingHours(data, point) }.getOrNull())
                    }.onFailure { Log.w(kTag, "无法读取高德地点", it) }.getOrNull()
                    callback(result)
                    null
                }
                "error" -> { callback(null); null }
                else -> null
            }
        }
        val param = Class.forName("com.autonavi.bundle.entity.search.InfoliteParam")
        service.getMethod("infoliteSearchEx", param, Int::class.javaPrimitiveType, listener)
            .invoke(api, params, 2, proxy)
    }

    private fun publish(key: Int, request: Int, name: String, address: String, hours: String) {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { stream ->
            stream.writeInt(request)
            for (field in listOf(name, address, hours)) {
                val bytes = field.replace('\n', ' ').replace('\r', ' ').toByteArray()
                stream.writeInt(bytes.size)
                stream.write(bytes)
            }
        }
        Native.publishBlob(Channel.CARD, key, out.toByteArray())
    }
}
