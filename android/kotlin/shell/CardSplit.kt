package dev.deepal.desktop.shell

import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import dev.deepal.desktop.core.Worker
import dev.deepal.desktop.core.Workers

/**
 * 原厂导航左侧分屏状态。key_launcher_split_screen=1 时导航隐藏右侧控件，
 * 只保留左侧可见区域的界面；窄卡按分屏区全宽渲染后由桌面截取左侧。
 * 普通安装经本机 ADB shell 写入，平台签名构建直接写 Settings.Global。
 */
internal object CardSplitSetting {
    private const val TAG = "CardSplit"
    private const val kKey = "key_launcher_split_screen"
    private const val kToggleDelayMs = 150L

    private val lock = Any()
    private var context: Context? = null
    private var desired = false
    private var dirty = false
    private var toggleOnce = false
    private var running = false

    /** 新的导航会话开始前先写回 0，保证观察者能收到 0 到 1 的变化。 */
    fun reset(context: Context) {
        request(context, false, toggle = true)
    }

    /** 按当前卡片布局写入分屏状态。 */
    fun apply(context: Context, split: Boolean, toggle: Boolean = false) {
        request(context, split, toggle)
    }

    private fun request(ctx: Context, split: Boolean, toggle: Boolean) {
        synchronized(lock) {
            context = ctx.applicationContext
            desired = split
            if (toggle) toggleOnce = true
            dirty = true
            if (!running) {
                running = true
                Workers.run(Worker.Io) { drain() }
            }
        }
    }

    private fun drain() {
        while (true) {
            val ctx: Context
            val want: Boolean
            val toggle: Boolean
            synchronized(lock) {
                if (!dirty) {
                    running = false
                    return
                }
                val current = context
                if (current == null) {
                    dirty = false
                    running = false
                    return
                }
                ctx = current
                dirty = false
                want = desired
                toggle = want && toggleOnce
                if (want) toggleOnce = false
            }
            applyNow(ctx, want, toggle)
        }
    }

    private fun applyNow(ctx: Context, split: Boolean, toggle: Boolean) {
        if (!split) {
            if (read(ctx) != 0) write(ctx, 0)
            return
        }
        var current = read(ctx)
        if (current == 1 && toggle) {
            write(ctx, 0)
            try {
                Thread.sleep(kToggleDelayMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            synchronized(lock) {
                if (!desired) return
            }
            current = read(ctx)
        }
        if (current != 1) write(ctx, 1)
    }

    private fun read(ctx: Context): Int = runCatching {
        Settings.Global.getInt(ctx.contentResolver, kKey, 0)
    }.getOrDefault(0)

    private fun write(ctx: Context, value: Int): Boolean {
        val granted = ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") ==
            PackageManager.PERMISSION_GRANTED
        if (granted && runCatching { Settings.Global.putInt(ctx.contentResolver, kKey, value) }.isSuccess) {
            return true
        }
        val ok = LocalAdb.runShell(ctx, "settings put global $kKey $value")
        if (!ok) Log.w(TAG, "写入 $kKey=$value 失败")
        return ok
    }
}
