package dev.deepal.desktop.amap

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.autonavi.minimap.ajx3.Ajx
import org.json.JSONArray

/** 仅在托管高德内观察实车驾车引导，并把当前主路线和进度交给进程内发布器。 */
internal class GuideRouteObserver(
    private val output: GuideSession.Output? = null,
) : AutoCloseable, GuideSession.Output {
    private companion object {
        const val kTag = "GuideRoute"
        const val kEvent = "deepal.desktop.route"
    }

    private val main = Handler(Looper.getMainLooper())
    private val session = GuideSession(GuideRoute.Companion::read, this)
    private val timeout = Runnable {
        synchronized(this) {
            session.expire(SystemClock.elapsedRealtime())
        }
    }
    private var closed = false
    private var lastFailure: String? = null
    private var sequence = 0
    private var updates = 0
    private var shape = ""
    private class Snapshot(val status: String, val at: Long)
    @Volatile private var snapshot = Snapshot("guide=waiting", 0L)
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
        if (value == "stop") {
            clear(GuideSession.End.STOP)
            if (snapshot.status == "guide=waiting") snapshot = Snapshot("guide=inactive", 0L)
            return
        }
        var stage = "payload"
        runCatching {
            check(value != null && value.length <= 512) { "引导消息无效" }
            val info = JSONArray(value)
            check(info.length() in 5..11) { "引导字段不完整" }
            stage = "progress"
            val extra = { index: Int -> if (index < info.length() && !info.isNull(index)) info[index] else null }
            val progress = GuideProgress(
                info[0], info[1], info[2], info[3], if (info.isNull(4)) null else info[4],
                extra(5), extra(6), extra(7), extra(8), extra(9), extra(10),
            )
            stage = "route"
            session.accept(progress, SystemClock.elapsedRealtime())
            lastFailure = null
            main.removeCallbacks(timeout)
            main.postDelayed(timeout, (session.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        }.onFailure {
            clear(GuideSession.End.INVALID)
            val reason = if (it is IllegalStateException) it.message else it.javaClass.simpleName
            snapshot = Snapshot("guide=invalid stage=$stage sequence=$sequence reason=$reason", snapshot.at)
            if (lastFailure != reason) Log.w(kTag, "跳过本次引导：$reason")
            lastFailure = reason
        }
    }

    override fun onRoute(route: GuideRoute, progress: GuideProgress) {
        sequence++
        val links = route.segments.sumOf { it.links.size }
        val points = route.segments.sumOf { s -> s.links.sumOf { it.lonLat.size / 2 } }
        shape = "segments=${route.segments.size} links=$links points=$points"
        Log.i(kTag, "主路线已读取 $shape sequence=$sequence")
        updates++
        snapshot = Snapshot("guide=active sequence=$sequence $shape updates=$updates", SystemClock.elapsedRealtime())
        notifyOutput { onRoute(route, progress) }
    }

    override fun onProgress(progress: GuideProgress) {
        updates++
        snapshot = Snapshot("guide=active sequence=$sequence $shape updates=$updates", SystemClock.elapsedRealtime())
        notifyOutput { onProgress(progress) }
    }

    override fun onEnd(reason: GuideSession.End, updates: Int) {
        snapshot = Snapshot("guide=ended reason=$reason sequence=$sequence $shape updates=$updates", snapshot.at)
        Log.i(kTag, "$reason，已释放路线 updates=$updates sequence=$sequence")
        this.updates = 0
        notifyOutput { onEnd(reason, updates) }
    }

    private fun notifyOutput(block: GuideSession.Output.() -> Unit) {
        val target = output ?: return
        runCatching { target.block() }.onFailure { Log.w(kTag, "路线发布回调失败", it) }
    }

    /** 只提供计数和相对时间。即使主线程尚未执行超时回调，休眠前的路线也不能显示为有效。 */
    fun diagnostics(): String {
        val latest = snapshot
        if (latest.at == 0L) return latest.status
        val age = SystemClock.elapsedRealtime() - latest.at
        val state = if (age >= GuideSession.kTimeoutMillis) {
            latest.status.replaceFirst("guide=active", "guide=stale")
        } else latest.status
        return "$state lastUpdateAgeMs=$age"
    }

    private fun clear(reason: GuideSession.End) {
        main.removeCallbacks(timeout)
        session.end(reason)
    }

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            clear(GuideSession.End.DETACHED)
        }
        runCatching { bus.F(kEvent, listener) }.onFailure { Log.w(kTag, "移除引导监听失败", it) }
    }
}
