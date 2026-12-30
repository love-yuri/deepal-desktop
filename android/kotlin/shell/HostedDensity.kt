package dev.deepal.desktop.shell

import android.app.Activity
import android.content.Context
import android.content.res.Resources
import android.util.Log
import java.lang.ref.WeakReference

private const val kMapDensity = 1.67f // 转向卡约 112 px，底部单侧按钮约 99 px

/**
 * AJX 会缓存转向箭头和距离的像素尺寸，换位时只重排容器和路名。
 * 2560 宽桌面使用统一密度，由上下布局按窗口宽度收放，避免分屏变化后文字重叠。
 */
internal class HostedDensity(private val activity: Activity) {
    private class Snapshot(val resources: Resources) {
        val density = resources.displayMetrics.density
        val scaled = resources.displayMetrics.scaledDensity
        val dpi = resources.displayMetrics.densityDpi
        val configDpi = resources.configuration.densityDpi
    }

    private val original = listOf(activity.resources, activity.application.resources).distinct().map(::Snapshot)

    /** 高德创建地图与引导组件前应用，整个托管窗口共用一套尺寸换算。 */
    fun apply() {
        val dpi = (kMapDensity * 160f).toInt()
        for (state in original) {
            state.resources.displayMetrics.density = kMapDensity
            state.resources.displayMetrics.scaledDensity = kMapDensity
            state.resources.displayMetrics.densityDpi = dpi
            state.resources.configuration.densityDpi = dpi
        }
        syncAjx(activity, kMapDensity)
    }

    /** 托管结束后分别还原 Activity 和应用的原始密度及字号缩放。 */
    fun restore() {
        for (state in original) {
            state.resources.displayMetrics.density = state.density
            state.resources.displayMetrics.scaledDensity = state.scaled
            state.resources.displayMetrics.densityDpi = state.dpi
            state.resources.configuration.densityDpi = state.configDpi
        }
        syncAjx(activity.applicationContext, activity.application.resources.displayMetrics.density)
    }

    private fun syncAjx(context: Context, density: Float) {
        runCatching {
            val utils = Class.forName("com.autonavi.minimap.ajx3.util.DimensionUtils")
            utils.getDeclaredField("d").apply { isAccessible = true }.set(null, WeakReference(context))
            utils.getDeclaredField("a").apply { isAccessible = true }.setFloat(null, density)
        }.onFailure { Log.w("HostedAmap", "无法同步高德页面密度", it) }
    }
}
