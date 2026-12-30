package dev.deepal.desktop.amap

import android.app.Application
import android.content.pm.ApplicationInfo
import android.util.Log
import com.amap.bundle.pluginframework.components.AMapComponentFactory
import dev.deepal.desktop.core.HiddenApi
import java.io.File

private const val kLogTag = "HostFactory" // 日志标签
private const val kCarLinkProcess = "yuri.deepal.desktop:carlink" // 手机推送路线引擎所在的进程
private const val kAmapPackage = "com.autonavi.minimap" // 高德代码写死的原包名，也是原进程名前缀

/**
 * 合并包的组件工厂：继承高德自己的 AMapComponentFactory，组件实例化逻辑不变。
 * 系统在创建 Application 之前就会实例化组件工厂，是进程里最早的 Java 代码，
 * 因此在这里放行隐藏接口、安装签名改写并改写高德的硬编码进程名，覆盖高德的全部进程，也早于高德自己的任何检查。
 */
class HostFactory : AMapComponentFactory() {
    init {
        val processName = currentProcessName()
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

    /**
     * 手机推送路线的引擎进程里不创建高德的 Application：那里只需要引擎，高德不做任何初始化。
     * androidx 把 instantiateApplication 标成了 final，只能在类加载器这一层把高德的 Application 类换掉。
     */
    override fun instantiateClassLoader(cl: ClassLoader, aInfo: ApplicationInfo): ClassLoader =
        if (isCarLinkProcess()) ReplacingClassLoader(cl, aInfo.className) else super.instantiateClassLoader(cl, aInfo)
}

/** 把指定的一个类名替换成 android.app.Application，其余照常交给父加载器。 */
private class ReplacingClassLoader(parent: ClassLoader, private val replaced: String) : ClassLoader(parent) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> =
        if (name == replaced) Application::class.java else super.loadClass(name, resolve)
}

/** 进程名取自 /proc/self/cmdline，首个参数就是 ActivityManager 记录的进程名。 */
private fun currentProcessName(): String = runCatching {
    File("/proc/self/cmdline").readText().substringBefore('\u0000')
}.getOrDefault("").trim('\u0000', ' ')

/** 当前进程是否是手机推送路线的引擎进程。 */
private fun isCarLinkProcess(): Boolean = currentProcessName() == kCarLinkProcess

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
