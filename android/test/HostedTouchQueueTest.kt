package dev.deepal.desktop

import android.view.MotionEvent
import dev.deepal.desktop.shell.HostedTouchQueue

/** 纯 JVM 测试。模拟主线程落后于输入，并逐项核对最终分发顺序。 */
fun main() {
    val pending = ArrayDeque<Runnable>()
    val received = mutableListOf<Long>()
    val queue = HostedTouchQueue(pending::addLast) { _, _, _, time, points ->
        check(points[1] == time.toFloat())
        received += time
    }
    fun send(action: Int, time: Long, token: Long = 1, down: Long = 1000, fingers: Int = 1) {
        queue.enqueue(token, action, down, time, FloatArray(5 * fingers).apply { this[1] = time.toFloat() })
    }
    fun drain() {
        while (pending.isNotEmpty()) pending.removeFirst().run()
    }

    send(MotionEvent.ACTION_DOWN, 1000)
    for (i in 1001L..1100L) send(MotionEvent.ACTION_MOVE, i)
    check(pending.size == 2)
    send(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), 1101, fingers = 2)
    send(MotionEvent.ACTION_MOVE, 1102, fingers = 2)
    send(MotionEvent.ACTION_MOVE, 1103, fingers = 2)
    send(MotionEvent.ACTION_POINTER_UP or (1 shl 8), 1104, fingers = 2)
    send(MotionEvent.ACTION_MOVE, 1105)
    send(MotionEvent.ACTION_UP, 1106)
    drain()
    check(received == listOf(1000L, 1100L, 1101L, 1103L, 1104L, 1105L, 1106L))

    received.clear()
    send(MotionEvent.ACTION_MOVE, 1200)
    send(MotionEvent.ACTION_MOVE, 1201, token = 2)
    send(MotionEvent.ACTION_MOVE, 1202, token = 2, down = 1199)
    send(MotionEvent.ACTION_CANCEL, 1203, token = 2, down = 1199)
    drain()
    check(received == listOf(1200L, 1201L, 1202L, 1203L))

    received.clear()
    send(MotionEvent.ACTION_MOVE, 1300)
    pending.clear()
    queue.clear()
    send(MotionEvent.ACTION_MOVE, 1301)
    drain()
    send(MotionEvent.ACTION_MOVE, 1302)
    drain()
    check(received == listOf(1301L, 1302L))
    println("托管地图触摸队列测试通过")
}
