package dev.deepal.desktop
import dev.deepal.desktop.hvac.L06Climate
import dev.deepal.desktop.hvac.L06Hvac
import dev.deepal.desktop.hvac.L06Hvac.*


/** 只在 JVM 里模拟属性服务，不包含 Android 或实车调用。 */
private class FakeHvac : L06Climate.Port {
    val values = mutableMapOf<L06Hvac, Any>(
        DRIVER to 24.5f, PASSENGER to 23f, FAN to 0, FRONT to 1,
        REAR to 2, AC to 2, POWER to 1, RECIRC to 3
    )
    val writes = mutableListOf<Pair<L06Hvac, Number>>()
    var online = true
    var absent: L06Hvac? = null
    var status = 0
    var securityError = false
    var serviceError: String? = null
    var acknowledge = true
    override fun connected(now: Long) = online
    override fun config(field: L06Hvac) = L06Hvac.entries
        .filter { it.id == field.id && it != absent }
        .associate { it.area to if (it == FAN) L06Climate.Limits(0, 7) else L06Climate.Limits(null, null) }
    override fun write(field: L06Hvac, value: Number): Int {
        writes += field to value
        if (securityError) throw SecurityException()
        serviceError?.let { throw IllegalStateException(it) }
        if (status == 0 && acknowledge) values[field] = value
        return status
    }
}

fun main() {
    val port = FakeHvac()
    val controller = L06Climate(port)
    val values = IntArray(8) { -1 }
    fun sample(now: Long = 0): Int {
        for ((field, value) in port.values) controller.update(values, field.id, field.area, value)
        return controller.writable(now, values)
    }
    fun set(field: L06Hvac, target: Int, now: Long = 0) = controller.set(field, target, now)

    check(controller.writable(0, values) == 0)
    controller.update(values, DRIVER.id, DRIVER.area, 24.5f)
    check(controller.writable(0, values) == DRIVER.bit && values[PASSENGER.ordinal] == -1)
    controller.update(values, PASSENGER.id, PASSENGER.area, 22f)
    check(values[DRIVER.ordinal] == 49 && values[PASSENGER.ordinal] == 44)
    controller.update(values, DRIVER.id, null, null)
    check(values.all { it == -1 })
    check(sample() == 255)
    check(values.contentEquals(intArrayOf(49, 46, 0, 0, 1, 1, 0, 2)))
    // 目标值直接换算为原厂写入类型，不依赖读回等待。
    val targets = listOf<Int>(50, 45, 1, 1, 0, 0, 1, 1)
    val writes = listOf<Number>(25f, 22.5f, 1, 2, 1, 1, 2, 1)
    for (field in L06Hvac.entries) {
        check(set(field, targets[field.ordinal]) == null)
        check(port.writes.single() == field to writes[field.ordinal])
        port.writes.clear()
    }
    check(sample() == 255)
    check(values.contentEquals(intArrayOf(50, 45, 1, 1, 0, 0, 1, 1)))

    check(DRIVER.writeValue(49) == 24.5f && PASSENGER.writeValue(65) == 32.5f)
    check(DRIVER.writeValue(34) == null && DRIVER.writeValue(66) == null)
    check(FAN.writeValue(0) == 0 && FAN.writeValue(8) == 8 && FAN.writeValue(9) == null)
    check(RECIRC.writeValue(0) == 2 && RECIRC.writeValue(1) == 1 && RECIRC.writeValue(2) == null)
    check(FRONT.writeValue(0) == 1 && FRONT.writeValue(1) == 2 && FRONT.writeValue(2) == null)
    check(L06Hvac.entries.all { it.acceptsTarget(targets[it.ordinal]) })
    check(RECIRC.target(1, 0) == 2 && RECIRC.target(0, 0) == 1)
    check(DRIVER.target(35, -1) == null && PASSENGER.target(65, 1) == null)
    check(FAN.target(8, 1) == null && FAN.target(0, -1) == null)
    check(DRIVER.target(50, 2) == null && POWER.target(1, 1) == null)
    check(L06Hvac.entries.all { it.target(-1, 0) == null })

    port.values[FAN] = 7
    port.values[FRONT] = 0
    port.absent = PASSENGER
    check(sample(30_000) == (255 xor FRONT.bit xor PASSENGER.bit))
    check(values[PASSENGER.ordinal] == 45 && values[FRONT.ordinal] == -1)
    check(set(FAN, 8) == "已到调节范围边界")
    check(set(PASSENGER, 46) == "该区域不可调节")
    check(port.writes.isEmpty())

    port.status = -203
    check(set(FAN, 1)?.contains("拒绝") == true)
    check(sample(30_000) and FAN.bit == 0 && values[FAN.ordinal] == 7)
    check(set(FAN, 1)?.contains("拒绝") == true)
    check(port.writes.size == 1)

    port.status = 0
    port.absent = null
    port.securityError = true
    check(set(AC, 1)?.contains("拒绝") == true)
    check(sample(30_000) and AC.bit == 0)
    port.securityError = false

    port.serviceError = "-203 ACCESS_DENIED"
    check(set(POWER, 0)?.contains("拒绝") == true)
    check(sample(30_000) and POWER.bit == 0)
    port.serviceError = null

    port.status = -204
    check(set(REAR, 0) == "车机未接受调节（-204）")
    port.status = 0

    port.acknowledge = false
    check(set(RECIRC, 0) == null)
    check(port.writes.last() == (RECIRC to 2))
    check(port.values[RECIRC] == 1 && values[RECIRC.ordinal] == 1)
    port.acknowledge = true

    port.online = false
    check(set(FRONT, 1) == "车辆未连接，未发送指令")
    println("L06 climate OK")
}
