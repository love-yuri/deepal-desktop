package dev.deepal.desktop.shell

import android.app.Activity
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager

private const val kDialogWidth = 960
private const val kDialogHeight = 1040
private const val kDialogMargin = 48
private const val kDialogRadius = 42f

/** 保留高德原生账号页的焦点、输入法和验证回调，只改变它在桌面上的窗口边界。 */
internal fun configureAccountDialog(activity: Activity) {
    val window = activity.window
    val decor = window.decorView
    window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    window.setDimAmount(0.26f)
    window.setGravity(Gravity.CENTER)
    activity.setFinishOnTouchOutside(true)
    decor.outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, kDialogRadius)
        }
    }
    decor.clipToOutline = true

    // 高德还会把内容的左右 padding 扣作安全区。由系统在键盘上方居中整个窗口，避免二次缩进。
    val ime = WindowInsets.Type.ime()
    window.setDecorFitsSystemWindows(false)
    window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
    window.attributes = window.attributes.apply {
        fitInsetsTypes = ime
        fitInsetsSides = WindowInsets.Side.BOTTOM
    }
    fun resize() {
        val metrics = activity.windowManager.currentWindowMetrics
        val available = metrics.bounds.height() - metrics.windowInsets.getInsets(ime).bottom
        val width = (metrics.bounds.width() - 2 * kDialogMargin).coerceIn(1, kDialogWidth)
        val height = (available - 2 * kDialogMargin).coerceIn(1, kDialogHeight)
        if (window.attributes.width != width || window.attributes.height != height) {
            window.setLayout(width, height)
        }
    }
    resize()
    decor.viewTreeObserver.addOnGlobalLayoutListener { resize() }
}
