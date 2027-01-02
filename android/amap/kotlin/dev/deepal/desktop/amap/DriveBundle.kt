package dev.deepal.desktop.amap

/** 只处理托管驾车页。安装时保留的数据可能包含旧版热更新，不能直接冻结当前版本。 */
internal class DriveBundle {
    enum class State { PINNED, UNAVAILABLE, ROLLBACK }

    private companion object {
        const val kName = "amap_bundle_drive"
        const val kPage = "path://$kName/src/car/trip_navi_page/"
        val scripts = mapOf(
            "Utils/TripNaviMapUtil.js" to "static beginBrowse(",
            "Utils/TripNaviViewSizeConfigUtil.js" to "static getHeaderLeft(",
            "Utils/TripNaviWidgetVisibleUtil.js" to "moreBtn:!1,tmcLightBar:!1,ipSkin:!1",
            "Event/TripNaviStateEyrieEventManager.js" to "deepal.desktop.route', ok ? JSON.stringify(",
            "Components/navi_pro_view/slide/bottom/eta/TripNaviBottomBarEta.jsx.js" to "deepal.desktop.energy",
        )
    }

    private var rollbackRequested = false

    fun pin(
        read: (String) -> ByteArray?,
        freeze: (String) -> String?,
        rollback: (String) -> Unit,
    ): State {
        for ((file, marker) in scripts) {
            val source = read(kPage + file)?.decodeToString()
            if (source.isNullOrBlank() || !source.contains("TripNavi")) return State.UNAVAILABLE
            if (marker !in source) {
                // 17.06 Ajx3Rollback 的单包协议。只排队回退，不在行车中重启进程或清除其他缓存。
                if (!rollbackRequested) {
                    val id = System.currentTimeMillis() / 1000
                    rollback("""{"id":$id,"restart_type":2,"rollback_all":0,"value":["$kName"]}""")
                    rollbackRequested = true
                }
                return State.ROLLBACK
            }
        }
        return if (freeze(kName).isNullOrBlank()) State.UNAVAILABLE else State.PINNED
    }
}
