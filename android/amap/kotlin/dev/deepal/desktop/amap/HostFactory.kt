package dev.deepal.desktop.amap

import android.app.Activity
import android.app.Application
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.util.Log
import com.amap.bundle.pluginframework.components.AMapComponentFactory
import dev.deepal.desktop.DesktopFactory
import dev.deepal.desktop.core.HiddenApi
import java.io.File

private const val kLogTag = "HostFactory" // 日志标签
private const val kCarLinkProcess = "yuri.deepal.desktop:carlink" // 手机推送路线引擎所在的进程
private const val kAmapPackage = "com.autonavi.minimap" // 高德代码写死的原包名，也是原进程名前缀

/**
 * 高德工厂的组件创建方法是 final。用委托保留它的插件分发，只在主进程调整地图启动时机。
 * 系统在创建 Application 之前就会实例化组件工厂，是进程里最早的 Java 代码，
 * 因此在这里放行隐藏接口、安装签名改写并改写高德的硬编码进程名，覆盖高德的全部进程，也早于高德自己的任何检查。
 */
class HostFactory : DesktopFactory() {
    private val factory = AMapComponentFactory()
    private val processName = currentProcessName()
    private var desktopApp: DesktopMapApplication? = null

    init {
        Log.i(kLogTag, "组件工厂初始化 进程=$processName 引擎进程=${processName == kCarLinkProcess}")
        if (HiddenApi.exempt()) {
            SignatureSpoof.install()
        } else {
            Log.w(kLogTag, "隐藏接口放行失败，签名改写未安装")
        }
        if (processName != kCarLinkProcess) {
            rewriteProcessNames(processName)
        }
    }

    override fun instantiateClassLoader(cl: ClassLoader, aInfo: ApplicationInfo): ClassLoader =
        factory.instantiateClassLoader(cl, aInfo)

    override fun instantiateApplication(cl: ClassLoader, className: String): Application = when {
        processName == kCarLinkProcess -> Application()
        processName == "yuri.deepal.desktop" && className == "com.autonavi.minimap.lite.NewMapApplication" ->
            DesktopMapApplication().also { desktopApp = it }
        else -> factory.instantiateApplication(cl, className)
    }

    /** 深链、推送和后台服务可能先于桌面进入高德，这些入口仍在创建组件前完成初始化。 */
    private fun prepare(className: String) {
        if (!className.startsWith("dev.deepal.desktop.")) desktopApp?.startMap()
    }

    override fun instantiateActivity(cl: ClassLoader, className: String, intent: Intent?): Activity {
        val target = activityClass(className)
        prepare(target)
        return factory.instantiateActivity(cl, target, intent)
    }

    override fun instantiateService(cl: ClassLoader, className: String, intent: Intent?): Service {
        prepare(className)
        return factory.instantiateService(cl, className, intent)
    }

    override fun instantiateReceiver(cl: ClassLoader, className: String, intent: Intent?): BroadcastReceiver {
        prepare(className)
        return factory.instantiateReceiver(cl, className, intent)
    }

    override fun instantiateProvider(cl: ClassLoader, className: String): ContentProvider =
        factory.instantiateProvider(cl, className)
}

/** 进程名取自 /proc/self/cmdline，首个参数就是 ActivityManager 记录的进程名。 */
private fun currentProcessName(): String = runCatching {
    File("/proc/self/cmdline").readText().substringBefore('\u0000')
}.getOrDefault("").trim('\u0000', ' ')

/**
 * 高德用写死的原包名判断进程类型（如 Process.MAIN.name == "com.autonavi.minimap"）。
 * 合并包换成桌面包名后主进程会被判成 OTHER，DumpCrash 不把 native dumpCrash 句柄交给模块服务，
 * 启动时 ModuleService.init 解引用空指针。这里把高德进程枚举里的进程名换成桌面包名下的真实进程名，
 * 主进程为包名，子进程为“包名:后缀”，与清单里 `:后缀` 展开后的进程名一致。
 */
private fun rewriteProcessNames(processName: String) {
    val prefix = processName.substringBefore(':')
    if (prefix.isEmpty() || prefix == kAmapPackage) {
        return
    }
    for (className in arrayOf(
        "com.autonavi.minimap.app.init.Process",
        "com.amap.bundle.perfopt.enhanced.process.Process",
    )) {
        val enumClass = runCatching { Class.forName(className) }.getOrNull() ?: continue
        val nameField = runCatching { enumClass.getField("name") }.getOrNull() ?: continue
        for (constant in enumClass.enumConstants?.filterIsInstance<Enum<*>>().orEmpty()) {
            val value = nameField.get(constant) as? String ?: continue
            if (value.startsWith(kAmapPackage)) {
                nameField.set(constant, prefix + value.removePrefix(kAmapPackage))
            }
        }
    }
}
