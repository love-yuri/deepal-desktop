package dev.deepal.desktop.shell

import java.io.File

/** 只计当前用户、系统明确归入该包的进程。一个 PID 无法核实时整项缺省。 */
internal object CardRss {
    data class Process(val pid: Int, val uid: Int, val packages: Array<String>)

    fun sumKiB(packageName: String, user: Int, processes: List<Process>,
               read: (Int, Int) -> Long? = ::readKiB): Long {
        var total = 0L
        val seen = mutableSetOf<Int>()
        for ((pid, uid, packages) in processes) {
            if (pid <= 0 || uid / 100000 != user || packageName !in packages || !seen.add(pid)) continue
            val rss = read(pid, uid) ?: return -1L
            if (rss <= 0) return -1L
            total += rss
        }
        return if (seen.isEmpty()) -1L else total
    }

    private fun readKiB(pid: Int, uid: Int): Long? = runCatching {
        File("/proc/$pid/status").useLines { parseKiB(it, uid) }
    }.getOrNull()

    fun parseKiB(lines: Sequence<String>, uid: Int): Long? {
        var verified = false
        for (line in lines) {
            if (line.startsWith("Uid:")) {
                verified = line.substringAfter(':').trim().substringBefore('\t').substringBefore(' ').toIntOrNull() == uid
            } else if (line.startsWith("VmRSS:") && verified && line.endsWith(" kB")) {
                return line.substringAfter(':').removeSuffix(" kB").trim().toLongOrNull()?.takeIf { it > 0 }
            }
        }
        return null
    }
}
