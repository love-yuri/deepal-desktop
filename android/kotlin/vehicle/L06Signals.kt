package dev.deepal.desktop.vehicle

import dev.deepal.desktop.hvac.L06Hvac

/** 仪表安全带告警，按主驾、副驾、左后、中后、右后分别保存，不从座位占用推测。 */
internal class ClusterBelts {
    private val seats = IntArray(5) { -1 }

    /** 有告警时返回座位掩码。只有五个座位均明确关闭才能报无告警。 */
    val warnings: Int get() {
        var mask = 0
        for (index in seats.indices) {
            if (seats[index] == 1) mask = mask or (1 shl index)
        }
        return if (mask == 0 && -1 in seats) -1 else mask
    }

    fun reset() = seats.fill(-1)

    fun driver(value: Int?) {
        seats[0] = L06Signals.indicator(value?.minus(16))
    }

    fun passenger(value: Int?) {
        seats[1] = L06Signals.indicator(value)
    }

    /** 高四位 1、2、3 依次对应左、中、右。单座熄灭不影响其它座位。 */
    fun rear(value: Int?) {
        if (value == null || value == -1) {
            seats.fill(-1, 2)
            return
        }
        val position = value shr 4
        if (position in 1..3) seats[position + 1] = L06Signals.indicator(value and 15)
    }
}

/**
 * SystemUI 的 CarClusterManagerImpl.getLimitValue 按大端子类型分发。
 * 车机只在变化时推送，类型 4 的超速提醒与其它子类型不能覆盖已经收到的两项速度。
 */
internal class ClusterSpeeds {
    private var limit = -1
    private var normal: Boolean? = null
    private var camera: Boolean? = null
    private var cancelled = false
    private var uncertain = false
    var cruiseKph = -1
        private set

    /** -1 未收到仪表数据，0 明确不显示，正数为道路限速。 */
    val limitKph: Int get() = when {
        cancelled || uncertain -> 0
        normal == true || camera == true -> limit
        normal == false || camera == false -> 0
        else -> limit
    }

    /**
     * 区域 60 的每个事件只改变一个图标，与 SystemUI WarnLightUtils 按索引更新一致。
     * 例如冷启动读到 48 只代表“不确定”图标熄灭，此时仍应显示 IVS 回报的限速。
     */
    fun icon(value: Int?) {
        if (value == null) {
            normal = null
            camera = null
            cancelled = false
            uncertain = false
            return
        }
        when (value) {
            0, 1, 2 -> normal = value != 0
            16, 17, 18 -> cancelled = value != 16
            32, 33, 34 -> camera = value != 32
            48, 49, 50 -> uncertain = value != 48
        }
    }

    /** 通道断开时清空读数。短包和其它类型不改变已有值。 */
    fun update(data: ByteArray?) {
        if (data == null) {
            limit = -1
            cruiseKph = -1
            return
        }
        if (data.size < 5) return
        fun byte(i: Int) = data[i].toInt() and 0xff
        fun word(i: Int) = (byte(i) shl 8) or byte(i + 1)
        when (word(0)) {
            0 -> limit = (byte(4) * 5).takeIf { it in 1..400 } ?: 0
            1 -> if (data.size >= 6) cruiseKph = word(4).takeIf { it in 1..254 } ?: -1
        }
    }
}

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

    /** 远光、安全带、充放电状态灯：常亮和闪烁均表示指示有效。 */
    fun indicator(value: Int?): Int = when (value) {
        0 -> 0
        1, 2 -> 1
        else -> -1
    }

    /** 区域 20 分别上报白灯和绿灯。白灯熄灭可能晚于绿灯点亮，不能据此解除驻车。 */
    fun autoHold(value: Int?, previous: Int): Int = when (value) {
        16 -> previous
        17, 18, 32 -> 0
        33, 34 -> 1
        else -> -1
    }

    /** 转向灯由车端直接上报亮灭相位，只接受整数 0、1。 */
    fun turnSignal(value: Any?): Int? = when (value) {
        0 -> 0
        1 -> 1
        else -> null
    }

    private data class AssistLight(val visible: Boolean, val green: Boolean, val caution: Boolean)

    // ACC/IACC 状态码位：低 4 位 0 隐藏、1 显示、2 闪烁；0x70 为颜色段（white/grey/green/orange/silence）。
    private fun accLight(value: Int?): AssistLight? {
        if (value == null) return null
        val group = value and 0x70
        return AssistLight((value and 0x0F) in 1..2, group == 0x20, group == 0x30)
    }

    // NCA 状态码位：0x30 为颜色段（green/white/grey）。
    private fun ncaLight(value: Int?): AssistLight? {
        if (value == null) return null
        val group = value and 0x30
        return AssistLight((value and 0x0F) in 1..2, group == 0x10, false)
    }

    /**
     * 解码仪表 ACC/IACC/NCA 指示灯为顶栏智驾状态；三项都未知时返回 null。
     * @return (mode, tone)：mode 0 未激活、1 ACC、2 IACC、3 NCA；tone 0 中性、1 激活、2 提醒
     */
    fun smartDrive(acc: Int?, iacc: Int?, nca: Int?): Pair<Int, Int>? {
        if (acc == null && iacc == null && nca == null) return null
        val ncaState = ncaLight(nca)
        if (ncaState?.visible == true && ncaState.green) return 3 to 1
        val iaccState = accLight(iacc)
        if (iaccState?.visible == true && (iaccState.green || iaccState.caution)) {
            return 2 to if (iaccState.caution) 2 else 1
        }
        val accState = accLight(acc)
        if (accState?.visible == true && (accState.green || accState.caution)) {
            return 1 to if (accState.caution) 2 else 1
        }
        return 0 to 0
    }

    /** 自充电起里程：原值单位米，按原厂卡片截断到 0.1 km；负数或空值无效。 */
    fun chargeKm(value: Any?): Float? {
        val metres = (value as? Number)?.toInt() ?: return null
        if (metres < 0) return null
        return (metres / 100) / 10f
    }

    /** 自充电起平均电耗：原值偏移 200 后除 10，0..510 有效。 */
    fun chargeConsumption(value: Any?): Float? {
        val raw = (value as? Number)?.toInt() ?: return null
        if (raw !in 0..510) return null
        return (raw - 200) / 10f
    }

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
