package dev.deepal.desktop.shell

import android.content.Context
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.deepal.desktop.core.Worker
import dev.deepal.desktop.core.Workers
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

/**
 * 高德的 3D 车头朝上模式仍会提前向弯心转动相机。车道级独立读取 LaneVisionConfig，
 * 因此只在桌面副本里取消预转和横向偏移，保留引擎按车向旋转地图和动态调整缩放、俯仰的能力。
 */
internal class HostedLaneCamera(context: Context) {
    private companion object {
        const val kVision = "LaneVisionConfig.data"
        val writeLock = Any()
    }

    private val bundles = File(context.filesDir, "extlib")
    private val source = File(bundles, "amap_bundle_cloud_rtk_map_res")
    private val cache = File(context.cacheDir, "deepal-lane")
    private val main = Handler(Looper.getMainLooper())
    private var observer: FileObserver? = null
    @Volatile private var revision = 0L // 主线程递增，取消已过期或界面销毁前排队的配置任务
    private val refresh = Runnable {
        val current = ++revision
        Workers.run(Worker.Io) {
            synchronized(writeLock) {
                if (current == revision) prepare()
            }
        }
    }

    // 初次导航时资源可能尚未下载，更新时高德也可能整体替换目录。
    fun attach() {
        detach()
        watchDirectories()
        refresh.run()
    }

    private fun watchDirectories() {
        observer?.stopWatching()
        val dirs = if (bundles.isDirectory) listOf(bundles, source).filter { it.isDirectory }
            else listOfNotNull(bundles.parentFile)
        val events = FileObserver.CREATE or FileObserver.MOVED_TO or FileObserver.CLOSE_WRITE
        observer = object : FileObserver(dirs, events) {
            override fun onEvent(event: Int, path: String?) {
                if (path != bundles.name && path != source.name && path != kVision) return
                main.post {
                    if (observer !== this) return@post
                    if (path != kVision) watchDirectories()
                    main.removeCallbacks(refresh)
                    main.postDelayed(refresh, 60)
                }
            }
        }
        observer?.startWatching()
    }

    fun detach() {
        revision++
        observer?.stopWatching()
        observer = null
        main.removeCallbacksAndMessages(null)
    }

    private fun prepare() {
        val target = File(cache, kVision)
        runCatching {
            val original = File(source, kVision)
            if (!original.isFile) {
                target.delete()
                return
            }
            val config = JSONObject(original.readText())
            for (layout in listOf("portrait", "landscape")) {
                val profile = config.getJSONObject(layout)
                check(profile.getJSONObject("lookDis").getJSONObject("dynamicRange").has("maxCurveAngle"))
                alignCamera(profile)
            }

            // 其余资源沿用当前下载版本。最后原子发布配置，未就绪时导航页仍用原目录。
            cache.mkdirs()
            for (file in checkNotNull(source.listFiles())) {
                if (file.name == kVision) continue
                val link = File(cache, file.name).toPath()
                if (!Files.isSymbolicLink(link)) Files.createSymbolicLink(link, file.toPath())
            }
            val temp = File(cache, "$kVision.tmp")
            temp.writeText(config.toString())
            Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE)
        }.onFailure {
            target.delete()
            Log.w("HostedLaneCamera", "车道级沿用原始相机配置", it)
        }
    }

    private fun alignCamera(profile: JSONObject) {
        for (key in profile.keys()) {
            if (key.startsWith("bike_")) continue
            when (val value = profile.get(key)) {
                is JSONObject -> alignCamera(value)
                // 接近路口时引擎还会按 centerRatioMax 横移投影中心，与弯道预转相互独立。
                is Number -> when (key) {
                    "maxCurveAngle", "cameraMoveAngle", "centerRatioMax" -> profile.put(key, 0)
                }
            }
        }
    }
}
