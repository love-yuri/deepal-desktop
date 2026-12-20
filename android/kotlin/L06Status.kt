package dev.deepal.desktop

import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private val getService by lazy {
    runCatching { Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java) }.getOrNull()
}

internal fun systemBinder(name: String): IBinder? = runCatching {
    (getService?.invoke(null, name) as? IBinder)?.takeIf { it.isBinderAlive }
}.getOrNull()

internal inline fun <T> IBinder.call(descriptor: String, transaction: Int, write: Parcel.() -> Unit, read: Parcel.() -> T): T {
    val data = Parcel.obtain()
    val reply = Parcel.obtain()
    try {
        data.writeInterfaceToken(descriptor)
        data.write()
        check(transact(transaction, data, reply, 0))
        reply.readException()
        return reply.read()
    } finally {
        data.recycle()
        reply.recycle()
    }
}

private const val TBOX = "com.incall.serversdk.tbox.ITSManager"

/** C518 的蜂窝模块不在 TelephonyRegistry 中。对应 ISvrManager.getServer 和 ITSManager 两个信号查询。 */
private class TboxReader {
    private var service: IBinder? = null

    fun read(): Pair<Int, Int>? {
        val binder = service?.takeIf { it.isBinderAlive } ?: systemBinder("com.incall.SVR_MNG_SERVICE")
            ?.call("com.incall.serversdk.server.ISvrManager", 6, { writeString("com.incall.tbox.service") }, { readStrongBinder() })
            ?.takeIf { it.interfaceDescriptor == TBOX }?.also { service = it } ?: return null
        fun signal(tx: Int) = binder.call(TBOX, tx, {}, { check(dataAvail() >= 4); readInt() })
        return L06Signals.network(signal(62), signal(63))
    }
}

/** 前台采样，主线程只接收读数。助手未连接、读取超时或会话结束都不能沿用旧状态。 */
internal class L06Status(private val changed: (Pair<Int, Int>?, Int) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val tbox = TboxReader()
    private var stopped = false
    private val expire = Runnable { changed(null, -1) }

    fun start() {
        worker.scheduleWithFixedDelay({
            val signal = runCatching { tbox.read() }.getOrNull()
            val state = runCatching { CardDisplayProvider.recording() }.getOrDefault(-1)
            main.post {
                if (!stopped) {
                    changed(signal, state)
                    main.removeCallbacks(expire)
                    main.postDelayed(expire, 6000)
                }
            }
        }, 0, 2, TimeUnit.SECONDS)
    }

    fun stop() {
        stopped = true
        main.removeCallbacks(expire)
        worker.shutdownNow()
    }
}
