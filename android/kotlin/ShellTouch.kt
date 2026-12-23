package dev.deepal.desktop

import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import dev.deepal.desktop.shell.ShellDisplays
import dev.deepal.desktop.shell.TouchPacket
import dev.deepal.desktop.shell.kAccepted
import dev.deepal.desktop.shell.kTouchMagic
import dev.deepal.desktop.shell.kTouchTag
import dev.deepal.desktop.shell.kMaxPointers
import dev.deepal.desktop.shell.kPointerStride
import dev.deepal.desktop.shell.kRejected
import dev.deepal.desktop.shell.kReleased
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest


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
