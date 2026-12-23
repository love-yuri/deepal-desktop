package dev.deepal.desktop

/** 系统只要求声明监听服务即可授予读取媒体会话的资格，实际读取在 media.MediaService 中完成。 */
class MediaNotificationService : android.service.notification.NotificationListenerService()
