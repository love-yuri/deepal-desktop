package dev.deepal.desktop
import dev.deepal.desktop.shell.*

/** 分屏尺寸、重绘黑帧、重试上限和退出行为。 */
fun main() {
    for (height in listOf(1024, 1184)) {
        for (width in listOf(744, 824, 960)) {
            check(cardOutputHeight(width, height, true) == width - 2)
            check(cardOutputHeight(width, height, false) == height)
        }
        for (width in listOf(1648, 1728, 2496)) {
            check(cardOutputHeight(width, height, true) == height)
        }
    }
    check(cardOutputHeight(960, 900, true) == 900)

    val map = CardRecovery(navigation = true)
    map.resized(1000)
    for (time in 1000L..5000L step 1000L) check(!map.sustainedBlack(time))
    check(map.checkingBlack)
    map.resetSamples()
    check(!map.checkingBlack)
    check(!map.sustainedBlack(6000))
    check(!map.sustainedBlack(7000))
    check(map.sustainedBlack(8000))
    check(map.fail(transient = true, restart = true) && !map.failed)
    map.resetSamples()
    check(!map.fail(transient = true, restart = true) && map.failed)
    map.resized(9000)
    check(!map.failed && !map.checkingBlack)
    check(map.fail(transient = true, restart = true))
    check(!map.fail(transient = true, restart = false) && map.failed)
    map.resized(10000)
    check(!map.failed)

    // 独立打开或权限被拒后，即使切换布局也不把任务抢回副屏。
    check(!map.fail(transient = false, restart = true))
    map.resized(11000)
    check(map.failed)

    val app = CardRecovery(navigation = false)
    app.resized(1000)
    check(!app.sustainedBlack(1000) && !app.sustainedBlack(2000) && app.sustainedBlack(3000))
    check(!app.fail(transient = true, restart = true))
    app.resized(4000)
    check(app.failed)
    println("CardRecoveryTest passed")
}
