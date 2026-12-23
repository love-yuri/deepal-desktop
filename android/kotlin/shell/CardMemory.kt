package dev.deepal.desktop.shell

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import dev.deepal.desktop.CardDisplayProvider
import android.os.SystemClock
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** 直接宿主和已获授权的卡片助手均按系统的包归属统计，不按进程名猜测。 */
internal fun cardProcesses(entries: List<*>?): List<CardRss.Process> = entries.orEmpty().mapNotNull {
    val info = it as? ActivityManager.RunningAppProcessInfo ?: return@mapNotNull null
    CardRss.Process(info.pid, info.uid, info.pkgList ?: return@mapNotNull null)
}

/** 只在浮窗主动读取时刷新。一次任务处理两个卡片，过期会话无法写回新卡片。 */
internal class CardMemory(private val context: Context, private val submit: (() -> Unit) -> Unit) {
    data class Target(val packageName: String, val remoteId: Int)

    private inner class Session(val targets: List<Target?>) {
        // 只在后台首次采样时查一次应用名，切换卡片时随会话一起失效。
        val names by lazy { targets.map { it?.let { target -> appName(target.packageName) } } }
        val pending = rows(targets) { _, _ -> "采样中" }
        @Volatile var result: Array<ByteArray> = pending
        @Volatile var sampledAt = -1L
    }

    @Volatile private var session = Session(listOf(null, null))
    private val busy = AtomicBoolean()

    fun update(navigation: Target?, app: Target?) {
        val next = listOf(navigation, app)
        if (next != session.targets) session = Session(next)
    }

    /** 由原生线程每秒调用，只交付缓存，不等待包管理器、Binder 或文件读取。 */
    fun snapshot(): Array<ByteArray> {
        val current = session
        if (current.targets.all { it == null }) return current.pending
        val previous = current.sampledAt
        val age = SystemClock.elapsedRealtime() - previous
        if ((previous < 0 || age >= 5000) && busy.compareAndSet(false, true)) {
            submit {
                try {
                    if (current !== session) return@submit
                    val start = SystemClock.elapsedRealtime()
                    current.result = runCatching { sample(current) }.getOrElse {
                        rows(current.targets) { _, _ -> "不可用" }
                    }
                    current.sampledAt = start
                } finally {
                    busy.set(false)
                }
            }
        }
        return if (age > 10000) current.pending else current.result
    }

    private fun appName(packageName: String): String? = runCatching {
        val pm = context.packageManager
        val info = pm.getApplicationInfo(packageName, 0)
        val label = pm.getApplicationLabel(info).toString().trim().lineSequence().first()
        if (label.codePointCount(0, label.length) <= 5) label
        else label.substring(0, label.offsetByCodePoints(0, 4)) + "…"
    }.getOrNull()

    private fun sample(current: Session): Array<ByteArray> {
        val targets = current.targets
        val direct by lazy {
            cardProcesses(context.getSystemService(ActivityManager::class.java)?.runningAppProcesses)
        }
        val remote by lazy {
            CardDisplayProvider.memoryKiB(targets[0]?.remoteId ?: 0, targets[1]?.remoteId ?: 0)
        }
        return rows(targets, current.names) { index, target ->
            val kib = runCatching {
                if (target.remoteId > 0) remote[index]
                else CardRss.sumKiB(target.packageName, Process.myUid() / 100000, direct)
            }.getOrDefault(-1L)
            if (kib > 0) String.format(Locale.ROOT, "%.1f MiB", kib / 1024.0) else "不可用"
        }
    }

    companion object {
        private fun rows(targets: List<Target?>, names: List<String?> = emptyList(),
                         value: (Int, Target) -> String): Array<ByteArray> {
            val result = mutableListOf<ByteArray>()
            targets.forEachIndexed { index, target ->
                val slot = if (index == 0) "导航" else "应用"
                val name = names.getOrNull(index)
                result += (if (name.isNullOrBlank()) slot + "卡片" else "$slot · $name").toByteArray()
                result += when {
                    target == null -> "未嵌入"
                    index == 1 && target.packageName == targets[0]?.packageName -> "同导航"
                    else -> value(index, target)
                }.toByteArray()
            }
            return result.toTypedArray()
        }
    }
}
