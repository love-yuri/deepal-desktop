package dev.deepal.desktop.shell

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import dev.deepal.desktop.Native
import dev.deepal.desktop.core.Channel
import dev.deepal.desktop.core.SettingsKey
import dev.deepal.desktop.core.Task
import dev.deepal.desktop.core.Worker
import dev.deepal.desktop.core.Workers

/**
 * 桌面设置：导航引导条、系统状态栏和原厂车速悬浮控件的平台应用与持久化。
 * 三个开关的实际状态由这里统一读取并上报；native 只负责界面绑定。
 */
internal object DesktopSettings {
    private const val TAG = "DesktopSettings"
    private const val kPrefs = "desktop_settings"
    private const val kGuideBar = "guide_bar"
    private const val kSystemStatusBar = "system_status_bar"
    private const val kSpeedOverlay = "speed_overlay"
    private const val kDynamicAction = "com.tinnove.launcher.intent.action.DYNAMIC"
    private const val kDynamicStatus = "dynamic_status"
    private const val kDynamicFrom = "dynamic_from"
    private const val kDynamicHide = "dynamic_hide"
    private const val kDynamicShow = "dynamic_show"
    private const val kLauncherPackage = "com.tinnove.launcher"
    private const val kMemoryLauncher = "memory_launcher"
    private const val kDefaultLauncher = "com.tinnove.wecarnavi"
    private const val kGearStatus = "wt_car_gear_status"
    private const val kGearStatusIgnoredPackage = "com.tinnove.mediacenter"
    private val mainHandler = Handler(Looper.getMainLooper())
    private var observer: ContentObserver? = null
    private var gearObserver: ContentObserver? = null
    private var observerContext: Context? = null
    private var startupCheck: Task? = null

    private fun prefs(context: Context) = context.getSharedPreferences(kPrefs, Context.MODE_PRIVATE)

    private fun gearStatus(context: Context): Int = runCatching {
        Settings.Global.getInt(context.contentResolver, kGearStatus, -1)
    }.getOrDefault(-1)

    /** 只在 P 挡写入空 memory_launcher，避免行驶中改变原厂桌面状态。 */
    private fun canTurnOffSpeedOverlay(context: Context): Boolean = gearStatus(context) == 0

    private fun speedOverlayActual(context: Context): Boolean = runCatching {
        !Settings.Global.getString(context.contentResolver, kMemoryLauncher).isNullOrEmpty()
    }.getOrDefault(false)

    /** 用户最后一次成功切换的车速悬浮控件状态；没有记录时沿用车上实际值。 */
    private fun speedOverlayDesired(context: Context): Boolean {
        val preferences = prefs(context)
        return if (preferences.contains(kSpeedOverlay)) {
            preferences.getBoolean(kSpeedOverlay, true)
        } else {
            speedOverlayActual(context)
        }
    }

    /** 当前设置状态位：bit0 导航引导条，bit1 系统状态栏，bit2 原厂车速悬浮控件。 */
    fun state(context: Context): Int {
        val preferences = prefs(context)
        val guide = preferences.getBoolean(kGuideBar, true)
        val systemBar = preferences.getBoolean(kSystemStatusBar, false)
        val overlay = speedOverlayActual(context)
        return (if (guide) 1 else 0) or (if (systemBar) 2 else 0) or (if (overlay) 4 else 0)
    }

    /** 上报当前三个开关的实际状态。 */
    fun publish(context: Context) {
        Native.publishInt(Channel.SETTINGS, SettingsKey.STATE, state(context))
    }

    /**
     * 在窗口加入 WindowManager 前设置窗口属性里的 packageName。
     * 原厂 ViewRootImpl.getWtCarStatus 对 com.tinnove.mediacenter 直接返回无效挡位，
     * 从而跳过非 P 挡强制显示 TopCarSystemBar 的逻辑；不依赖 persist.wt.feature.hide_statusbar。
     */
    fun prepareWindow(activity: Activity) {
        if (!Build.MODEL.startsWith("C518", ignoreCase = true)) {
            return
        }
        val attrs = activity.window.attributes
        if (attrs.packageName != kGearStatusIgnoredPackage) {
            attrs.packageName = kGearStatusIgnoredPackage
            activity.window.attributes = attrs
        }
    }

