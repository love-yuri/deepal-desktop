package dev.deepal.desktop

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.deepal.desktop.core.Worker
import dev.deepal.desktop.core.Workers
import dev.deepal.desktop.shell.DesktopSettings

/** 车机启动后按“桌面设置”中的开机自启动开关拉起桌面。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val app = context.applicationContext
        if (!DesktopSettings.bootStartEnabled(app)) return
        val pending = goAsync()
        Workers.run(Worker.Io) {
            try {
                for (delay in kDelays) {
                    if (delay > 0) Thread.sleep(delay)
                    if (!DesktopSettings.bootStartEnabled(app)) break
                    if (DesktopActivity.running) break
                    val launched = runCatching { DesktopSettings.launchBoot(app) }.getOrDefault(false)
                    if (launched) break
                }
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        // 首次启动桌面和本机 ADB 就绪都需要时间，逐次延后重试；含休眠共约 6 秒，留在广播超时内。
        val kDelays = longArrayOf(0, 1_000, 2_000, 3_000)
    }
}
