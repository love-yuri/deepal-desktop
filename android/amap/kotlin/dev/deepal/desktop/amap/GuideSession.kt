package dev.deepal.desktop.amap

/** 只在本进程交付高德的实车主路线。切线、结束和数据失效都要先撤回旧路线。 */
internal class GuideSession(
    private val read: (GuideProgress) -> GuideRoute,
    private val output: Output,
) {
    companion object {
        const val kTimeoutMillis = 5000L
    }

    interface Output {
        fun onRoute(route: GuideRoute, progress: GuideProgress)
        fun onProgress(progress: GuideProgress)
        fun onEnd(reason: End, updates: Int)
    }

    enum class End { STOP, CHANGED, TIMEOUT, INVALID, DETACHED }

    private var current: GuideRoute? = null
    private var updates = 0
    var deadline = 0L
        private set

    // 调用方在同一把锁下处理 AJX、超时和托管销毁。时钟包含车机休眠时间。
    fun accept(progress: GuideProgress, now: Long) {
        expire(now)
        val previous = current
        if (previous == null || previous.pathId != progress.pathId || previous.metres != progress.metres) {
            end(End.CHANGED)
            val next = read(progress)
            check(next.pathId == progress.pathId && next.metres == progress.metres) { "路线与引导不匹配" }
            current = next
            output.onRoute(next, progress)
        } else {
            output.onProgress(progress)
        }
        updates++
        deadline = now + kTimeoutMillis
    }

    fun expire(now: Long) {
        if (current != null && now >= deadline) end(End.TIMEOUT)
    }

    fun end(reason: End) {
        if (current == null) return
        current = null
        val count = updates
        updates = 0
        deadline = 0L
        output.onEnd(reason, count)
    }
}
