package dev.deepal.desktop

import android.app.NativeActivity
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Process
import android.provider.Settings
import android.system.Os
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.deepal.desktop.core.Appearance
import dev.deepal.desktop.core.Channel
import dev.deepal.desktop.core.Services
import dev.deepal.desktop.core.ShellKey
import dev.deepal.desktop.hvac.HvacService
import dev.deepal.desktop.media.MediaService
import dev.deepal.desktop.seat.SeatService
import dev.deepal.desktop.shell.ActivityViews
import dev.deepal.desktop.shell.AppHost
import dev.deepal.desktop.shell.DesktopSettings
import dev.deepal.desktop.shell.LocalAdb
import dev.deepal.desktop.vehicle.VehicleService
import dev.deepal.desktop.wifi.WifiService
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

private const val kWifiPermissionRequest = 0x5749
private const val kDesignWidth = 2560
private const val kStatusBarDesignHeight = 94
private const val kDisableSystemBarsAction = "com.tinnove.globalactions.ACTION_DISABLE_SYSTEM_BARS"
private const val kEnableSystemBarsAction = "com.tinnove.globalactions.ACTION_ENABLE_SYSTEM_BARS"

/**
 * 原生桌面的 Android 宿主。Android 只负责生命周期、平台窗口和系统服务入口；
 * 各领域的数据读取与上报在对应的服务里，这里不保存任何车辆或媒体状态。
 */
class DesktopActivity : NativeActivity() {
    companion object {
        /** 桌面 Activity 是否已创建；开机自启据此避免重复拉起。 */
        @Volatile internal var running = false
    }

