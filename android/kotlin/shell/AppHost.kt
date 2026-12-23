package dev.deepal.desktop.shell

import dev.deepal.desktop.DesktopActivity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import java.text.Collator

/** 只允许选择当前用户有权打开的桌面入口；应用槽位由 ActivityViews 管理。 */
class AppHost(private val activity: DesktopActivity) {
    private val pm = activity.packageManager

    private fun allowed(info: ActivityInfo) = info.packageName != activity.packageName && info.exported &&
        info.enabled && info.applicationInfo.enabled &&
        (info.permission.isNullOrEmpty() || activity.checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED)

    fun list(): Array<String> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val collator = Collator.getInstance()
        return pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            .filter { allowed(it.activityInfo) }
            .map {
                val info = it.activityInfo
                val label = runCatching { it.loadLabel(pm).toString().trim() }.getOrDefault("")
                label.ifBlank { info.packageName } to ComponentName(info.packageName, info.name).flattenToString()
            }.distinctBy { it.second }
            .sortedWith(compareBy(collator) { it.first })
            .flatMap { listOf(it.first, it.second) }.toTypedArray()
    }

    fun select(component: String): Boolean {
        val name = if (component.isEmpty()) null else ComponentName.unflattenFromString(component) ?: return false
        if (name != null && !runCatching {
            allowed(pm.getActivityInfo(name, PackageManager.ComponentInfoFlags.of(0)))
        }.getOrDefault(false)) return false
        activity.runOnUiThread {
            if (activity.isDestroyed) return@runOnUiThread
            activity.activityViews.select(name)
        }
        return true
    }

    fun launch() = activity.activityViews.launch(ActivityViews.APPLICATION)
}
