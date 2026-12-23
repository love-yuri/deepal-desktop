package dev.deepal.desktop.shell

/** 原厂导航锁定横屏。窄卡保留实际宽度，输出取能维持横屏的最大偶数高度。 */
internal fun cardOutputHeight(width: Int, height: Int, factoryNavigation: Boolean): Int =
    if (factoryNavigation && width in 3..height) (width - 1) and -2 else height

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
