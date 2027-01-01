package dev.deepal.desktop.amap

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.autonavi.minimap.ajx3.Ajx
import org.json.JSONArray

/** 仅在托管高德内观察实车驾车引导。没有向车端发布的实现，也不把收到数据当作智驾已接收。 */
internal class GuideRouteObserver : AutoCloseable {
    private companion object {
        const val kTag = "GuideRoute"
        const val kEvent = "deepal.desktop.route"
    }

    private val main = Handler(Looper.getMainLooper())
    private var deadline = 0L
    private val timeout = Runnable {
        synchronized(this) {
            if (SystemClock.uptimeMillis() >= deadline) clear("引导信息超时")
        }
    }
    private var closed = false
    private var current: Pair<GuideRoute, GuideProgress>? = null
    private var lastFailure: String? = null
    private var updates = 0
    private val bus = Ajx.l()
    private val listener = Ajx.BroadcastReceiver { _, values ->
        receive(values?.singleOrNull() as? String)
    }

    init {
        bus.b(kEvent, listener)
        Log.i(kTag, "已监听高德主路线，仅本机校验")
    }

    @Synchronized
    private fun receive(value: String?) {
        if (closed) return
        if (value == "stop") return clear("结束引导")
        runCatching {
            check(value != null && value.length <= 128) { "引导消息无效" }
            val info = JSONArray(value)
            check(info.length() == 5) { "引导字段不完整" }
            val progress = GuideProgress(info[0], info[1], info[2], info[3], if (info.isNull(4)) null else info[4])
            val previous = current?.first
            val route = if (previous == null || previous.pathId != progress.pathId.toLong() ||
                previous.metres != progress.metres || SystemClock.uptimeMillis() >= deadline) {
                clear("主路线切换")
                val next = GuideRoute.read(progress)
                val links = next.segments.sumOf { it.links.size }
                val points = next.segments.sumOf { s -> s.links.sumOf { it.lonLat.size / 2 } }
                Log.i(kTag, "主路线已读取 segments=${next.segments.size} links=$links points=$points")
                next
            } else previous
            current = route to progress
            lastFailure = null
            updates++
            main.removeCallbacks(timeout)
            deadline = SystemClock.uptimeMillis() + 5000L
            main.postAtTime(timeout, deadline)
        }.onFailure {
            clear("数据不可用")
            val reason = if (it is IllegalStateException) it.message else it.javaClass.simpleName
            if (lastFailure != reason) Log.w(kTag, "跳过本次引导：$reason")
            lastFailure = reason
        }
    }

    private fun clear(reason: String) {
        main.removeCallbacks(timeout)
        if (current != null) Log.i(kTag, "$reason，已释放路线 updates=$updates")
        current = null
        updates = 0
    }

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            clear("托管结束")
        }
        runCatching { bus.F(kEvent, listener) }.onFailure { Log.w(kTag, "移除引导监听失败", it) }
    }
}
