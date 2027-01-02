package dev.deepal.desktop
import dev.deepal.desktop.vehicle.L06Signals
import dev.deepal.desktop.vehicle.ClusterBelts
import dev.deepal.desktop.vehicle.ClusterSpeeds

/** 纯 JVM 解码回归。断言区域独立、未知值不当成关闭或录像中。 */
fun main() {
    val values = mutableMapOf<Pair<Int, Int>, Any>(
        (895484165 to 1) to 24.5f, (895484165 to 4) to 23f,
        (893387017 to 1) to 0, (859832579 to 1) to 1, (859832579 to 2) to 2,
        (893387010 to 1) to 2, (893387009 to 1) to 1, (893387016 to 1) to 1
    )
    fun sample() = L06Signals.climate { id, area -> values[id to area] }
    check(sample().contentEquals(intArrayOf(49, 46, 0, 0, 1, 1, 0, 1)))
    values.remove(895484165 to 4)
    values[895484165 to 1] = 24.25f
    values[893387017 to 1] = 9
    values[893387010 to 1] = 0
    values[893387016 to 1] = 3
    check(sample().contentEquals(intArrayOf(-1, -1, -1, 0, 1, -1, 0, 2)))
    values[895484165 to 1] = Float.NaN
    values[893387016 to 1] = 2
    check(sample()[0] == -1 && sample()[7] == 0)
    check(L06Signals.climate { _, _ -> null }.all { it == -1 })

    val flags = ByteArray(72)
    check(L06Signals.outside(-6f, 2, flags) == -6)
    check(L06Signals.outside(255f, 2, flags) == null)
    check(L06Signals.outside(6f, 1, flags) == null)
    check(L06Signals.outside(6f, 2, ByteArray(71)) == null)
    flags[71] = 4
    check(L06Signals.outside(6f, 2, flags) == null)
    check(L06Signals.network(4, 3) == (5 to 3))
    check(L06Signals.network(3, 0) == (4 to 0))
    check(L06Signals.network(0, 4) == null && L06Signals.network(3, 99) == null)

    check(L06Signals.turnSignal(1) == 1 && L06Signals.turnSignal(0) == 0)
    check(L06Signals.turnSignal(2) == null && L06Signals.turnSignal(null) == null)
    check(L06Signals.turnSignal(1.5f) == null)
    check(L06Signals.indicator(0) == 0)
    check(L06Signals.indicator(1) == 1 && L06Signals.indicator(2) == 1)
    check(L06Signals.indicator(null) == -1 && L06Signals.indicator(3) == -1)

    // 自动驻车的白、绿灯共用区域 20，切换时两条回调的先后顺序不固定。
    check(L06Signals.autoHold(16, -1) == -1)
    check(L06Signals.autoHold(17, -1) == 0 && L06Signals.autoHold(18, 0) == 0)
    val holding = L06Signals.autoHold(33, 0)
    check(holding == 1 && L06Signals.autoHold(34, 0) == 1)
    check(L06Signals.autoHold(16, holding) == 1)
    check(L06Signals.autoHold(32, holding) == 0 && L06Signals.autoHold(17, holding) == 0)
    check(L06Signals.autoHold(null, holding) == -1 && L06Signals.autoHold(35, holding) == -1)

    val belts = ClusterBelts()
    check(belts.warnings == -1)
    belts.driver(1)
    check(belts.warnings == -1)
    belts.driver(17)
    belts.passenger(2)
    check(belts.warnings == 3)
    belts.rear(17)
    belts.rear(34)
    belts.rear(49)
    check(belts.warnings == 31)
    belts.driver(16)
    belts.passenger(0)
    belts.rear(32)
    check(belts.warnings == 20)
    belts.rear(48)
    belts.rear(16)
    check(belts.warnings == 0)
    belts.rear(18)
    belts.rear(33)
    belts.rear(19)
    check(belts.warnings == 8)
    belts.driver(18)
    belts.rear(null)
    check(belts.warnings == 1)
    belts.driver(null)
    check(belts.warnings == -1)
    belts.passenger(1)
    belts.reset()
    check(belts.warnings == -1)
    check(L06Signals.smartDrive(null, null, null) == null)
    check(L06Signals.smartDrive(33, null, null) == (1 to 1))
    check(L06Signals.smartDrive(33, 33, null) == (2 to 1))
    check(L06Signals.smartDrive(33, 33, 17) == (3 to 1))
    check(L06Signals.smartDrive(null, 49, null) == (2 to 2))
    check(L06Signals.smartDrive(17, null, null) == (0 to 0))
    check(L06Signals.smartDrive(null, null, 33) == (0 to 0))
    check(L06Signals.smartDrive(34, null, 18) == (3 to 1))

    val ivs = ClusterSpeeds()
    check(ivs.limitKph == -1 && ivs.cruiseKph == -1)
    // C518 驻车实测报文。巡航、超速提醒、未知类型和截断的报文都不能冲掉道路限速。
    ivs.icon(48)
    ivs.update(byteArrayOf(0, 0, 0, 1, 6))
    check(ivs.limitKph == 30)
    ivs.icon(16)
    ivs.icon(48)
    check(ivs.limitKph == 30)
    ivs.update(byteArrayOf(0, 1, 0, 2, 0, 75))
    ivs.update(byteArrayOf(0, 4, 0, 1, 1))
    ivs.update(byteArrayOf(1, 0, 0, 1, 20))
    ivs.update(byteArrayOf(0, 0, 0, 1))
    ivs.update(byteArrayOf(0, 1, 0, 2, 0))
    check(ivs.limitKph == 30 && ivs.cruiseKph == 75)
    ivs.icon(1)
    ivs.icon(32)
    ivs.icon(48)
    check(ivs.limitKph == 30)
    ivs.icon(33)
    ivs.icon(0)
    check(ivs.limitKph == 30)
    ivs.icon(32)
    check(ivs.limitKph == 0)
    ivs.icon(2)
    for (icon in listOf(17, 18, 49, 50)) {
        ivs.icon(icon)
        check(ivs.limitKph == 0 && ivs.cruiseKph == 75)
    }
    ivs.icon(16)
    ivs.update(byteArrayOf(0, 0, 0, 1, 24))
    check(ivs.limitKph == 0)
    for (icon in listOf(48, 1, 2, 33, 34, -1)) {
        ivs.icon(icon)
        check(ivs.limitKph == 120)
    }
    ivs.update(byteArrayOf(0, 1, 0, 2, 0, -56))
    check(ivs.cruiseKph == 200 && ivs.limitKph == 120)
    ivs.update(byteArrayOf(0, 1, 0, 2, 1, 30))
    check(ivs.cruiseKph == -1 && ivs.limitKph == 120)
    ivs.update(byteArrayOf(0, 0, 0, 1, -1))
    check(ivs.limitKph == 0)
    ivs.update(byteArrayOf(0, 0, 0, 1, 0))
    check(ivs.limitKph == 0)
    ivs.update(null)
    ivs.icon(null)
    check(ivs.limitKph == -1 && ivs.cruiseKph == -1)
    ivs.update(byteArrayOf(0, 0, 0, 1, 8))
    ivs.icon(48)
    check(ivs.limitKph == 40)

    check(L06Signals.chargeKm(12345) == 12.3f && L06Signals.chargeKm(0) == 0f)
    check(L06Signals.chargeKm(-1) == null && L06Signals.chargeKm(null) == null)
    check(L06Signals.chargeConsumption(328) == 12.8f)
    check(L06Signals.chargeConsumption(0) == -20f && L06Signals.chargeConsumption(510) == 31f)
    check(L06Signals.chargeConsumption(511) == null && L06Signals.chargeConsumption(-1) == null)
    val tag = "  1797738994.855  3586  5486 I EVS_APP_1.0.0.499_alph: "
    val monitor = tag + "[DvrCycleRecordMonitor][76](DvrCycleRecordMonitor.java:118):userCycleRecordSwitch: true"
    val time = 1797738994855L
    check(L06Signals.recording(monitor, time) == null)
    check(L06Signals.recording("$monitor, Current State: false", time)?.second == 0)
    check(L06Signals.recording("$monitor, Current State: true", time + 11000)?.second == 1)
    check(L06Signals.recording("$monitor, Current State: true", time + 15000) == null)
    check(L06Signals.recording("$monitor, Current State: true", time - 1) == null)
    check(L06Signals.recording(tag + "[DvrManager][7](DvrManager.java:22): broadCycleRecordStatus() status:false", time)?.second == 0)
    println("L06 signals OK")
}
