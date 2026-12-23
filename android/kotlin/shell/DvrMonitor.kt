package dev.deepal.desktop.shell

import dev.deepal.desktop.vehicle.L06Signals
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 仅在已授权的本机助手内运行。C518 普通应用没有 EVS 1010 查询授权。
 * 记录仪服务每十秒报告一次当前状态，切换时另有即时通知。过滤限定在该进程，
 * 不保存原文，不接受调用方提供的命令或过滤条件，跨进程只返回三态值。
 */
internal class DvrMonitor : AutoCloseable {
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private var stream: Process? = null
    private var started = 0L
    private var lastRequest = 0L
    private var expires = 0L
    private var state = -1
    private var reading = false

    init {
        timer.scheduleWithFixedDelay({ checkStream() }, 5, 5, TimeUnit.SECONDS)
    }

    @Synchronized
    fun state(): Int {
        val now = SystemClock.elapsedRealtime()
        lastRequest = now
        if (!reading) {
            reading = true
            Thread({ observe() }, "DeepalDvr").start()
        }
        return if (now < expires) state else -1
    }

    private fun observe() {
        var process: Process? = null
        try {
            val pidof = ProcessBuilder("/system/bin/pidof", "com.changan.evs.appservice").start()
            val pid = pidof.inputStream.bufferedReader().use { it.readLine()?.trim()?.toIntOrNull() } ?: return
            val filter = "userCycleRecordSwitch: (true|false), Current State: |broadCycleRecordStatus\\(\\) status:|getRecordStatus: "
            val child = ProcessBuilder("/system/bin/logcat", "-b", "main", "--pid=$pid", "-v", "epoch",
                "-T", "200", "-e", filter).start()
            process = child
            synchronized(this) {
                if (timer.isShutdown) return
                stream = child
                started = SystemClock.elapsedRealtime()
            }
            child.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    val now = System.currentTimeMillis()
                    val (time, value) = L06Signals.recording(line, now) ?: continue
                    synchronized(this) {
                        state = value
                        expires = SystemClock.elapsedRealtime() + L06Signals.DVR_VALID_MS - (now - time)
                    }
                }
            }
        } catch (_: Exception) {
            // 无日志权限或服务退出时失效。
        } finally {
            process?.destroy()
            synchronized(this) {
                stream = null
                reading = false
                expires = 0L
            }
        }
    }

    @Synchronized
    private fun checkStream() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRequest >= 6000 || now > maxOf(started + 20000, expires)) stream?.destroy()
    }

    @Synchronized
    override fun close() {
        timer.shutdownNow()
        stream?.destroy()
    }
}