    private val closeOverlay = OnBackInvokedCallback {
        // 返回键是一次事件而不是状态：请求 native 关闭最上层的弹层或浮窗。
        Native.publishInt(Channel.SHELL, ShellKey.BACK, 0)
    }
    private val gestureExclusionLayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateGestureExclusion() }
    private val systemBarGuards = AtomicInteger(0)
    private var intercepting = false
    private var exitRequested = false
    internal val activityViews = ActivityViews(this)
    private val apps by lazy { AppHost(this) }
    private val clickAudio by lazy { getSystemService(AudioManager::class.java) }

    /** 在加载原生库之前准备资源目录和窗口标识。 */
    override fun onCreate(savedInstanceState: Bundle?) {
        running = true
        DesktopSettings.prepareWindow(this)
        Os.setenv("YURI_FILES_DIR", filesDir.absolutePath, true)
        val stamp = File(filesDir, "resources.version")
        val version = File(applicationInfo.sourceDir).lastModified().toString()
        if (!stamp.exists() || stamp.readText() != version) {
            extract("resources")
            stamp.writeText(version)
        }
        System.loadLibrary("deepal_desktop")
        super.onCreate(savedInstanceState)
        DesktopSettings.prepareWindow(this)
        // 桌面固定按整屏布局，系统栏只覆盖内容区，不参与内容区尺寸计算。
        window.setDecorFitsSystemWindows(false)
        syncNavigationBar(resources.configuration)
        window.decorView.addOnLayoutChangeListener(gestureExclusionLayout)
        window.decorView.post { updateGestureExclusion() }
        // 首帧稳定后再预热本机 ADB，避免和原生桌面初始化抢资源。
        window.decorView.postDelayed({ if (!isDestroyed) LocalAdb.warmUp(this) }, 1500)
        MediaNotificationService.reconnect(this)
        Services.start(this)
    }

    /** 保留 assets 的目录层次。 */
    private fun extract(path: String) {
        val entries = assets.list(path).orEmpty()
        val target = File(filesDir, path)
        if (entries.isEmpty()) {
            assets.open(path).use { source -> target.outputStream().use { source.copyTo(it) } }
        } else {
            target.mkdirs()
            entries.forEach { extract("$path/$it") }
        }
    }

    /** 原生布局只在尺寸或交互状态变化时跨 JNI。 */
    fun placeCard(slot: Int, width: Int, height: Int, interactive: Boolean): Boolean {
        runOnUiThread {
            if (!isDestroyed) activityViews.place(slot, width, height, interactive)
        }
        return true
    }

    fun cardSample(token: Long, status: Int): Boolean {
        runOnUiThread { if (!isDestroyed) activityViews.sample(token, status) }
        return true
    }

    fun cardTouch(token: Long, action: Int, down: Long, time: Long, points: FloatArray) {
        runOnUiThread { if (!isDestroyed) activityViews.touch(token, action, down, time, points) }
    }

    /** 用户主动打开独立地图任务。 */
    fun launchMap(): Boolean = activityViews.launch(ActivityViews.NAVIGATION)

    /** native 侧初始化完成：各服务重发当前状态。 */
    fun onNativeReady(): Boolean {
        Services.onNativeReady(this)
        return true
    }

    /** 原生窗口建立后应用设置页保存的系统状态栏状态。 */
    fun applyDesktopSettings(): Boolean {
        DesktopSettings.apply(this)
        return true
    }

    /** 设置页切换导航引导条。 */
    fun setGuideBar(visible: Boolean): Boolean {
        DesktopSettings.setGuideBar(this, visible)
        return true
    }

    /** 设置页切换系统状态栏。 */
    fun setSystemStatusBar(visible: Boolean): Boolean {
        DesktopSettings.setSystemStatusBar(this, visible)
        return true
    }

    /** 设置页切换原厂车速悬浮控件。 */
    fun setSpeedOverlay(visible: Boolean): Boolean {
        DesktopSettings.setSpeedOverlay(this, visible)
        return true
    }

    /** 设置页枚举本机可选桌面：按“显示名称、包名”成对返回 UTF-8 字节。 */
    fun desktopList(): Array<ByteArray> = DesktopSettings.desktopList(this)

    /** 设置页切换系统默认桌面；结果由 DesktopSettings 回读后上报。 */
    fun setDefaultDesktop(packageName: String): Boolean {
        DesktopSettings.setDefaultDesktop(this, packageName)
        return true
    }

    /** 结束当前任务，卡片和服务统一由 onDestroy 释放。 */
    fun exitDesktop(): Boolean {
        runOnUiThread {
            if (exitRequested || isFinishing || isDestroyed) return@runOnUiThread
            exitRequested = true
            DesktopSettings.openOriginalDesktopIfDefault(this)
            finishAndRemoveTask()
        }
        return true
    }

    /** 设置页切换开机自动启动。 */
    fun setBootStart(enabled: Boolean): Boolean {
        DesktopSettings.setBootStart(this, enabled)
        return true
    }

    /** 性能浮窗可响应桌面返回键，只有模态面板需要取回内嵌应用焦点。 */
    fun interceptBack(enabled: Boolean, modal: Boolean): Boolean {
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            activityViews.onOverlayChanged(modal)
            if (enabled == intercepting) return@runOnUiThread
            if (enabled) {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, closeOverlay)
            } else {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(closeOverlay)
            }
            intercepting = enabled
        }
        return true
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        activityViews.onDesktopTopChanged(isTopResumedActivity)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) DesktopSettings.reapplyWindow(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncNavigationBar(newConfig)
        DesktopSettings.reapplyWindow(this)
        // 日夜、字体缩放和动画开关在这里推送给 native，不需要每秒查询。
        Services.onConfigurationChanged(this)
        window.decorView.post { updateGestureExclusion() }
    }

    /**
     * 卡片顶部与三点拖柄落在系统手势区时会触发状态栏下拉。
     * 只排除设计稿状态栏下方、系统强制手势区内的卡片顶边，保留状态栏本身的下拉入口。
     * 排除区域按视图宽度换算，适配不同横屏分辨率和渲染缩放。
     */
    private fun updateGestureExclusion() {
        val view = window.decorView
        val width = view.width
        if (width <= 0) return
        val scale = width.toFloat() / kDesignWidth
        val top = (kStatusBarDesignHeight * scale).roundToInt()
        val gestureTop = view.rootWindowInsets?.getInsets(WindowInsets.Type.mandatorySystemGestures())?.top ?: 0
        val bottom = gestureTop.coerceAtMost(view.height)
        val rects = if (bottom > top) listOf(Rect(0, top, width, bottom)) else emptyList()
        if (view.systemGestureExclusionRects != rects) view.systemGestureExclusionRects = rects
    }

    override fun onResume() {
        super.onResume()
        DesktopSettings.reapplyWindow(this)
        Services.onResume()
    }

    override fun onPause() {
        systemBarGuards.set(0)
        setSystemBarsEnabled(true)
        super.onPause()
    }

    /**
     * 拖柄按下/松开时同步原厂 AVM 同款状态栏开关，禁用顶部全屏手势和通知中心拖动；
     * 松开、取消或离开桌面后恢复，不改变未拖动时的状态栏操作。
     */
    fun systemBarGuard(active: Boolean): Boolean {
        if (active) {
            if (systemBarGuards.incrementAndGet() == 1) setSystemBarsEnabled(false)
        } else if (systemBarGuards.updateAndGet { maxOf(0, it - 1) } == 0) {
            setSystemBarsEnabled(true)
        }
        return true
    }

    /**
     * 原厂状态栏由 AVM 同款广播禁用/恢复：禁用后集群图标手势与顶部拖动同时失效。
     */
    private fun setSystemBarsEnabled(enabled: Boolean) {
        sendBroadcast(Intent(if (enabled) kEnableSystemBarsAction else kDisableSystemBarsAction))
    }

    private fun syncNavigationBar(config: Configuration) {
        val dark = config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        window.navigationBarColor = if (dark) 0xff121720.toInt() else 0xffe5ebf3.toInt()
        val light = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (dark) 0 else light, light)
    }

    /** native 启动时同步读取一次外观；之后的更新由 onConfigurationChanged 推送。 */
    fun appearance(): Int = Appearance.flags(this)

    /** 按系统触摸提示音配置播放点击声；关闭提示音或静音系统流时由 AudioService 忽略。 */
    fun clickSound(): Boolean {
        val audio = clickAudio ?: return false
        return runCatching {
            audio.playSoundEffect(AudioManager.FX_KEY_CLICK)
            true
        }.getOrDefault(false)
    }

    fun climateCommand(key: String, target: Int): Boolean = HvacService.command(key, target)

    /** 音乐卡片的传输控制；只下发命令，结果以媒体会话回报为准。 */
    fun mediaCommand(action: Int): Boolean = MediaService.command(action)

    /** 音乐卡片拖动进度条后的跳转请求。 */
    fun mediaSeek(positionMs: Long): Boolean = MediaService.seek(positionMs)

    /** 打开系统通知使用权设置，用户允许后桌面会重新读取正在播放的音乐。 */
    fun openMediaAccessSettings(): Boolean {
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            val component = ComponentName(this, MediaNotificationService::class.java).flattenToString()
            val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component)
            if (runCatching { startActivity(detail) }.isFailure) {
                runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            }
        }
        return true
    }

    /** 打开 Wi-Fi 面板或点按刷新时触发扫描。 */
    fun wifiScan(): Boolean {
        WifiService.requestScan()
        return true
    }

    /** 请求附近设备与定位权限，结果回到 Activity 后重新扫描。 */
    fun wifiRequestPermissions(): Boolean {
        runOnUiThread {
            if (!isDestroyed) requestPermissions(WifiService.requiredPermissions(), kWifiPermissionRequest)
        }
        return true
    }

    /** 将面板中的口令交给系统网络请求；不记录也不回显密码。 */
    fun wifiConnect(ssid: ByteArray, security: Int, password: ByteArray, requestId: Int): Boolean {
        WifiService.requestConnect(String(ssid, Charsets.UTF_8), security, String(password, Charsets.UTF_8), requestId)
        return true
    }

    /** 设备允许时尝试开启 Wi-Fi；拒绝时由快照返回提示。 */
    fun wifiEnable(): Boolean {
        WifiService.requestEnable()
        return true
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == kWifiPermissionRequest) WifiService.onPermissionsResult()
        VehicleService.onPermissionsResult(requestCode)
    }

    fun cardMemory(): Array<ByteArray> = activityViews.cardMemory()

    fun appList(): Array<ByteArray> = apps.list().map { it.toByteArray() }.toTypedArray()

    /** 在后台为应用列表加载图标，不落盘。 */
    fun appIcon(component: String): ByteArray? = runCatching {
        val name = ComponentName.unflattenFromString(component) ?: return null
        val icon = packageManager.getActivityIcon(name)
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, bitmap.width, bitmap.height)
        icon.draw(Canvas(bitmap))
        java.io.ByteArrayOutputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            it.toByteArray()
        }
    }.getOrNull()

    fun selectApp(component: String): Boolean = apps.select(component)
    fun launchApp(): Boolean = apps.launch()

    override fun onStart() {
        super.onStart()
        Services.onStart(this)
        activityViews.resume()
    }

    override fun onStop() {
        Services.onStop()
        activityViews.pause()
        super.onStop()
    }

    override fun onDestroy() {
        running = false
        systemBarGuards.set(0)
        setSystemBarsEnabled(true)
        interceptBack(false, false)
        window.decorView.removeOnLayoutChangeListener(gestureExclusionLayout)
        activityViews.close()
        Services.stop()
        super.onDestroy()
        if (exitRequested) {
            MediaNotificationService.disconnect()
            // 等 NativeActivity 和系统销毁回调返回后再退出，普通重建不结束进程。
            Handler(mainLooper).post {
                if (!running) Process.killProcess(Process.myPid())
            }
        }
    }
}
