package dev.deepal.desktop.shell

// C518 托管高德 17.06 自 17 级起可能只刷新标注，底图发白或停在旧帧。
// setMapMaxLevel 接收 Float，但引擎按整数级别限制手势和惯性动画。
private const val kRoadMapMaxLevel = 16

/** 只对车机首页手动浏览生效，离开首页恢复高德原来的缩放范围。 */
internal class HostedMapGesture {
    private var owner: Any? = null
    private var originalMax = 0
    val active: Boolean get() = owner != null

    fun begin(map: Any) {
        val max = maximum(map)
        if (max <= kRoadMapMaxLevel) return
        if (setMaximum(map, kRoadMapMaxLevel)) {
            owner = map
            originalMax = max
        }
    }

    fun restore(map: Any?) {
        val previous = owner
        owner = null
        if (map == null || previous !== map) return
        // 页面切换可能已经替换底图或设置了新范围，不能覆盖新的配置。
        if (maximum(map) == kRoadMapMaxLevel) {
            setMaximum(map, originalMax)
        }
    }

    private fun maximum(map: Any) = map.javaClass.getMethod("getMaxZoomLevel").invoke(map) as Int

    private fun setMaximum(map: Any, level: Int): Boolean {
        val controller = map.javaClass.getMethod("getAMapController").invoke(map) ?: return false
        val id = map.javaClass.getMethod("getEngineID").invoke(map)
        return controller.javaClass.getMethod("setMapMaxLevel", Int::class.javaPrimitiveType, Float::class.javaPrimitiveType)
            .invoke(controller, id, level.toFloat()) == true
    }
}
