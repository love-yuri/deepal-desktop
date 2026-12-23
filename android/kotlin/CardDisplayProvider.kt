package dev.deepal.desktop

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import dev.deepal.desktop.core.call
import java.security.MessageDigest


internal const val AUTHORITY = "dev.deepal.desktop.carddisplays"
internal const val CREATE = IBinder.FIRST_CALL_TRANSACTION
internal const val RESIZE = CREATE + 1
internal const val REPLACE = CREATE + 2
internal const val RELEASE = CREATE + 3
internal const val LAUNCH = CREATE + 4
internal const val RECORDING = CREATE + 5
internal const val MEMORY = CREATE + 6
internal const val TRUSTED = 1 shl 10
internal const val DISPLAY_FLAG_TRUSTED = 1 shl 7
internal const val DESTROY_CONTENT_ON_REMOVAL = 1 shl 8


/** 注册入口只接受本机 shell 的一次性握手。永不向调用方返回显示服务。 */
class CardDisplayProvider : ContentProvider() {
    companion object {
        @Volatile private var expected: String? = null
        @Volatile internal var service: IBinder? = null
            private set

        internal fun recording(): Int = service?.call(AUTHORITY, RECORDING, {}, {
            if (dataAvail() == 4) readInt() else -1
        }) ?: -1

        internal fun memoryKiB(navigation: Int, app: Int): LongArray =
            checkNotNull(service).call(AUTHORITY, MEMORY, { writeInt(navigation); writeInt(app) }, {
                check(dataAvail() == 16)
                longArrayOf(readLong(), readLong())
            })

        internal fun expect(token: String?) = synchronized(CardDisplayProvider::class.java) {
            expected = token
            if (token != null) service = null
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val uid = Binder.getCallingUid()
        if (uid != 2000 && uid != 0) throw SecurityException("仅允许 shell 注册")
        if (method != "register" || arg == null) return null
        synchronized(CardDisplayProvider::class.java) {
            val challenge = expected ?: return null
            if (!MessageDigest.isEqual(challenge.toByteArray(), arg.toByteArray())) return null
            service = extras?.getBinder("service") ?: return null
            expected = null
        }
        return Bundle().apply { putBoolean("accepted", true) }
    }

    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}

