package dev.deepal.desktop

import android.animation.ValueAnimator
import android.app.NativeActivity
import android.content.res.Configuration
import android.content.Intent
import android.os.Bundle
import android.system.Os
import android.view.WindowInsetsController
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.io.File

/** 原生桌面宿主。Android 只负责生命周期、平台窗口和服务。 */
class DesktopActivity : NativeActivity() {
    private val closeOverlay = OnBackInvokedCallback { dismissOverlay() }
    private var intercepting = false
    private val status by lazy { StatusSignals(this) }
    private val map by lazy { MapHost(this) }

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
        VehicleData.start(this)
        Climate.start(this)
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

    /** 只在主线程更新附属窗口，避免和 NativeActivity 的同步回调互等。 */
    fun placeMap(left: Int, top: Int, width: Int, height: Int, visible: Boolean): Boolean {
        runOnUiThread { if (!isDestroyed) map.place(left, top, width, height, visible) }
        return true
    }

    /** 用户主动打开独立地图任务。 */
    fun launchMap(): Boolean = map.launch()

    /** 向原生侧报告实际首帧或窗口移除事件。 */
    external fun setMapEmbedded(value: Boolean)

    /** 仅在弹窗可见时接管系统返回，退场结束后交还系统。 */
    fun interceptBack(enabled: Boolean): Boolean {
        runOnUiThread {
            if (isDestroyed || enabled == intercepting) return@runOnUiThread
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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncNavigationBar(newConfig)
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

    /** 由原厂空调页处理座椅设置，不在桌面上猜测座椅的加热状态。 */
    fun openClimateSettings(): Boolean = runCatching {
        startActivity(Intent().setClassName("com.wt.airconditioner", "com.wt.airconditioner.ui.activity.AirMainActivity"))
        true
    }.getOrDefault(false)

    fun climateCommand(key: String, delta: Int): Boolean = Climate.command(key, delta)

    override fun onStart() {
        super.onStart()
        status.start()
        map.resume()
    }

    override fun onStop() {
        status.stop()
        map.pause()
        super.onStop()
    }

    override fun onDestroy() {
        interceptBack(false)
        map.close()
        Climate.stop()
        VehicleData.stop()
        super.onDestroy()
    }
}
