package dev.deepal.desktop

import android.app.NativeActivity
import android.os.Bundle
import android.system.Os
import java.io.File

/** 原生桌面宿主。Android 只负责生命周期、平台窗口和服务。 */
class DesktopActivity : NativeActivity() {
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

    override fun onDestroy() {
        VehicleData.stop()
        super.onDestroy()
    }
}
