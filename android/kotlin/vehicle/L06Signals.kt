package dev.deepal.desktop.vehicle

import dev.deepal.desktop.hvac.L06Hvac

/** C518 原厂信号的纯函数解码；不访问 Android 服务，可以在 JVM 里回归。 */
internal object L06Signals {
    /** 按原厂顺序读出八项空调的界面值。 */
    fun climate(read: (id: Int, area: Int) -> Any?) = IntArray(L06Hvac.entries.size) {
        val field = L06Hvac.entries[it]
        field.decode(read(field.id, field.area))
    }

    /** 车外温度：只有原厂的有效位和数据有效标志同时成立才采信。 */
    fun outside(value: Any?, valid: Any?, timeout: Any?): Int? {
        if (valid != 2 || timeout !is ByteArray || timeout.size <= 71 || timeout[71].toInt() and 12 != 0) return null
        return (value as? Float)?.takeIf { it in -40f..87f }?.toInt()
    }

    // T-Box COPS 索引对应原厂 MobileDataIcons 的 E、3G、4G、5G。
    fun network(type: Int, level: Int): Pair<Int, Int>? =
        if (type in 1..4 && level in 0..4) type + 1 to level else null

    const val DVR_VALID_MS = 15_000L
    private val recordingLine = Regex(
        """^\s*(\d+)\.(\d{3})\s+\d+\s+\d+\s+I EVS_APP_\S+: .*?""" +
            """(?:DvrCycleRecordMonitor\.java:\d+\):userCycleRecordSwitch: (?:true|false), Current State: |""" +
            """DvrManager\.java:\d+\):\s*(?:broadCycleRecordStatus\(\) status:|getRecordStatus: ))(true|false)\s*$"""
    )

    /** 只取与 EVS 1010 查询同源的 getCycleRecordState，不使用用户开关值。 */
    fun recording(line: String, now: Long): Pair<Long, Int>? {
        val match = recordingLine.matchEntire(line) ?: return null
        val timestamp = (match.groupValues[1] + match.groupValues[2]).toLongOrNull() ?: return null
        if (now - timestamp !in 0 until DVR_VALID_MS) return null
        return timestamp to if (match.groupValues[3] == "true") 1 else 0
    }
}
