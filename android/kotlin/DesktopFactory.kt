package dev.deepal.desktop

import android.app.Activity
import android.app.AppComponentFactory
import android.content.Intent

/**
 * C518 原厂桌面根据 RunningTaskInfo.topActivity 的类名判断是否添加返回悬浮窗。
 * Android 在这里传入别名的目标类名。只转换本包的桌面组件，保留原来的 Intent 和实例类型。
 */
open class DesktopFactory : AppComponentFactory() {
    protected fun activityClass(name: String): String = when (name) {
        "com.tinnove.launcher.wallpaper.MainHomeActivity" -> DesktopActivity::class.java.name
        "com.tinnove.launcher.wallpaper.CopilotHomeActivity" -> "dev.deepal.desktop.shell.HostedNaviActivity"
        else -> name
    }

    override fun instantiateActivity(cl: ClassLoader, className: String, intent: Intent?): Activity =
        super.instantiateActivity(cl, activityClass(className), intent)
}
