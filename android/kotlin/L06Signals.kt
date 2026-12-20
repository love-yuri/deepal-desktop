package dev.deepal.desktop

/** C518 原厂 VirtualCarHvacManager。顺序和 ClimateData 的八项一致。 */
internal enum class L06Hvac(val key: String, val id: Int, val area: Int) {
    DRIVER("driver", 895484165, 1),
    PASSENGER("passenger", 895484165, 4),
    FAN("fan", 893387017, 1),
    FRONT("front", 859832579, 1),
    REAR("rear", 859832579, 2),
    AC("ac", 893387010, 1),
    POWER("power", 893387009, 1),
    RECIRC("recirc", 893387016, 1);

    val bit get() = 1 shl ordinal
    val temperature get() = this == DRIVER || this == PASSENGER
    fun accepts(delta: Int) = if (temperature || this == FAN) delta == -1 || delta == 1 else delta == 0
    fun acceptsTarget(target: Int) = writeValue(target) != null

    fun decode(value: Any?): Int = when (this) {
        DRIVER, PASSENGER -> {
            val half = (value as? Float)?.times(2) ?: Float.NaN
            if (half in 35f..65f && half % 1f == 0f) half.toInt() else -1
        }
        FAN -> (value as? Int)?.takeIf { it in 0..8 } ?: -1
        RECIRC -> when (value) {
            1 -> 1
            2 -> 0
            3 -> 2 // 自动模式不推测风门位置
            else -> -1
        }
        else -> when (value) {
            1 -> 0
            2 -> 1
            else -> -1
        }
    }

    /** 输入为界面单位，返回 VirtualCarValue 需要的 Float 或 Integer。 */
    fun target(old: Int, delta: Int): Number? {
        if (!accepts(delta)) return null
        return when (this) {
            DRIVER, PASSENGER -> if (old in 35..65 && old + delta in 35..65) (old + delta) / 2f else null
            FAN -> if (old in 0..8 && old + delta in 0..8) old + delta else null
            RECIRC -> when (old) {
                0, 2 -> 1 // 外循环或自动切到内循环
                1 -> 2
                else -> null
            }
            else -> if (old in 0..1) 2 - old else null
        }
    }

    /** 界面目标值换算为 VirtualCarValue 需要的 Float 或 Integer。 */
    fun writeValue(target: Int): Number? = when (this) {
        DRIVER, PASSENGER -> if (target in 35..65) target / 2f else null
        FAN -> if (target in 0..8) target else null
        RECIRC -> when (target) {
            1 -> 1 // 内循环
            0 -> 2 // 外循环
            else -> null
        }
        else -> if (target in 0..1) target + 1 else null
    }
}

internal object L06Signals {
    fun climate(read: (id: Int, area: Int) -> Any?) = IntArray(L06Hvac.entries.size) {
        val field = L06Hvac.entries[it]
        field.decode(read(field.id, field.area))
    }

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
