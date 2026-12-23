package dev.deepal.desktop.shell

/** 原厂导航分屏状态把内容容器右边距固定为 1692px；补回这段右边距并加上卡片宽度作为输出宽度。 */
private const val kNavigationSplitRightMargin = 1692

/** 原厂导航锁定横屏。窄卡按卡片宽度加 1692px 输出，减掉右边距后内容正好铺满卡片；其余情况按卡片尺寸输出。 */
internal fun cardOutputWidth(width: Int, height: Int, factoryNavigation: Boolean): Int =
    if (factoryNavigation && width in 1..height) width + kNavigationSplitRightMargin else width

/** 每个稳定尺寸最多自动重建一次导航。弹层开关和动画中的临时隐藏不重置次数。 */
internal class CardRecovery(private val navigation: Boolean) {
    private var retried = false
    private var retryOnResize = false
    private var blacks = 0
    private var resizeTime = 0L
    val checkingBlack get() = blacks > 0
    var failed = false
        private set

    fun resized(now: Long) {
        blacks = 0
        resizeTime = now
        retried = false
        if (retryOnResize) failed = false
    }

    fun resetSamples() {
        blacks = 0
    }

    /** 重排期间多等几帧，避免把窗口重绘中的黑帧当作导航退出。 */
    fun sustainedBlack(now: Long): Boolean =
        ++blacks >= 3 && (!navigation || now - resizeTime >= 5000L)

    fun fail(transient: Boolean, restart: Boolean): Boolean {
        retryOnResize = navigation && transient
        val retry = retryOnResize && restart && !retried
        if (retry) retried = true
        failed = !retry
        return retry
    }
}
