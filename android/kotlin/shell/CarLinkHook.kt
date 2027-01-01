package dev.deepal.desktop.shell

import android.app.Activity
import android.util.Log

private const val kLogTag = "CarLinkHook" // 日志标签

/**
 * 手机推送路线的桥接。实现（dev.deepal.desktop.amap.carlink.CarLink）只在合并包里，
 * 独立桌面包没有它，所以按名字反射调用，独立桌面的编译不依赖合并包的代码。
 */
internal object CarLinkHook {
    const val ACTION_SHOW = "dev.deepal.desktop.action.CAR_LINK" // 打开手机互联面板的动作
    private const val kImplementation = "dev.deepal.desktop.amap.carlink.CarLink" // 合并包里的实现类
    private val kNone = emptyArray<Class<*>>() // 无参数方法的参数类型
    private val kEmpty = emptyArray<Any>() // 无参数方法的实参

    private val instance: Any? by lazy {
        runCatching {
            Class.forName(kImplementation).getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
        }.onFailure { Log.i(kLogTag, "本包没有手机互联实现：$kImplementation") }.getOrNull()
    }

    /** 托管的高德主界面已创建。 */
    fun attach(activity: Activity) = call("attach", arrayOf(Activity::class.java), arrayOf(activity))

    /** 托管的高德主界面已销毁。 */
    fun detach() = call("detach", kNone, kEmpty)

    /** 打开手机互联面板。 */
    fun show(): Boolean = call("show", kNone, kEmpty)

    /** 车机端面板属于托管窗口，打开时隐藏地图上的桌面按钮。 */
    fun isShowing(): Boolean {
        val method = showing ?: return false
        return runCatching { method.invoke(instance) == true }.getOrDefault(false)
    }

    private val showing by lazy { runCatching { instance?.javaClass?.getMethod("isShowing") }.getOrNull() }

    /** 优先收起登录面板，避免把返回键透传给底图。 */
    fun dismissIfShowing(): Boolean = isShowing() && call("dismissPanel", kNone, kEmpty)

    private fun call(name: String, types: Array<Class<*>>, arguments: Array<Any>): Boolean {
        val target = instance ?: return false
        // attach、show 等无返回值的方法正常完成即表示请求已交付。
        return runCatching { target.javaClass.getMethod(name, *types).invoke(target, *arguments) != false }
            .onFailure { Log.w(kLogTag, "调用 $name 失败", it) }
            .getOrDefault(false)
    }
}
