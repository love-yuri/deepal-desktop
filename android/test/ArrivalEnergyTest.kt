package dev.deepal.desktop

import dev.deepal.desktop.vehicle.ArrivalEnergy
import dev.deepal.desktop.vehicle.arrivalEnergy
import kotlin.math.abs

/** 原厂容量换算、表显与 BMS 的区分、断开与无效值回归。 */
fun main() {
    // 剩余 45 kWh、BMS 75%，对应容量 60 kWh。预测从仪表 72% 开始扣减。
    val measured = checkNotNull(arrivalEnergy(72, 360, 15f, 450, 750))
    check(measured.soc == 72 && abs(measured.percentPerKm - 0.25) < 1e-9)
    check(arrivalEnergy(72, null, 15f, 450, 750) == measured)
    val range = ArrivalEnergy(72, 0.2)
    for (bad in listOf(null, -1, 0, 1023, 65535)) {
        check(arrivalEnergy(72, 360, 15f, bad, 750) == range)
        check(arrivalEnergy(72, 360, 15f, 450, bad) == range)
    }
    for (bad in listOf(null, -1f, 0f, Float.NaN, Float.POSITIVE_INFINITY)) {
        check(arrivalEnergy(72, 360, bad, 450, 750) == range)
        check(arrivalEnergy(72, null, bad, 450, 750) == null)
    }
    for (bad in listOf(null, -1, 101)) check(arrivalEnergy(bad, 360, 15f, 450, 750) == null)
    for (bad in listOf(null, -1, 0, 2047)) check(arrivalEnergy(72, bad, null, null, null) == null)
    check(arrivalEnergy(0, 0, null, null, null) == null)
    check(arrivalEnergy(100, 500, null, null, null) == ArrivalEnergy(100, 0.2))
}
