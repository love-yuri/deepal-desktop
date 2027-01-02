package dev.deepal.desktop.amap

/** 在开发机上检查锁定、覆盖安装遗留更新和加载未完成这三种情况。 */
fun main() {
    val page = "path://amap_bundle_drive/src/car/trip_navi_page/"
    val camera = "Utils/TripNaviMapUtil.js"
    val scripts = mutableMapOf(
        camera to "TripNavi static beginBrowse(",
        "Utils/TripNaviViewSizeConfigUtil.js" to "TripNavi static getHeaderLeft(",
        "Utils/TripNaviWidgetVisibleUtil.js" to "TripNavi moreBtn:!1,tmcLightBar:!1,ipSkin:!1",
        "Event/TripNaviStateEyrieEventManager.js" to "TripNavi deepal.desktop.route', ok ? JSON.stringify(",
        "Components/navi_pro_view/slide/bottom/eta/TripNaviBottomBarEta.jsx.js" to "TripNavi deepal.desktop.energy",
    )
    val drive = DriveBundle()
    val freezes = mutableListOf<String>()
    val rollbacks = mutableListOf<String>()
    fun pin(result: String? = "bundle") = drive.pin(
        { path -> scripts[path.removePrefix(page)]?.encodeToByteArray() },
        { name -> freezes.add(name); result },
        { rollbacks.add(it) },
    )

    val header = "Utils/TripNaviViewSizeConfigUtil.js"
    val original = scripts.remove(header)!!
    check(pin() == DriveBundle.State.UNAVAILABLE)
    scripts[header] = "not ready"
    check(pin() == DriveBundle.State.UNAVAILABLE)
    check(freezes.isEmpty() && rollbacks.isEmpty())
    scripts[header] = original
    check(pin(null) == DriveBundle.State.UNAVAILABLE)
    check(pin() == DriveBundle.State.PINNED)
    check(freezes == listOf("amap_bundle_drive", "amap_bundle_drive"))
    for ((name, source) in scripts.toMap()) {
        scripts[name] = when (name) {
            camera -> "TripNavi deepal.desktop.followZoom"
            "Event/TripNaviStateEyrieEventManager.js" -> "TripNavi ajx.broadcast('deepal.desktop.route','stop')"
            else -> "TripNavi default"
        }
        check(pin() == DriveBundle.State.ROLLBACK)
        scripts[name] = source
    }
    check(freezes.size == 2)
    val request = rollbacks.single()
    check(request.contains(""""value":["amap_bundle_drive"]"""))
    check(request.contains(""""rollback_all":0"""))
    check(request.contains(""""restart_type":2"""))
    check(pin() == DriveBundle.State.PINNED)
    println("DriveBundle OK")
}
