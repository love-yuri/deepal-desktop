package dev.deepal.desktop.vehicle

/** 传给驾车页的同一时刻的表显电量和每公里消耗的百分点。路线、途经点和剩余里程只在高德页使用。 */
internal data class ArrivalEnergy(val soc: Int, val percentPerKm: Double)

/**
 * 原厂 CarElectricImpl 以 BMS 剩余能量除以 BMS 电量比例得到容量，PowerUtil 用表显电量计算可用能量。
 * 托管版没有原厂的路线 energySum，按本车自充电起平均电耗估算。无有效电耗或容量时仅用纯电续航。
 */
internal fun arrivalEnergy(
    soc: Int?, rangeKm: Int?, consumption: Float?, residualDeciKwh: Int?, socPermille: Int?
): ArrivalEnergy? {
    if (soc == null || soc !in 0..100) return null
    if (residualDeciKwh != null && residualDeciKwh in 1..1022 && socPermille != null && socPermille in 1..1000 &&
        consumption != null && consumption.isFinite() && consumption > 0f) {
        val capacityKwh = residualDeciKwh * 0.1 / (socPermille * 0.001)
        return ArrivalEnergy(soc, consumption / capacityKwh)
    }
    if (soc == 0 || rangeKm == null || rangeKm !in 1..2046) return null
    return ArrivalEnergy(soc, soc.toDouble() / rangeKm)
}
