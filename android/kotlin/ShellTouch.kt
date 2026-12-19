package dev.deepal.desktop

import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

private const val kTouchMagic = 1179930673
private const val kTouchTag = "ShellTouch"
private const val kMaxPointers = 16
private const val kPointerStride = 10
private const val kRejected = 0
private const val kAccepted = 1
private const val kReleased = 2

/**
 * 由 shell 身份的 app_process 执行的触摸注入器。
 * 桌面进程从原生输入队列接收触摸，通过回环 socket 把带 displayId 的手势交给这里注入。
 */
class ShellTouch private constructor() {
    private val active = HashMap<Int, TouchPacket>()
    private val setDisplay = InputEvent::class.java.getDeclaredMethod("setDisplayId", Int::class.javaPrimitiveType).apply {
        isAccessible = true
    }
    private val inputManager: Any
    private val inject: java.lang.reflect.Method

    init {
        val (manager, method) = try {
            val type = Class.forName("android.hardware.input.InputManagerGlobal")
            type.getDeclaredMethod("getInstance").invoke(null) to
                type.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        } catch (_: Throwable) {
            val type = Class.forName("android.hardware.input.InputManager")
            type.getDeclaredMethod("getInstance").invoke(null) to
                type.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        }
        inputManager = requireNotNull(manager) { "无法取得 InputManager" }
        inject = method
    }

    private fun accept(packet: TouchPacket): Boolean {
        if (packet.maskedAction() == MotionEvent.ACTION_DOWN) cancel(packet.displayId)
        if (!packet.follows(active[packet.displayId])) {
            cancel(packet.displayId)
            return false
        }
        if (!inject(packet)) {
            cancel(packet.displayId)
            return false
        }
        val next = packet.afterEvent()
        if (next == null) active.remove(packet.displayId) else active[packet.displayId] = next
        return true
    }

    private fun cancel(displayId: Int) {
        val packet = active.remove(displayId) ?: return
        runCatching { inject(packet.cancel()) }
    }

    private fun cancelAll() {
        for (displayId in active.keys.toList()) cancel(displayId)
    }

    private fun inject(packet: TouchPacket): Boolean {
        val event = packet.toMotionEvent()
        return try {
            setDisplay.invoke(event, packet.displayId)
            inject.invoke(inputManager, event, 0) == true
        } catch (error: Throwable) {
            Log.w(kTouchTag, "触摸注入失败", error)
            false
        } finally {
            event.recycle()
        }
    }

    private fun serve(port: Int, token: String, ownerUid: Int) {
        val expected = token.toByteArray(StandardCharsets.UTF_8)
        ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 120_000
            while (true) {
                val client = try {
                    server.accept()
                } catch (_: java.net.SocketTimeoutException) {
                    return
                } catch (_: IOException) {
                    return
                }
                client.use { socket ->
                    try {
                        socket.tcpNoDelay = true
                        socket.soTimeout = 3000
                        val input = DataInputStream(socket.getInputStream())
                        val output = DataOutputStream(socket.getOutputStream())
                        val received = input.readUTF().toByteArray(StandardCharsets.UTF_8)
                        if (!MessageDigest.isEqual(expected, received)) return@use
                        val displays = ShellDisplays(ownerUid)
                        try {
                            displays.register(token)
                            output.writeInt(kTouchMagic)
                            output.flush()
                            socket.soTimeout = 0
                            while (true) {
                                val packet = TouchPacket.read(input)
                                // 关闭卡片时 Binder 释放可能先于队列里的最后一帧，丢弃旧事件，保留其他槽位。
                                val status = synchronized(displays) {
                                    if (!displays.owns(packet.displayId)) {
                                        active.remove(packet.displayId)
                                        kReleased
                                    } else if (accept(packet)) kAccepted else kRejected
                                }
                                output.writeByte(status)
                                output.flush()
                            }
                        } catch (error: Throwable) {
                            if (error !is IOException) Log.w(kTouchTag, "显示助手会话失败", error)
                        } finally {
                            cancelAll()
                            displays.close()
                        }
                        return
                    } catch (_: Throwable) {
                        cancelAll()
                    }
                }
            }
        }
    }

    companion object {
        /** 仅允许 shell 或 root 身份运行；由本机 ADB 以 app_process 启动。 */
        @JvmStatic
        fun main(args: Array<String>) {
            val uid = android.os.Process.myUid()
            if (uid != 2000 && uid != 0) return
            if (args.size != 3 || args[0] != "--serve") return
            val token = System.getenv("DEEPAL_TOUCH_TOKEN") ?: return
            if (!token.matches(Regex("[0-9a-f]{64}"))) return
            val port = args[1].toIntOrNull() ?: return
            val ownerUid = args[2].toIntOrNull() ?: return
            if (port !in 1024..65535) return
            try {
                @Suppress("DEPRECATION")
                if (android.os.Looper.getMainLooper() == null) android.os.Looper.prepareMainLooper()
                ShellTouch().serve(port, token, ownerUid)
            } catch (error: Throwable) {
                Log.w(kTouchTag, "触摸助手退出", error)
            }
        }
    }
}

