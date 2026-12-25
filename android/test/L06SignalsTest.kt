package dev.deepal.desktop
import dev.deepal.desktop.vehicle.L06Signals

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
    check(L06Signals.smartDrive(null, null, null) == null)
    check(L06Signals.smartDrive(33, null, null) == (1 to 1))
    check(L06Signals.smartDrive(33, 33, null) == (2 to 1))
    check(L06Signals.smartDrive(33, 33, 17) == (3 to 1))
    check(L06Signals.smartDrive(null, 49, null) == (2 to 2))
    check(L06Signals.smartDrive(17, null, null) == (0 to 0))
    check(L06Signals.smartDrive(null, null, 33) == (0 to 0))
    check(L06Signals.smartDrive(34, null, 18) == (3 to 1))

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
