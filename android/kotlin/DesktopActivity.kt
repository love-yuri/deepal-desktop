package dev.deepal.desktop

import android.app.NativeActivity
import android.os.Bundle
import android.system.Os
import java.io.File

/** 原生桌面宿主。Android 只负责生命周期、平台窗口和服务。 */
class DesktopActivity : NativeActivity() {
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
        VehicleData.start(this)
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

    override fun onStart() {
        super.onStart()
        map.resume()
    }

    override fun onStop() {
        map.pause()
        super.onStop()
    }

    override fun onDestroy() {
        map.close()
        VehicleData.stop()
        super.onDestroy()
    }
}