    /** 注册主页和挡位设置监听，并在启动后补一次车速悬浮控件状态核对。 */
    fun start(activity: Activity) {
        val context = activity.applicationContext
        synchronized(this) {
            if (observer == null) {
                val contentObserver = object : ContentObserver(mainHandler) {
                    override fun onChange(selfChange: Boolean) {
                        onChange(selfChange, null)
                    }

                    override fun onChange(selfChange: Boolean, uri: Uri?) {
                        scheduleEnforcement(context)
                    }
                }
                runCatching {
                    context.contentResolver.registerContentObserver(
                        Settings.Global.getUriFor(kMemoryLauncher), false, contentObserver
                    )
                    observer = contentObserver
                    observerContext = context
                }.onFailure { Log.w(TAG, "监听原厂主页设置失败", it) }
            }
            if (gearObserver == null) {
                val contentObserver = object : ContentObserver(mainHandler) {
                    override fun onChange(selfChange: Boolean) {
                        onChange(selfChange, null)
                    }

                    override fun onChange(selfChange: Boolean, uri: Uri?) {
                        if (canTurnOffSpeedOverlay(context)) {
                            scheduleEnforcement(context)
                        }
                    }
                }
                runCatching {
                    context.contentResolver.registerContentObserver(
                        Settings.Global.getUriFor(kGearStatus), false, contentObserver
                    )
                    gearObserver = contentObserver
                    observerContext = context
                }.onFailure { Log.w(TAG, "监听挡位设置失败", it) }
            }
        }
        // 等待本机 ADB 预热结束后再补一次状态，避免启动竞态漏掉原厂写回。
        startupCheck?.cancel()
        startupCheck = Workers.after(2_000, Worker.Io) {
            scheduleEnforcement(context)
        }
    }

    /** Activity 销毁时取消监听和延迟核对。 */
    fun stop() {
        startupCheck?.cancel()
        startupCheck = null
        val contentObserver: ContentObserver?
        val gearContentObserver: ContentObserver?
        val context: Context?
        synchronized(this) {
            contentObserver = observer
            gearContentObserver = gearObserver
            context = observerContext
            observer = null
            gearObserver = null
            observerContext = null
        }
        if (context != null) {
            if (contentObserver != null) {
                runCatching { context.contentResolver.unregisterContentObserver(contentObserver) }
            }
            if (gearContentObserver != null) {
                runCatching { context.contentResolver.unregisterContentObserver(gearContentObserver) }
            }
        }
    }

    /** 原生窗口建立后应用已保存的窗口开关；关闭的导航引导条补发一次隐藏广播。 */
    fun apply(activity: Activity) {
        val preferences = prefs(activity)
        if (!preferences.getBoolean(kGuideBar, true)) {
            sendDynamic(activity, kDynamicHide)
        }
        val systemBar = preferences.getBoolean(kSystemStatusBar, false)
        activity.runOnUiThread {
            if (activity.isDestroyed) return@runOnUiThread
            applySystemStatusBar(activity.window, systemBar)
            publish(activity)
        }
    }

    /** Activity 回到前台或系统配置变化后重新隐藏车机导航/空调系统栏。 */
    fun reapplyWindow(activity: Activity) {
        val visible = prefs(activity).getBoolean(kSystemStatusBar, false)
        activity.runOnUiThread {
            if (activity.isDestroyed) return@runOnUiThread
            applySystemStatusBar(activity.window, visible)
        }
    }

    /** 切换导航引导条：关闭发送隐藏广播，开启发送显示广播。 */
    fun setGuideBar(activity: Activity, visible: Boolean) {
        prefs(activity).edit().putBoolean(kGuideBar, visible).apply()
        sendDynamic(activity, if (visible) kDynamicShow else kDynamicHide)
        publish(activity)
    }

    /** 切换系统状态栏：清掉全屏标志并显示状态栏，或恢复全屏隐藏。 */
    fun setSystemStatusBar(activity: Activity, visible: Boolean) {
        prefs(activity).edit().putBoolean(kSystemStatusBar, visible).apply()
        activity.runOnUiThread {
            if (activity.isDestroyed) return@runOnUiThread
            applySystemStatusBar(activity.window, visible)
            publish(activity)
        }
    }

