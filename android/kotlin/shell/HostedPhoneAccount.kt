package dev.deepal.desktop.shell

import android.app.Activity
import android.os.Handler
import android.util.Log
import dev.deepal.desktop.Native
import dev.deepal.desktop.core.CardKey
import dev.deepal.desktop.core.Channel
import dev.deepal.desktop.core.SettingsKey
import java.lang.reflect.Proxy

private const val kAccountTag = "HostedPhoneAccount"
private const val kLogoutTimeout = 12_000L // 未收到退出结果时重新查询，避免一直等待

/** 手机高德的账号入口。桌面只接收登录与否，不读取账号资料或管理车机扫码会话。 */
internal class HostedPhoneAccount(private val main: Handler) {
    companion object {
        private val adapter by lazy {
            val holder = Class.forName("com.autonavi.bundle.account2.AccountServiceAdapter\$AccountServiceAdapterHolder")
            checkNotNull(holder.getField("a").get(null))
        }

        /** 高德 17.06 的 isLogin 只初始化账号核心，验证码和退出均需要 SDK 自己的业务服务。 */
        fun businessService(): Any = checkNotNull(adapter.javaClass.getMethod("d").invoke(adapter))
    }

    private val api by lazy { Class.forName("com.autonavi.bundle.account.api.IAccountService") }
    private val service by lazy {
        val manager = Class.forName("com.autonavi.wing.BundleServiceManager")
            .getMethod("getInstance").invoke(null) ?: error("BundleServiceManager 未初始化")
        manager.javaClass.getMethod("getBundleService", Class::class.java)
            .invoke(manager, api) ?: error("账号服务未注册")
    }
    private var detached = false
    private var pending: Runnable? = null
    private var published: Boolean? = null
    private var observer: Any? = null

    /** 首次进入地图首页时订阅，后续从独立登录窗口返回也主动核对状态。 */
    fun refresh(): Boolean? {
        if (detached) return null
        val loggedIn = runCatching { api.getMethod("isLogin").invoke(service) as Boolean }.getOrNull()
        if (published != loggedIn) {
            published = loggedIn
            Native.publishInt(Channel.CARD, CardKey.MAP_PHONE_LOGGED_IN, if (loggedIn == true) 1 else 0)
        }
        if (loggedIn != null && observer == null) {
            runCatching {
                val type = Class.forName("com.autonavi.bundle.account.api.IAccountStateChangeListener")
                val listener = callback(type, "onLoginStateChanged") { refresh() }
                api.getMethod("registerAccountStateChangeObserver", type).invoke(service, listener)
                observer = listener
            }.onFailure { Log.w(kAccountTag, "账号状态监听不可用 ${it.javaClass.simpleName}") }
        }
        return loggedIn
    }

    fun detach() {
        detached = true
        pending?.let { main.removeCallbacks(it) }
        pending = null
        observer?.let {
            runCatching {
                val type = Class.forName("com.autonavi.bundle.account.api.IAccountStateChangeListener")
                api.getMethod("unregisterAccountStateChangeObserver", type).invoke(service, it)
            }
        }
        observer = null
        if (published == true) Native.publishInt(Channel.CARD, CardKey.MAP_PHONE_LOGGED_IN, 0)
    }

    /** 已登录时保留资料页，未登录时让高德的独立窗口管理输入法、验证和登录结果。 */
    fun open(activity: Activity) {
        if (checkNotNull(refresh())) {
            val page = Class.forName("com.autonavi.map.fragmentcontainer.page.utils.AMapPageUtil")
                .getMethod("getPageContext").invoke(null) ?: error("当前页面没有 IPageContext")
            val pageClass = Class.forName("com.autonavi.common.IPageContext")
            api.getMethod("openUserInfoPage", pageClass).invoke(service, page)
        } else {
            val listener = Class.forName("com.autonavi.bundle.account.api.ILoginAndBindListener")
            api.getMethod("openLoginHomePageInAccountActivity", Activity::class.java, listener)
                .invoke(service, activity, null)
        }
    }

    /** 仅在用户确认后执行。旧版 IAccountService.logout 在 17.06 中为空实现。 */
    fun logout() {
        if (pending != null) return notify("正在退出手机高德账号")
        if (!checkNotNull(refresh())) return notify("手机高德账号已退出")
        val timeout = Runnable { finishLogout(timedOut = true) }
        val type = Class.forName("com.autonavi.minimap.account.sdk.interfaces.Callback")
        val result = callback(type, "callback") {
            if (pending === timeout) finishLogout(timedOut = false) else refresh()
        }
        // 沿用 17.06 的 LogoutAction 回调顺序，让高德先完成关联服务清理和账号状态通知。
        val business = businessService()
        val engine = checkNotNull(business.javaClass.getField("b").get(business))
        val accountCallback = Class.forName("o9").getConstructor(adapter.javaClass, type)
            .newInstance(adapter, result)
        val sdkCallback = Class.forName("com.autonavi.minimap.account.sdk.c")
            .getConstructor(business.javaClass, type).newInstance(business, accountCallback)
        engine.javaClass.getMethod("logout", type).invoke(engine, sdkCallback)
        pending = timeout
        main.postDelayed(timeout, kLogoutTimeout)
        notify("正在退出手机高德账号")
    }

    private fun finishLogout(timedOut: Boolean) {
        pending?.let { main.removeCallbacks(it) } ?: return
        pending = null
        notify(when (refresh()) {
            false -> "已退出手机高德账号"
            true -> if (timedOut) "退出超时，请稍后重试" else "退出失败，请稍后重试"
            null -> "暂时无法确认退出结果"
        })
    }

    /** 回调只作为重新查询的信号，忽略回调中的账号数据。监听器容器按对象身份去重。 */
    private fun callback(type: Class<*>, event: String, action: () -> Unit): Any =
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> type.simpleName
                else -> {
                    if (method.name == event) main.post { if (!detached) action() }
                    null
                }
            }
        }

    private fun notify(text: String) {
        Native.publishText(Channel.SETTINGS, SettingsKey.MESSAGE, text)
    }
}
