package dev.deepal.desktop.core

import android.os.IBinder
import android.os.Parcel

private val getService by lazy {
    runCatching { Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java) }.getOrNull()
}

/** 取得系统服务的 Binder；服务不存在或进程已退出时为空。 */
internal fun systemBinder(name: String): IBinder? = runCatching {
    (getService?.invoke(null, name) as? IBinder)?.takeIf { it.isBinderAlive }
}.getOrNull()

/** 发起一次同步 Binder 调用：写入接口描述符和参数，读回前先检查异常。 */
internal inline fun <T> IBinder.call(
    descriptor: String,
    transaction: Int,
    write: Parcel.() -> Unit,
    read: Parcel.() -> T
): T {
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