/** 桌面进程侧的回环客户端；队列发送保证手势顺序，不阻塞 UI 线程。 */
internal object ShellTouchClient {
    private val queue = LinkedBlockingQueue<TouchPacket>(256)
    private val lock = Any()
    @Volatile private var socket: Socket? = null
    @Volatile private var sender: Thread? = null
    @Volatile var ready = false
        private set

    /** 连接到已启动的 shell 触摸助手；调用方应在后台线程执行。 */
    fun start(port: Int, token: String): Boolean {
        synchronized(lock) {
            if (ready) close()
            repeat(25) {
                val candidate = runCatching {
                    Socket().apply { connect(java.net.InetSocketAddress("127.0.0.1", port), 400) }
                }.getOrNull()
                if (candidate != null) {
                    try {
                        candidate.tcpNoDelay = true
                        candidate.soTimeout = 5000
                        val out = DataOutputStream(candidate.getOutputStream())
                        val inp = DataInputStream(candidate.getInputStream())
                        out.writeUTF(token)
                        out.flush()
                        if (inp.readInt() == kTouchMagic) {
                            candidate.soTimeout = 3000
                            socket = candidate
                            queue.clear()
                            sender = Thread({ sendLoop(out, inp) }, "ShellTouchSender").apply {
                                isDaemon = true
                            }
                            sender?.start()
                            ready = true
                            return true
                        }
                    } catch (error: Throwable) {
                        Log.w(kTouchTag, "触摸助手握手失败", error)
                    }
                    runCatching { candidate.close() }
                }
                Thread.sleep(200)
            }
            return false
        }
    }

    /** 把真实触摸原样入队；未就绪或队列满时返回 false，由调用方走降级路径。 */
    fun forward(packet: TouchPacket): Boolean {
        return ready && queue.offer(packet)
    }

    private fun sendLoop(out: DataOutputStream, inp: DataInputStream) {
        while (Thread.currentThread() === sender) {
            val packet = try {
                queue.poll(1, TimeUnit.SECONDS) ?: continue
            } catch (_: InterruptedException) {
                return
            }
            try {
                packet.write(out)
                out.flush()
                when (inp.readUnsignedByte()) {
                    kAccepted, kReleased -> Unit
                    else -> throw IOException("系统拒绝触摸事件")
                }
            } catch (error: Throwable) {
                Log.w(kTouchTag, "触摸连接断开", error)
                synchronized(lock) { if (Thread.currentThread() === sender) close() }
                return
            }
        }
    }

    private fun close() = synchronized(lock) {
        sender?.interrupt()
        sender = null
        runCatching { socket?.close() }
        socket = null
        queue.clear()
        ready = false
    }
}

