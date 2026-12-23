package dev.deepal.desktop

import dev.deepal.desktop.vehicle.Reading
import dev.deepal.desktop.vehicle.VirtualCarClient
import dev.deepal.desktop.vehicle.VirtualEvent

/** 轮询与回调使用互不重叠的属性，互相不清空读数。 */
fun main() {
    val events = listOf(
        VirtualEvent(826279295, 0, 77f), VirtualEvent(826279620, 0, 429),
        VirtualEvent(826278449, 0, 4), VirtualEvent(826278785, 0, 2)
    )
    check(VirtualCarClient.vehicleIds.toList() == events.map { it.id })
    val state = Reading()
    val periodic = mapOf(
        (826279312 to 0) to 2400, (826279313 to 0) to 8, (826279375 to 0) to 312,
        (945815826 to 2) to -6.5f, (960498194 to 4) to 2, (829437214 to 0) to ByteArray(72)
    )
    val reads = mutableListOf<Pair<Int, Int>>()
    fun tick() {
        reads.clear()
        state.sample { id, area ->
            reads.add(id to area)
            periodic.getValue(id to area)
        }
        check(reads.size == periodic.size && reads.toSet() == periodic.keys)
    }
    tick()
    check(state.soc == null && state.range == null && state.gear == null && state.lamps == null)
    for (event in events) state.apply(event)
    repeat(20) { tick() }
    check(state.tripKm == 2.4f && state.minutes == 8 && state.consumption == 11.2f && state.outside == -6)
    state.clearPeriodic()
    check(state.tripKm == null && state.minutes == null && state.consumption == null && state.outside == null)
    check(state.soc == 77 && state.range == 429 && state.gear == 4 && state.lamps == 1)
    state.apply(VirtualEvent(826279295, 1, 88))
    check(state.soc == 77)
    state.apply(VirtualEvent(826279620, 0, 2047))
    check(state.range == null && state.gear == 4)
    println("Vehicle sampling OK")
}