    /** 切换原厂车速悬浮控件：关闭必须在 P 挡执行，结果按 memory_launcher 实际值回读。 */
    fun setSpeedOverlay(activity: Activity, visible: Boolean) {
        val context = activity.applicationContext
        Workers.run(Worker.Io) {
            if (!visible && !canTurnOffSpeedOverlay(context)) {
                Native.publishText(
                    Channel.SETTINGS,
                    SettingsKey.MESSAGE,
                    "请挂入 P 挡后再关闭原车车速悬浮控件"
                )
                Native.publishInt(Channel.SETTINGS, SettingsKey.STATE, state(context))
                return@run
            }
            val sent = applySpeedOverlay(context, visible)
            val actual = speedOverlayActual(context)
            if (sent && actual == visible) {
                prefs(context).edit().putBoolean(kSpeedOverlay, visible).apply()
            } else {
                Native.publishText(
                    Channel.SETTINGS,
                    SettingsKey.MESSAGE,
                    if (sent) {
                        "切换原车车速悬浮控件失败：设置未生效"
                    } else {
                        "无法切换原车车速悬浮控件：本机 ADB 未连接"
                    }
                )
            }
            Native.publishInt(Channel.SETTINGS, SettingsKey.STATE, state(context))
        }
    }

    /** 原厂写入 memory_launcher 后核对开关；与持久化期望不一致时重新应用，关闭操作仍需 P 挡。 */
    private fun scheduleEnforcement(context: Context) {
        val desired = speedOverlayDesired(context)
        if (desired == speedOverlayActual(context)) {
            return
        }
        Workers.run(Worker.Io) {
            val target = speedOverlayDesired(context)
            if (target == speedOverlayActual(context)) {
                Native.publishInt(Channel.SETTINGS, SettingsKey.STATE, state(context))
                return@run
            }
            if (!target && !canTurnOffSpeedOverlay(context)) {
                // 非 P 挡不写 memory_launcher；等挂入 P 挡后由挡位监听再处理。
                Native.publishInt(Channel.SETTINGS, SettingsKey.STATE, state(context))
                return@run
            }
            val sent = applySpeedOverlay(context, target)
            val actual = speedOverlayActual(context)
            if (!sent || actual != target) {
                Native.publishText(
                    Channel.SETTINGS,
                    SettingsKey.MESSAGE,
                    if (sent) {
                        "原车车速悬浮控件未能按设置切换"
                    } else {
                        "无法切换原车车速悬浮控件：本机 ADB 未连接"
                    }
                )
            }
            Native.publishInt(Channel.SETTINGS, SettingsKey.STATE, state(context))
        }
    }

    /** 写 memory_launcher，写后由调用方回读实际值确认。 */
    private fun applySpeedOverlay(context: Context, visible: Boolean): Boolean {
        val command = if (visible) {
            "settings put global $kMemoryLauncher $kDefaultLauncher"
        } else {
            "settings put global $kMemoryLauncher ''"
        }
        return LocalAdb.runShell(context, command)
    }

    private fun applySystemStatusBar(window: Window, visible: Boolean) {
        val fullscreen = WindowManager.LayoutParams.FLAG_FULLSCREEN
        window.setDecorFitsSystemWindows(false)
        val controller = window.insetsController
        controller?.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (visible) {
            window.clearFlags(fullscreen)
            controller?.show(WindowInsets.Type.statusBars())
        } else {
            window.addFlags(fullscreen)
            controller?.hide(WindowInsets.Type.statusBars())
        }
        // 车机底部空调栏由导航系统栏承载，不能只设置导航栏颜色，否则仍会覆盖桌面。
        controller?.hide(WindowInsets.Type.navigationBars())
    }

    private fun sendDynamic(activity: Activity, status: String) {
        val intent = Intent(kDynamicAction)
            .setPackage(kLauncherPackage)
            .putExtra(kDynamicStatus, status)
            .putExtra(kDynamicFrom, activity.packageName)
        if (runCatching { activity.sendBroadcast(intent) }.isFailure) {
            Log.w(TAG, "发送导航引导条广播失败")
        }
    }
}
