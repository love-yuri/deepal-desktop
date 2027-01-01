package dev.deepal.desktop.amap.carlink

import android.net.Uri
import android.os.Parcel
import android.util.Base64
import org.json.JSONObject
import java.util.zip.GZIPInputStream

/** 在 Android 上用随包的 GBL 模型、真实 Parcel 和 Uri 验证推送到规划页的转换，不启动账号或导航服务。 */
private fun model(name: String, vararg values: Pair<String, Any>) = Gbl.create(name).also { obj ->
    for ((key, value) in values) Gbl.assign(obj, key, value)
}

private fun point(idx: Int, lon: String) = model("aosclient.model.RoutepathrestorationPointInfo",
    "idx" to idx, "lon" to lon, "lat" to "39.900010")

private fun path(vararg ids: String) = model("aosclient.model.RoutepathrestorationPathsInfo",
    "id_mode" to 1, "id" to arrayListOf(*ids))

private fun transit(plan: CarLinkPlan): CarLinkPlan {
    val parcel = Parcel.obtain()
    try {
        parcel.writeBundle(plan.toBundle())
        parcel.setDataPosition(0)
        return CarLinkPlan.fromBundle(checkNotNull(parcel.readBundle()))
    } finally {
        parcel.recycle()
    }
}

private fun links(route: JSONObject, index: Int): String {
    val entry = route.getJSONArray("paths").getJSONObject(index)
    check(entry.getInt("id_mode") == 1)
    val gzip = entry.getJSONObject("id_gzip")
    val bytes = Base64.decode(gzip.getString("id"), Base64.DEFAULT)
    val raw = GZIPInputStream(bytes.inputStream()).use { it.readBytes() }
    check(gzip.getString("org_len") == raw.size.toString())
    return raw.toString(Charsets.UTF_8)
}

private fun restored(uri: Uri): JSONObject {
    check(uri.scheme == "amapuri" && uri.host == "route" && uri.path == "/plan/")
    check(uri.getQueryParameter("dev") == "0")
    val params = checkNotNull(uri.getQueryParameter("schemeParams"))
    check(!Regex("%[A-Fa-f0-9]{2}").containsMatchIn(params))
    val obj = JSONObject(params)
    check(obj.getBoolean("deepalCarLink"))
    val info = obj.getJSONObject("routeInfo")
    val route = JSONObject(info.getString("route"))
    check(info.getString("naviId") == "test-route" && route.getString("navi_id") == "test-route")
    check(route.getString("sdk_vers") == "17.06.0.1891")
    return route
}

