package dev.deepal.desktop.amap

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.autonavi.minimap.lite.NewMapApplication
import dev.deepal.desktop.DesktopActivity
import dev.deepal.desktop.amap.carlink.CarLink
import dev.deepal.desktop.shell.HostedMapStartup

/**
 * 仅用于合并包主进程。保留原有的 attachBaseContext 和 Provider 初始化顺序，
 * 把加载地图模块和引擎的 onCreate 留给桌面首帧。高德依赖主线程，不能丢到工作线程执行。
 */
internal class DesktopMapApplication : NewMapApplication(), HostedMapStartup {
    private var pending = false
    private var observer: GuideRouteObserver? = null
    private val publisher by lazy { DomainPublisher() }

    init {
        runCatching { HostedAjx.install() }
            .onFailure { Log.e("DesktopMapApp", "未能关闭 AJX 自动更新", it) }
    }

    override fun pinNavigation() = HostedAjx.pinNavigation()

    override fun navigateToPoint(request: Int, desktop: DesktopActivity): Boolean =
        MapPoint.navigate(request, desktop)

    override fun navigationDiagnostics(): String {
        val route = observer?.diagnostics() ?: "guide=unavailable"
        return "${CarLink.planDiagnostics()} $route ${publisher.diagnostics()} domainAck=unavailable"
    }

    override fun observeNavigation(): AutoCloseable {
        publisher.start()
        val route = GuideRouteObserver(publisher)
        observer = route
        val zoom = runCatching { FollowZoom() }
            .onFailure { Log.w("DesktopMapApp", "跟车缩放监听不可用", it) }.getOrNull()
        return AutoCloseable {
            if (observer === route) observer = null
            route.close()
            publisher.stop()
            zoom?.close()
        }
    }

    override fun onCreate() {
        pending = true
        // 进程也可能只为 Provider 启动。若没有桌面接手，在主队列处理完启动消息后正常初始化。
        Handler(mainLooper).post {
            if (!DesktopActivity.running) startMap()
        }
    }

    override fun startMap() {
        if (!pending) return
        check(Looper.myLooper() == mainLooper)
        pending = false
        Log.i("DesktopMapApp", "开始初始化高德")
        super.onCreate()
    }
}