/** 单帧触摸数据，最多 16 指。 */
internal class TouchPacket private constructor(
    val displayId: Int,
    val action: Int,
    val downTime: Long,
    val eventTime: Long,
    val metaState: Int,
    val buttonState: Int,
    val deviceId: Int,
    val edgeFlags: Int,
    val source: Int,
    val flags: Int,
    val xPrecision: Float,
    val yPrecision: Float,
    val ids: IntArray,
    val tools: IntArray,
    val values: FloatArray,
) {
    init {
        validate()
    }

    fun maskedAction(): Int = action and 0xff

    fun actionIndex(): Int = (action and 0xff00) shr 8

    private fun validate() {
        require(displayId > 0 && ids.size in 1..kMaxPointers) { "触摸指针数量无效" }
        require(tools.size == ids.size && values.size == ids.size * kPointerStride) { "触摸字段长度不一致" }
        require(downTime >= 0 && eventTime >= downTime) { "触摸时间无效" }
        var seen = 0
        for (index in ids.indices) {
            val id = ids[index]
            require(id in 0..31 && (seen and (1 shl id)) == 0) { "触摸指针编号无效" }
            seen = seen or (1 shl id)
            require(tools[index] in 0..4) { "触摸工具类型无效" }
        }
        for (value in values) require(!value.isNaN() && !value.isInfinite()) { "触摸坐标无效" }
        require(xPrecision > 0f && xPrecision.isFinite() && yPrecision > 0f && yPrecision.isFinite()) { "触摸精度无效" }
        val masked = maskedAction()
        require(masked == MotionEvent.ACTION_DOWN || masked == MotionEvent.ACTION_UP || masked == MotionEvent.ACTION_MOVE ||
            masked == MotionEvent.ACTION_CANCEL || masked == MotionEvent.ACTION_POINTER_DOWN || masked == MotionEvent.ACTION_POINTER_UP) {
            "触摸动作无效"
        }
        require(actionIndex() < ids.size) { "触摸动作索引无效" }
        if (masked == MotionEvent.ACTION_DOWN || masked == MotionEvent.ACTION_UP) require(ids.size == 1) { "单指动作包含多指" }
        if (masked == MotionEvent.ACTION_POINTER_DOWN || masked == MotionEvent.ACTION_POINTER_UP) require(ids.size >= 2) { "多指动作缺少指针" }
    }

    private fun sameIds(other: TouchPacket, skipThis: Int, skipOther: Int): Boolean {
        for (i in ids.indices) {
            if (i == skipThis) continue
            var found = false
            for (j in other.ids.indices) {
                if (j != skipOther && ids[i] == other.ids[j]) {
                    found = true
                    break
                }
            }
            if (!found) return false
        }
        return true
    }

    fun afterEvent(): TouchPacket? {
        val masked = maskedAction()
        if (masked == MotionEvent.ACTION_UP || masked == MotionEvent.ACTION_CANCEL) return null
        if (masked != MotionEvent.ACTION_POINTER_UP) return this
        val length = ids.size - 1
        val nextIds = IntArray(length)
        val nextTools = IntArray(length)
        val nextValues = FloatArray(length * kPointerStride)
        var target = 0
        for (index in ids.indices) {
            if (index == actionIndex()) continue
            nextIds[target] = ids[index]
            nextTools[target] = tools[index]
            System.arraycopy(values, index * kPointerStride, nextValues, target * kPointerStride, kPointerStride)
            target++
        }
        return TouchPacket(displayId, MotionEvent.ACTION_MOVE, downTime, eventTime, metaState, buttonState, deviceId, edgeFlags,
            source, flags, xPrecision, yPrecision, nextIds, nextTools, nextValues)
    }

    fun cancel(): TouchPacket = TouchPacket(displayId, MotionEvent.ACTION_CANCEL, downTime, maxOf(eventTime, SystemClock.uptimeMillis()),
        metaState, buttonState, deviceId, edgeFlags, source, flags, xPrecision, yPrecision, ids, tools, values)

    fun follows(previous: TouchPacket?): Boolean {
        val masked = maskedAction()
        if (masked == MotionEvent.ACTION_DOWN) return ids.size == 1
        if (previous == null || previous.displayId != displayId || previous.downTime != downTime || previous.eventTime > eventTime) return false
        if (masked == MotionEvent.ACTION_CANCEL) {
            return ids.size == previous.ids.size && sameIds(previous, -1, -1)
        }
        if (masked == MotionEvent.ACTION_POINTER_DOWN) {
            return ids.size == previous.ids.size + 1 && sameIds(previous, actionIndex(), -1)
        }
        return ids.size == previous.ids.size && sameIds(previous, -1, -1)
    }

    fun toMotionEvent(): MotionEvent {
        val properties = Array(ids.size) { index ->
            MotionEvent.PointerProperties().apply {
                id = ids[index]
                toolType = tools[index]
            }
        }
        val coords = Array(ids.size) { index ->
            MotionEvent.PointerCoords().apply {
                val base = index * kPointerStride
                x = values[base]
                y = values[base + 1]
                pressure = values[base + 2]
                size = values[base + 3]
                orientation = values[base + 4]
                touchMajor = values[base + 5]
                touchMinor = values[base + 6]
                toolMajor = values[base + 7]
                toolMinor = values[base + 8]
                setAxisValue(25, values[base + 9])
            }
        }
        return MotionEvent.obtain(downTime, eventTime, action, ids.size, properties, coords, metaState, buttonState,
            xPrecision, yPrecision, deviceId, edgeFlags, source, flags)
    }

    fun write(output: DataOutputStream) {
        output.writeInt(kTouchMagic)
        output.writeInt(displayId)
        output.writeInt(action)
        output.writeLong(downTime)
        output.writeLong(eventTime)
        output.writeInt(metaState)
        output.writeInt(buttonState)
        output.writeInt(deviceId)
        output.writeInt(edgeFlags)
        output.writeInt(source)
        output.writeInt(flags)
        output.writeFloat(xPrecision)
        output.writeFloat(yPrecision)
        output.writeInt(ids.size)
        for (index in ids.indices) {
            output.writeInt(ids[index])
            output.writeInt(tools[index])
            for (offset in 0 until kPointerStride) output.writeFloat(values[index * kPointerStride + offset])
        }
    }

    companion object {
        /** 原生按手势锁定目标，坐标按当前虚拟显示器的实际像素尺寸还原。 */
        fun fromCard(displayId: Int, action: Int, down: Long, time: Long, points: FloatArray, width: Int, height: Int): TouchPacket {
            val count = points.size / 5
            require(count in 1..kMaxPointers && points.size == count * 5)
            val ids = IntArray(count) { points[it * 5].toInt() }
            val tools = IntArray(count) { MotionEvent.TOOL_TYPE_FINGER }
            val values = FloatArray(count * kPointerStride)
            for (i in ids.indices) {
                val base = i * kPointerStride
                values[base] = points[5 * i + 1] * width
                values[base + 1] = points[5 * i + 2] * height
                values[base + 2] = points[5 * i + 3]
                values[base + 3] = points[5 * i + 4]
            }
            return TouchPacket(displayId, action, down, time, 0, 0, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
                1f, 1f, ids, tools, values)
        }

        fun read(input: DataInputStream): TouchPacket {
            if (input.readInt() != kTouchMagic) throw IOException("触摸协议版本不匹配")
            val displayId = input.readInt()
            val action = input.readInt()
            val downTime = input.readLong()
            val eventTime = input.readLong()
            val metaState = input.readInt()
            val buttonState = input.readInt()
            val deviceId = input.readInt()
            val edgeFlags = input.readInt()
            val source = input.readInt()
            val flags = input.readInt()
            val xPrecision = input.readFloat()
            val yPrecision = input.readFloat()
            val count = input.readInt()
            if (count !in 1..kMaxPointers) throw IOException("触摸指针数量无效")
            val ids = IntArray(count)
            val tools = IntArray(count)
            val values = FloatArray(count * kPointerStride)
            for (index in 0 until count) {
                ids[index] = input.readInt()
                tools[index] = input.readInt()
                for (offset in 0 until kPointerStride) values[index * kPointerStride + offset] = input.readFloat()
            }
            return try {
                TouchPacket(displayId, action, downTime, eventTime, metaState, buttonState, deviceId, edgeFlags, source, flags,
                    xPrecision, yPrecision, ids, tools, values)
            } catch (error: IllegalArgumentException) {
                throw IOException("触摸帧校验失败", error)
            }
        }
    }
}
