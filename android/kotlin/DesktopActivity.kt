package dev.deepal.desktop

import android.app.ActivityManager
import android.app.NativeActivity
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Process
import android.provider.Settings
import android.system.Os
import android.util.Log
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import dev.deepal.desktop.core.Appearance
import dev.deepal.desktop.core.Channel
import dev.deepal.desktop.core.HiddenApi
import dev.deepal.desktop.core.Services
import dev.deepal.desktop.core.SettingsKey
import dev.deepal.desktop.core.ShellKey
import dev.deepal.desktop.hvac.HvacService
import dev.deepal.desktop.media.MediaService
import dev.deepal.desktop.seat.SeatService
import dev.deepal.desktop.shell.ActivityViews
import dev.deepal.desktop.shell.AppHost
import dev.deepal.desktop.shell.CarLinkHook
import dev.deepal.desktop.shell.DesktopSettings
import dev.deepal.desktop.shell.HostedCard
import dev.deepal.desktop.shell.HostedMapStartup
import dev.deepal.desktop.shell.LocalAdb
import dev.deepal.desktop.vehicle.VehicleService
import dev.deepal.desktop.wifi.WifiService
import java.io.File
import java.io.FileDescriptor
import java.io.PrintWriter
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

private const val kWifiPermissionRequest = 0x5749
private const val kLogTag = "DesktopActivity"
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
        /** 当前持有原生界面的桌面实例；原生界面在一个进程里只能有一套。 */
        @Volatile private var current: DesktopActivity? = null
    }

    /** 重复入口创建的占位实例：只维持 NativeActivity 生命周期，不创建第二套原生界面。 */
    private var shellOnly = false
    /** 正在等待结果的运行时权限请求；托管界面要等这些系统权限页结束后再启动。 */
    private val pendingPermissions = mutableSetOf<Int>()
    internal val permissionsPending: Boolean get() = pendingPermissions.isNotEmpty()

    /** 供原生入口判断是否只服务生命周期，避免两个桌面同时创建原生窗口。 */
    fun isShellOnly(): Boolean = shellOnly

    override fun dump(prefix: String, fd: FileDescriptor?, writer: PrintWriter, args: Array<out String>?) {
        if (args?.contains("navigation-status") != true) {
            super.dump(prefix, fd, writer, args)
            return
        }
        val state = (application as? HostedMapStartup)?.navigationDiagnostics() ?: "guide=unavailable"
        writer.println("${prefix}DeepalNavigation $state")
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
        val previous = current
        if (previous != null && previous !== this && !previous.isDestroyed && !previous.isFinishing) {
            // HOME 等入口可能在标准任务之外再建一个 home 任务里的桌面实例。原生界面是全局单例，
            // 这里只保留已有的原生实例：当前实例作为占位只服务胶水生命周期，随后把旧任务带回前台。
            shellOnly = true
            Log.i(kLogTag, "已有桌面实例，结束重复入口")
            super.onCreate(savedInstanceState)
            finishAndRemoveTask()
            bringExistingToFront(previous)
            return
        }
        current = this
        running = true
        DesktopSettings.prepareWindow(this)
        Os.setenv("YURI_FILES_DIR", filesDir.absolutePath, true)
        // 模拟器的 ARM 转译层下，上面这次只写到了宿主进程的环境，原生库也要自己写一遍。
        if (HiddenApi.exempt()) {
            HiddenApi.setenv("YURI_FILES_DIR", filesDir.absolutePath)
        }
        val stamp = File(filesDir, "resources.version")
        // 合并版读取 APK 时间时可能命中同一份高德原包。覆盖安装后用安装目录区分桌面资源。
        val apk = File(applicationInfo.sourceDir)
        val version = "${apk.path}:${apk.lastModified()}"
        if (!stamp.exists() || stamp.readText() != version) {
            extract("resources")
            stamp.writeText(version)
        }
        System.loadLibrary("deepal_desktop")
        super.onCreate(savedInstanceState)
        DesktopSettings.prepareWindow(this)
        // NativeActivity 会把窗口格式设成不透明的 RGB_565；桌面要带 alpha 合成，卡片镂空处才能透出下层托管窗口。
        window.setFormat(PixelFormat.TRANSLUCENT)
        // 桌面固定按整屏布局，系统栏只覆盖内容区，不参与内容区尺寸计算。
        window.setDecorFitsSystemWindows(false)
        syncNavigationBar(resources.configuration)
        window.decorView.addOnLayoutChangeListener(gestureExclusionLayout)
        window.decorView.post { updateGestureExclusion() }
        // 车机首帧稳定后预热本机 ADB（厂商验证值已内置）。平板等设备上本地 ADB 只服务应用卡片，
        // 导航已由同进程托管承载，改为首次打开应用时再按需连接，避免启动即弹出调试授权。
        if (Build.MODEL.startsWith("C518", ignoreCase = true)) {
            window.decorView.postDelayed({ if (!isDestroyed) LocalAdb.warmUp(this) }, 1500)
        }
        MediaNotificationService.reconnect(this)
        Services.start(this)
        handleCarLink(intent)
        handleNaviIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!shellOnly) {
            handleCarLink(intent)
            handleNaviIntent(intent)
        }
    }

    /**
     * 调试入口：`am start -n yuri.deepal.desktop/dev.deepal.desktop.DesktopActivity --es navi "lon,lat,name"`
     * 在托管的高德里直接起导航，`--es navi stop` 结束。托管界面要几秒才建好，所以延迟执行并靠重试。
     */
    private fun handleNaviIntent(intent: Intent?) {
        if (shellOnly || intent?.action == Intent.ACTION_MAIN) return
        val spec = intent?.getStringExtra("navi") ?: return
        window.decorView.postDelayed({
            if (isDestroyed) return@postDelayed
            if (spec == "stop") {
                Log.i(kLogTag, "结束导航 -> ${activityViews.hostedStopNavi()}")
                return@postDelayed
            }
            val parts = spec.split(",")
            val lon = parts.getOrNull(0)?.toDoubleOrNull()
            val lat = parts.getOrNull(1)?.toDoubleOrNull()
            if (lon == null || lat == null) {
                Log.w(kLogTag, "navi 参数格式应为 lon,lat[,name]")
                return@postDelayed
            }
            val name = parts.drop(2).joinToString(",").ifEmpty { "目的地" }
            Log.i(kLogTag, "起导航 $lon,$lat,$name -> ${activityViews.hostedStartNavi(lon, lat, name)}")
        }, 3000)
    }

    /** C++ 侧入口：在托管的高德里直接起驾车导航。 */
    fun startNavigation(lon: Double, lat: Double, name: String): Boolean = activityViews.hostedStartNavi(lon, lat, name)

    /** 仅在托管会话仍有效且序号与选点一致时启动导航。 */
    fun navigateToPoint(request: Int): Boolean {
        val map = application as? HostedMapStartup ?: return false
        return window.decorView.post {
            if (isDestroyed || !activityViews.hostedActive || !map.navigateToPoint(request, this)) {
                Native.publishText(Channel.SETTINGS, SettingsKey.MESSAGE, "选点已失效，请重新选择地点")
            }
        }
    }

    /** C++ 侧入口：结束导航。 */
    fun stopNavigation(): Boolean = activityViews.hostedStopNavi()

    /** 桌面齿轮面板选中的高德页面，由当前导航卡片打开。 */
    fun openMapSetting(id: Int): Boolean = activityViews.openMapSetting(id)

    /** 手机互联面板的入口：桌面菜单或其他入口用这个动作打开扫码登录与账号状态。 */
    private fun handleCarLink(intent: Intent?) {
        if (shellOnly) return
        if (intent?.action == CarLinkHook.ACTION_SHOW && activityViews.hostedActive) {
            CarLinkHook.show()
        }
    }

    /** 把已有桌面任务带回前台；配合新入口占位实例的退出，避免留下两个桌面。 */
    private fun bringExistingToFront(previous: DesktopActivity) {
        runCatching {
            val tasks = getSystemService(ActivityManager::class.java)?.appTasks.orEmpty()
            val target = tasks.firstOrNull {
                it.taskInfo.taskId != taskId &&
                    (it.taskInfo.baseActivity?.packageName == packageName || it.taskInfo.topActivity?.packageName == packageName)
            }
            target?.moveToFront()
        }.onFailure { Log.w(kLogTag, "无法把已有桌面任务移到前台", it) }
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

    /** 供原生区分合并包与独立包，首帧就能绘制正确的卡片。 */
    fun hasHostedMap(): Boolean = activityViews.hostedActive

    /** 桌面 GL 首帧提交后的刷新回调。地图和桌面共用 Android 主线程。 */
    fun onDesktopPresented(): Boolean {
        runOnUiThread {
            if (!isDestroyed && !isFinishing) {
                Log.i(kLogTag, "桌面首帧已提交")
                activityViews.onDesktopPresented()
            }
        }
        return true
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
        activityViews.touch(token, action, down, time, points)
    }

    /** 原生同步托管窗口在内容区内的像素矩形；位置由桌面布局决定，窗口由系统合成在桌面之下。 */
    fun hostedPlace(slot: Int, left: Int, top: Int, width: Int, height: Int, interactive: Boolean, layoutId: Long): Boolean {
        runOnUiThread {
            if (!isDestroyed) activityViews.hostedPlace(slot, left, top, width, height, interactive, layoutId)
        }
        return true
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

    /** 是否有需要响应返回键的桌面弹层或浮窗。 */
    val backIntercepting: Boolean get() = intercepting

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // 合并包沿用了高德的设置，系统不启用 OnBackInvokedCallback，返回键走传统路径。
        Native.publishInt(Channel.SHELL, ShellKey.BACK, 0)
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (!shellOnly) activityViews.onDesktopTopChanged(isTopResumedActivity)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !shellOnly) DesktopSettings.reapplyWindow(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (shellOnly) return
        syncNavigationBar(newConfig)
        DesktopSettings.reapplyWindow(this)
        // 日夜、字体缩放和动画开关在这里推送给 native，不需要每秒查询。
        Services.onConfigurationChanged(this)
        activityViews.onDesktopAppearanceChanged()
        window.decorView.post { updateGestureExclusion() }
    }

    /**
     * 卡片顶部与三点拖柄落在系统手势区时会触发状态栏下拉。
     * 只排除桌面状态栏下方、系统强制手势区内的卡片顶边，保留状态栏本身的下拉入口。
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
        if (shellOnly) return
        DesktopSettings.reapplyWindow(this)
        Services.onResume()
    }

    override fun onPause() {
        if (shellOnly) {
            super.onPause()
            return
        }
        // 托管界面压在桌面上时桌面只是暂时让出前台，状态栏开关保持不变，离开前台时再恢复。
        if (!activityViews.hostedActive) {
            systemBarGuards.set(0)
            setSystemBarsEnabled(true)
        }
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
        val dark = Appearance.isDark(config)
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

    /** 发起运行时权限申请并登记等待状态；结果在 onRequestPermissionsResult 里清除。 */
    internal fun requestRuntimePermissions(permissions: Array<String>, requestCode: Int) {
        pendingPermissions.add(requestCode)
        try {
            requestPermissions(permissions, requestCode)
        } catch (error: Throwable) {
            pendingPermissions.remove(requestCode)
            throw error
        }
    }

    /** 请求附近设备与定位权限，结果回到 Activity 后重新扫描。 */
    fun wifiRequestPermissions(): Boolean {
        runOnUiThread {
            if (!isDestroyed) requestRuntimePermissions(WifiService.requiredPermissions(), kWifiPermissionRequest)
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
        if (pendingPermissions.remove(requestCode) && pendingPermissions.isEmpty()) {
            activityViews.hostedPermissionsSettled()
        }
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
        if (shellOnly) {
            super.onStart()
            return
        }
        super.onStart()
        Services.onStart(this)
        activityViews.resume()
    }

    override fun onStop() {
        if (shellOnly) {
            super.onStop()
            return
        }
        Services.onStop()
        activityViews.pause()
        systemBarGuards.set(0)
        setSystemBarsEnabled(true)
        super.onStop()
    }

    override fun onDestroy() {
        if (shellOnly) {
            // 占位实例没有启动任何服务或原生窗口，直接交给 NativeActivity 释放胶水即可。
            super.onDestroy()
            return
        }
        if (current === this) {
            current = null
            running = false
        }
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
