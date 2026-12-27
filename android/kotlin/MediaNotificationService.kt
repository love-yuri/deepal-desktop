package dev.deepal.desktop

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.util.Log

/** 只管理通知监听的绑定，实际媒体会话读取由 media.MediaService 完成。 */
class MediaNotificationService : NotificationListenerService() {
    companion object {
        private var connected: MediaNotificationService? = null

        /** 主动退出时解除系统绑定，避免进程退出后被监听服务立即拉起。 */
        internal fun disconnect() {
            val service = connected ?: return
            runCatching { service.requestUnbind() }
                .onFailure { Log.w("MediaNotification", "无法解除通知监听", it) }
        }

        /** 重新打开桌面时只恢复已经获得授权的监听。 */
        internal fun reconnect(context: Context) {
            if (connected != null) return
            val listener = ComponentName(context, MediaNotificationService::class.java)
            runCatching {
                val manager = context.getSystemService(NotificationManager::class.java)
                if (manager?.isNotificationListenerAccessGranted(listener) == true) {
                    requestRebind(listener)
                }
            }.onFailure { Log.w("MediaNotification", "无法恢复通知监听", it) }
        }
    }

    override fun onListenerConnected() {
        connected = this
    }

    override fun onListenerDisconnected() {
        if (connected === this) connected = null
    }
}
