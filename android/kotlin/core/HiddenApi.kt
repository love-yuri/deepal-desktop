package dev.deepal.desktop.core

import android.util.Log

/**
 * 隐藏接口访问放行。加载独立的小型原生库 libdeepal_host，它的 JNI_OnLoad 会在一条没有
 * Java 调用帧的线程里调用 VMRuntime 放行隐藏接口。窗口托管和签名改写的反射都依赖它。
 * 合并包里还由它安装 APK 路径重定向（导入表钩子与裸系统调用截获），见 installRedirect / setRedirect；
 * 独立桌面包也用它设置原生侧的环境变量（见 setenv）。
 */
internal object HiddenApi {
    private const val kLogTag = "HiddenApi" // 日志标签
    private var done = false                // 已成功加载放行库

    /** 放行本进程的隐藏接口；重复调用只加载一次。 */
    fun exempt(): Boolean {
        if (!done) {
            done = runCatching { System.loadLibrary("deepal_host") }
                .onFailure { Log.w(kLogTag, "无法加载隐藏接口放行库", it) }
                .isSuccess
        }
        return done
    }

    /** 当前进程映射的 base.apk 路径（取自 /proc/self/maps）。 */
    external fun mappedApk(): String

    /**
     * 在原生侧设置环境变量。模拟器的 ARM 转译层下，Kotlin 的 Os.setenv 只写宿主进程的环境，
     * 被转译的原生代码 getenv 读不到；这里由原生库自己写入，两边一致。
     * @param name 变量名
     * @param value 变量值
     */
    external fun setenv(name: String, value: String)

    /** 安装 APK 路径重定向：导入表钩子与裸系统调用截获。必须在安全库加载之前调用。 */
    external fun installRedirect()

    /**
     * 设定重定向目标：之后安全库对真实 APK 的打开、查询都改到原版副本。
     * @param realApk 当前安装的 base.apk
     * @param pristine 原版副本
     */
    external fun setRedirect(realApk: String, pristine: String)

    /**
     * 替换类的静态引用字段（含 static final）。JNI 写字段不检查 final，
     * 而 Field.set 对 static final 字段会抛 IllegalAccessException。
     * @param className 字段所在的类
     * @param fieldName 字段名
     * @param signature 字段类型描述符
     * @param value 新值
     */
    external fun setStaticObjectField(className: String, fieldName: String, signature: String, value: Any)
}
