package dev.deepal.desktop

import android.animation.ValueAnimator
import android.app.NativeActivity
import android.content.res.Configuration
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.media.AudioManager
import android.os.Bundle
import android.provider.Settings
import java.io.ByteArrayOutputStream
import android.system.Os
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

private const val kWifiPermissionRequest = 0x5749
private const val kDesignWidth = 2560
private const val kStatusBarDesignHeight = 94
private const val kDisableSystemBarsAction = "com.tinnove.globalactions.ACTION_DISABLE_SYSTEM_BARS"
private const val kEnableSystemBarsAction = "com.tinnove.globalactions.ACTION_ENABLE_SYSTEM_BARS"

/** 原生桌面宿主。Android 只负责生命周期、平台窗口和服务。 */
class DesktopActivity : NativeActivity() {
    private val closeOverlay = OnBackInvokedCallback { dismissOverlay() }
    private val gestureExclusionLayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateGestureExclusion() }
    private val systemBarGuards = AtomicInteger(0)
    private var intercepting = false
    private val status by lazy { StatusSignals(this) }
    internal val activityViews = ActivityViews(this)
    private val apps by lazy { AppHost(this) }
    private val clickAudio by lazy { getSystemService(AudioManager::class.java) }

    /** 在加载原生库之前准备资源目录。 */
    override fun onCreate(savedInstanceState: Bundle?) {
        Os.setenv("YURI_FILES_DIR", filesDir.absolutePath, true)
        val stamp = File(filesDir, "resources.version")
        val version = File(applicationInfo.sourceDir).lastModified().toString()
        if (!stamp.exists() || stamp.readText() != version) {
            extract("resources")
            stamp.writeText(version)
        }
        System.loadLibrary("deepal_desktop")
        super.onCreate(savedInstanceState)
        syncNavigationBar(resources.configuration)
        window.decorView.addOnLayoutChangeListener(gestureExclusionLayout)
        window.decorView.post { updateGestureExclusion() }
        // 首帧稳定后再预热本机 ADB，避免和原生桌面初始化抢资源。
        window.decorView.postDelayed({ if (!isDestroyed) LocalAdb.warmUp(this) }, 1500)
        VehicleData.start(this)
        Climate.start(this)
        WifiController.start(this)
        AndroidMedia.start(this)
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

    external fun cardFrame(slot: Int, token: Long, texture: android.graphics.SurfaceTexture?, event: Int)

    fun cardSample(token: Long, status: Int): Boolean {
        runOnUiThread { if (!isDestroyed) activityViews.sample(token, status) }
        return true
    }

    fun cardTouch(token: Long, action: Int, down: Long, time: Long, points: FloatArray) {
        runOnUiThread { if (!isDestroyed) activityViews.touch(token, action, down, time, points) }
    }

    /** 用户主动打开独立地图任务。 */
    fun launchMap(): Boolean = activityViews.launch(ActivityViews.NAVIGATION)

    /** 向原生侧报告实际首帧或窗口移除事件。 */
    external fun setMapEmbedded(value: Boolean)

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

    private external fun dismissOverlay()

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        activityViews.onDesktopTopChanged(isTopResumedActivity)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncNavigationBar(newConfig)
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
        WifiController.resume()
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

    fun appearance(): Int {
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val scale = (resources.configuration.fontScale * 100).toInt()
        return (scale shl 8) or (if (dark) 1 else 0) or (if (ValueAnimator.areAnimatorsEnabled()) 0 else 2)
    }

    /** 按系统触摸提示音配置播放点击声；关闭提示音或静音系统流时由 AudioService 忽略。 */
    fun clickSound(): Boolean {
        val audio = clickAudio ?: return false
        return runCatching {
            audio.playSoundEffect(AudioManager.FX_KEY_CLICK)
            true
        }.getOrDefault(false)
    }

    /** 由原厂空调页处理座椅设置，不在桌面上猜测座椅的加热状态。 */
    fun openClimateSettings(): Boolean = runCatching {
        startActivity(Intent().setClassName("com.wt.airconditioner", "com.wt.airconditioner.ui.activity.AirMainActivity"))
        true
    }.getOrDefault(false)

    fun climateCommand(key: String, target: Int): Boolean = Climate.command(key, target)

    /** 音乐卡片的传输控制；只下发命令，结果以媒体会话回报为准。 */
    fun mediaCommand(action: Int): Boolean = AndroidMedia.command(action)

    /** 音乐卡片拖动进度条后的跳转请求。 */
    fun mediaSeek(positionMs: Long): Boolean = AndroidMedia.seek(positionMs)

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
        WifiController.requestScan()
        return true
    }

    /** 请求附近设备与定位权限，结果回到 Activity 后重新扫描。 */
    fun wifiRequestPermissions(): Boolean {
        runOnUiThread {
            if (!isDestroyed) requestPermissions(WifiController.requiredPermissions(), kWifiPermissionRequest)
        }
        return true
    }

    /** 将面板中的口令交给系统网络请求；不记录也不回显密码。 */
    fun wifiConnect(ssid: ByteArray, security: Int, password: ByteArray, requestId: Int): Boolean {
        WifiController.requestConnect(String(ssid, Charsets.UTF_8), security, String(password, Charsets.UTF_8), requestId)
        return true
    }

    /** 设备允许时尝试开启 Wi-Fi；拒绝时由快照返回提示。 */
    fun wifiEnable(): Boolean {
        WifiController.requestEnable()
        return true
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == kWifiPermissionRequest) WifiController.onPermissionsResult()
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
        ByteArrayOutputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            it.toByteArray()
        }
    }.getOrNull()

    fun selectApp(component: String): Boolean = apps.select(component)
    fun launchApp(): Boolean = apps.launch()
    external fun setAppState(value: Int)

    override fun onStart() {
        super.onStart()
        status.start()
        activityViews.resume()
    }

    override fun onStop() {
        status.stop()
        activityViews.pause()
        super.onStop()
    }

    override fun onDestroy() {
        systemBarGuards.set(0)
        setSystemBarsEnabled(true)
        interceptBack(false, false)
        window.decorView.removeOnLayoutChangeListener(gestureExclusionLayout)
        activityViews.close()
        Climate.stop()
        VehicleData.stop()
        WifiController.stop()
        AndroidMedia.stop()
        super.onDestroy()
    }
}
