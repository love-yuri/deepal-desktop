package dev.deepal.desktop.status

import android.os.Handler
import android.os.Looper
import dev.deepal.desktop.CardDisplayProvider
import dev.deepal.desktop.core.Task
import dev.deepal.desktop.core.Worker
import dev.deepal.desktop.core.Workers
import dev.deepal.desktop.core.call
import dev.deepal.desktop.core.systemBinder
import dev.deepal.desktop.vehicle.L06Signals

private const val TBOX = "com.incall.serversdk.tbox.ITSManager"
private const val kSampleMs = 2_000L // 蜂窝与记录仪的采样周期
private const val kExpireMs = 6_000L // 多久没有新读数就回到未知

/** C518 的蜂窝模块不在 TelephonyRegistry 中。对应 ISvrManager.getServer 和 ITSManager 两个信号查询。 */
private class TboxReader {
    private var service: android.os.IBinder? = null

    fun read(): Pair<Int, Int>? {
        val binder = service?.takeIf { it.isBinderAlive } ?: systemBinder("com.incall.SVR_MNG_SERVICE")
            ?.call("com.incall.serversdk.server.ISvrManager", 6, { writeString("com.incall.tbox.service") }, { readStrongBinder() })
            ?.takeIf { it.interfaceDescriptor == TBOX }?.also { service = it } ?: return null
        fun signal(tx: Int) = binder.call(TBOX, tx, {}, { check(dataAvail() >= 4); readInt() })
        return L06Signals.network(signal(62), signal(63))
    }
}

/**
 * C518 顶栏里没有系统回调可用的两项读数：蜂窝制式与格数、行车记录仪状态。
 * 这两项只能按周期读取，任务登记在调度器上，在 io 线程执行，主线程只接收读数。
 * 助手未连接、读取超时或会话结束都不能沿用旧状态。
 */
internal class L06Status(private val changed: (Pair<Int, Int>?, Int) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val tbox = TboxReader()
    private var stopped = false
    private var poll: Task? = null
    private var expire: Task? = null // 读数的失效任务

    fun start() {
        poll = Workers.every(kSampleMs, on = Worker.Io) {
            val signal = runCatching { tbox.read() }.getOrNull()
            val state = runCatching { CardDisplayProvider.recording() }.getOrDefault(-1)
            main.post {
                if (!stopped) {
                    changed(signal, state)
                    expire?.cancel()
                    expire = Workers.after(kExpireMs, Worker.Main) { changed(null, -1) }
                }
            }
        }
    }

    fun stop() {
        stopped = true
        poll?.cancel()
        expire?.cancel()
    }
}
