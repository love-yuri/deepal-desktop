package dev.deepal.desktop
import dev.deepal.desktop.shell.TouchPacket

import android.view.MotionEvent
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** 纯 JVM 回归：坐标变换、多指顺序、跨屏隔离与传输格式。 */
fun main() {
    val first = floatArrayOf(7f, .25f, .5f, .9f, .2f)
    val second = floatArrayOf(2f, .75f, .25f, .7f, .1f)
    fun packet(action: Int, points: FloatArray, width: Int = 1648, display: Int = 31) =
        TouchPacket.fromCard(display, action, 1000, 1010, points, width, 1212)

    val down = packet(MotionEvent.ACTION_DOWN, first)
    check(down.follows(null) && down.values[0] == 412f && down.values[1] == 606f)
    check(packet(MotionEvent.ACTION_DOWN, first, 824).values[0] == 206f)
    val both = packet(MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), first + second)
    check(both.follows(down) && both.actionIndex() == 1)
    val moved = packet(MotionEvent.ACTION_MOVE, second + first)
    check(moved.follows(both))
    val buffer = ByteArrayOutputStream()
    moved.write(DataOutputStream(buffer))
    val decoded = TouchPacket.read(DataInputStream(ByteArrayInputStream(buffer.toByteArray())))
    check(decoded.ids.contentEquals(moved.ids) && decoded.values.contentEquals(moved.values))
    check(decoded.follows(both))
    val lift = packet(MotionEvent.ACTION_POINTER_UP or (1 shl 8), second + first)
    check(lift.follows(decoded))
    val single = checkNotNull(lift.afterEvent())
    check(single.ids.contentEquals(intArrayOf(2)))
    check(packet(MotionEvent.ACTION_CANCEL, second).follows(single))
    val up = packet(MotionEvent.ACTION_UP, second)
    check(up.follows(single) && up.afterEvent() == null)
    check(!up.follows(null) && !up.follows(down))
    check(!packet(MotionEvent.ACTION_MOVE, first, display = 32).follows(down))
    check(runCatching { packet(MotionEvent.ACTION_DOWN, first, display = 0) }.isFailure)
    check(runCatching { packet(MotionEvent.ACTION_MOVE, first + first) }.isFailure)
    println("CardTouchTest passed")
}
