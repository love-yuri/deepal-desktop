package dev.deepal.desktop.shell

/**
 * 原生输入线程提交、主线程分发。只有积压的连续 MOVE 可以被同一手势的更新位置替换。
 * 按下、增减手指、抬起和取消始终保留在原位置。JNI 每次传入独立的坐标数组。
 */
internal class HostedTouchQueue(
    private val post: (Runnable) -> Unit,
    private val dispatch: (Long, Int, Long, Long, FloatArray) -> Unit,
) {
    private class Move(val token: Long, val down: Long, var time: Long, var points: FloatArray)
    private var tail: Move? = null

    @Synchronized
    fun enqueue(token: Long, action: Int, down: Long, time: Long, points: FloatArray) {
        if (action != android.view.MotionEvent.ACTION_MOVE) {
            tail = null
            post(Runnable { dispatch(token, action, down, time, points) })
            return
        }
        val last = tail
        if (last != null && last.token == token && last.down == down && last.points.size == points.size) {
            last.time = time
            last.points = points
            return
        }
        val move = Move(token, down, time, points)
        tail = move
        post(Runnable {
            synchronized(this) {
                if (tail === move) tail = null
            }
            dispatch(token, action, down, move.time, move.points)
        })
    }

    @Synchronized
    fun clear() {
        tail = null
    }
}
