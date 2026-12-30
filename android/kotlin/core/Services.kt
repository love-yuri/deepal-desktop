package dev.deepal.desktop.core

import android.app.Activity
import android.animation.ValueAnimator
import android.content.res.Configuration
import dev.deepal.desktop.Native
import dev.deepal.desktop.hvac.HvacService
import dev.deepal.desktop.media.MediaService
import dev.deepal.desktop.shell.DesktopSettings
import dev.deepal.desktop.status.StatusService
import dev.deepal.desktop.vehicle.VehicleService
import dev.deepal.desktop.wifi.WifiService

/** 系统外观位：bit0 深色，bit1 关闭动画，bit8 起为字体缩放百分比。 */
internal object Appearance {
    /** 桌面、系统导航栏与托管地图共用同一个日夜判断。 */
    fun isDark(config: Configuration): Boolean =
        config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    /** 读取当前系统外观位；native 启动时同步取一次，之后在配置变化时推送。 */
    fun flags(activity: Activity): Int {
        val config = activity.resources.configuration
        val dark = isDark(config)
        val scale = (config.fontScale * 100).toInt()
        return (scale shl 8) or (if (dark) 1 else 0) or (if (ValueAnimator.areAnimatorsEnabled()) 0 else 2)
    }

    /** 上报当前系统外观。 */
    fun publish(activity: Activity) {
        Native.publishInt(Channel.APPEARANCE, AppearanceKey.FLAGS, flags(activity))
    }
}

/**
 * 各领域服务的启停顺序。它们彼此独立，顺序只决定 native 收到初值的先后；
 * 停止按启动的逆序进行，最后关闭调度器的线程。
 */
internal object Services {
    private var status: StatusService? = null // 顶栏状态随前台生命周期启停

    /** Activity 创建时启动常驻服务。 */
    fun start(activity: Activity) {
        DesktopSettings.start(activity)
        VehicleService.start(activity)
        HvacService.start(activity.applicationContext)
        MediaService.start(activity.applicationContext)
        WifiService.start(activity)
    }

    /** 回到前台后重新核对授权和会话；从授权设置页返回时靠它恢复。 */
    fun onResume() {
        WifiService.resume()
        MediaService.resume()
    }

    /** 进入前台后开始监听顶栏状态。 */
    fun onStart(activity: Activity) {
        status?.stop()
        status = StatusService(activity).also { it.start() }
    }

    /** 离开前台后停止监听顶栏状态。 */
    fun onStop() {
        status?.stop()
        status = null
    }

    /** native 侧初始化完成：各服务重发当前状态，补上启动竞态期间丢掉的上报。 */
    fun onNativeReady(activity: Activity) {
        Appearance.publish(activity)
        DesktopSettings.publish(activity)
        VehicleService.republish()
        HvacService.republish()
        MediaService.republish()
        WifiService.republish()
        status?.republish()
    }

    /** 系统配置变化后推送外观；界面据此切换日夜、字体缩放和动画开关。 */
    fun onConfigurationChanged(activity: Activity) {
        Appearance.publish(activity)
    }

    /** Activity 销毁时停止全部服务并关闭调度器线程。 */
    fun stop() {
        DesktopSettings.stop()
        onStop()
        MediaService.stop()
        WifiService.stop()
        HvacService.stop()
        VehicleService.stop()
        Workers.stop()
    }
}
