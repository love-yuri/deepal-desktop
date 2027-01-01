package dev.deepal.desktop.amap

import android.animation.ValueAnimator
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.autonavi.minimap.ajx3.Ajx

/** 普通跟车只替换缩放动画。车位、朝向和俯角仍由高德导航引擎控制。 */
internal class FollowZoom : AutoCloseable {
    private companion object {
        const val kEvent = "deepal.desktop.followZoom"
        // 17.06 的回车命令异步提交。等首帧开始后再交给同一引擎，避免被回车动画覆盖。
        const val kStartDelay = 96L
    }

    private val main = Handler(Looper.getMainLooper())
    private val bus = Ajx.l()
    private val mapTool by lazy { Class.forName("com.autonavi.map.fragmentcontainer.page.DoNotUseTool") }
    @Volatile private var closed = false
    private val receiver = Ajx.BroadcastReceiver { _, args ->
        val zoom = (args?.singleOrNull() as? String)?.toFloatOrNull()
        // 新手势、全览、车道级或离开导航均撤销待执行的回车。已开始的动画由引擎随手势打断。
        main.removeCallbacksAndMessages(null)
        if (!closed && zoom != null && zoom in 16f..20f) {
            main.postDelayed({ if (!closed) restore(zoom) }, kStartDelay)
        }
    }

    init {
        bus.b(kEvent, receiver)
    }

    private fun restore(zoom: Float) {
        runCatching {
            val map = mapTool.getMethod("getMapView").invoke(null) ?: return
            val type = map.javaClass
            val float = Float::class.javaPrimitiveType
            if (ValueAnimator.areAnimatorsEnabled()) {
                type.getMethod("animateZoomTo", float).invoke(map, zoom)
            } else {
                type.getMethod("finishAnimations").invoke(map)
                type.getMethod("setMapLevel", float).invoke(map, zoom)
            }
        }.onFailure { Log.w("FollowZoom", "沿用高德跟车动画", it) }
    }

    override fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
        runCatching { bus.F(kEvent, receiver) }.onFailure { Log.w("FollowZoom", "移除缩放监听失败", it) }
    }
}