fun main() {
    val user = "test"
    val message = model("user.msgpush.model.AimRoutePushMsg", "messageId" to 98L,
        "userId" to user, "createTime" to "1700000000")
    val content = checkNotNull(Gbl.field(message, "content"))
    val params = checkNotNull(Gbl.field(content, "routeParam"))
    val inline = checkNotNull(Gbl.field(content, "path"))
    val ids = arrayOf("5121408961842512724", "-1468878815222", "0", "1", "1")
    val endName = "A | B + 10%25 & #目的地"
    Gbl.assign(params, "naviId", "test-route")
    Gbl.assign(Gbl.field(params, "destination")!!, "name", endName)
    Gbl.assign(Gbl.field(params, "destination")!!, "poiId", "dest")
    Gbl.assign(params, "startPoints", arrayListOf(point(1, "116.100123"), point(0, "116.1")))
    Gbl.assign(params, "endPoints", arrayListOf(point(0, "116.6"), point(1, "116.600123")))
    Gbl.assign(inline, "paths", arrayListOf(path(*ids), path("5121408961842512725", "-1")))
    val details = checkNotNull(Gbl.field(inline, "routeViaPoints"))
    val first = model("aosclient.model.RouteDisplayPoints", "poiName" to "一|二", "poiID" to "mid",
        "lat" to "39.9", "lon" to "116.3")
    val second = model("aosclient.model.RouteDisplayPoints", "lat" to "39.91", "lon" to "116.4")
    Gbl.assign(details, "display_points", arrayListOf(first, second))
    val project = model("aosclient.model.RouteViaProjInfo", "link_id" to ids[0], "lat" to "39.902", "lon" to "116.302")
    Gbl.assign(details, "path_project_points", arrayListOf(model("aosclient.model.RoutePathProjectPoints",
        "path_idx" to 1, "via_proj_info" to arrayListOf(project, project))))

    var lookups = 0
    fun read() = checkNotNull(CarLinkRoute.parse(message, user) { key ->
        check(key == 98L)
        lookups++
        inline
    })
    val result = transit(read())
    check(lookups == 0 && result.restore && result.name == endName)
    val uri = Uri.parse(result.scheme!!)
    check(uri.getQueryParameter("dname") == endName && uri.getQueryParameter("did") == "dest")
    check(uri.getQueryParameter("slon") == "116.1" && uri.getQueryParameter("dlon") == "116.6")
    check(uri.getQueryParameter("vialons") == "116.3|116.4")
    check(uri.getQueryParameter("vianames") == "一｜二|途经点2")
    val route = restored(uri)
    check(links(route, 0) == ids.joinToString(",") && links(route, 1) == "5121408961842512725,-1")
    check(route.getJSONObject("end").getString("name") == endName)
    check(route.getJSONObject("start").getJSONArray("points").length() == 2)
    val via = route.getJSONObject("via_info")
    check(via.getJSONArray("display_points").getJSONObject(0).getString("poi_id") == "mid")
    check(via.getJSONArray("path_project_points").getJSONObject(0).getJSONArray("via_proj_info")
        .getJSONObject(0).getString("link_id") == ids[0])
    check(result.dedup == read().dedup && result.dedup.contains("1700000000000"))
    Gbl.assign(content, "path", model("user.msgpush.model.RoutepathrestorationPathInfo"))
    check(CarLinkRoute.parse(message, "other") { error("不应查询其他账号") } == null)
    check(read().dedup == result.dedup && lookups == 1)
    Gbl.assign(Gbl.field(content, "path")!!, "paths", arrayListOf(path()))
    check(read().dedup == result.dedup && lookups == 2)
    Gbl.assign(inline, "paths", arrayListOf(path(ids[0], "2")))
    check(read().dedup != result.dedup)
    check(CarLinkRoute.parse(message, user) { null }?.scheme == null)
    check(CarLinkRoute.parse(message, user) { error("查询不可用") }?.scheme == null)
    Gbl.assign(params, "endPoints", arrayListOf(point(0, "NaN")))
    check(read().scheme == null)

    val poiMsg = model("user.msgpush.model.AimPoiPushMsg")
    val poi = checkNotNull(Gbl.field(poiMsg, "content"))
    Gbl.assign(poi, "lon", 116100000)
    Gbl.assign(poi, "lat", 39900000)
    val place = transit(checkNotNull(CarLinkRoute.parse(poiMsg, user) { null }))
    check(!place.restore && place.dedup.isEmpty())
    val link = Uri.parse(place.scheme!!)
    check(link.getQueryParameter("schemeParams") == null && link.getQueryParameter("dev") == "0")
    check(link.getQueryParameter("dlon") == "116.1" && link.getQueryParameter("dlat") == "39.9")
    val dest = model("user.msgpush.model.DestinationPushMsg")
    val destInfo = checkNotNull(Gbl.field(dest, "content"))
    fun poiAt(name: String, longitude: Double): Any {
        val obj = model("user.msgpush.model.MsgPoiInfo", "name" to name)
        val loc = checkNotNull(Gbl.field(obj, "poiLoc"))
        Gbl.assign(loc, "lon", longitude)
        Gbl.assign(loc, "lat", 39.9)
        return obj
    }
    Gbl.assign(destInfo, "endPoi", poiAt("终点", 116.8))
    Gbl.assign(destInfo, "midPois", arrayListOf(poiAt("甲", 116.2), poiAt("乙", 116.5)))
    val destination = checkNotNull(CarLinkRoute.parse(dest, user) { null })
    check(!destination.restore && Uri.parse(destination.scheme!!).getQueryParameter("vianames") == "甲|乙")
    println("CarLinkRouteTest OK")
}
