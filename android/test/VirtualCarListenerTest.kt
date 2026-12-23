package dev.deepal.desktop

import android.os.Parcel
import android.os.Parcelable
import dev.deepal.desktop.vehicle.VirtualCarListener
import dev.deepal.desktop.vehicle.VirtualEvent

/** 按原厂 VirtualCarValue.writeToParcel 的字段顺序构造回调。 */
private class CallbackValue(val id: Int, val value: Any?, val area: Int = 1, val status: Int = 0) : Parcelable {
    override fun describeContents() = 0

    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeInt(id and 0xff00)
        dest.writeInt(id)
        dest.writeInt(area)
        dest.writeInt(status)
        dest.writeLong(123L)
        dest.writeString(value?.javaClass?.name ?: "null")
        dest.writeValue(value)
    }
}

/** 用本地 Binder 和 Parcel 验证原厂回调格式，无需连接车辆服务。 */
fun main() {
    val events = mutableListOf<List<VirtualEvent>>()
    val listener = VirtualCarListener({ events.add(it) }, { _, _ -> error("意外的错误回调") })
    fun send(code: Int, write: Parcel.() -> Unit) {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken("com.openos.virtualcar.IVirtualCarPropertyEventListener")
            data.write()
            check(listener.transact(code, data, reply, 0))
            reply.readException()
            check(data.dataAvail() == 0)
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    val temperature = CallbackValue(895484165, 24.5f)
    val fan = CallbackValue(893387017, 3)
    val unknown = CallbackValue(893387010, null)
    send(2) { writeTypedList(listOf(temperature, null, unknown, fan)) }
    check(events.single().map { it.id } == listOf(temperature.id, unknown.id, fan.id))
    check(events.single().map { it.value } == listOf(24.5f, null, 3))
    check(events.single().all { it.area == 1 })
    send(2) { writeTypedList<CallbackValue>(null) }
    send(2) { writeTypedList(emptyList<CallbackValue>()) }
    send(2) { writeTypedList(listOf<CallbackValue?>(null, null)) }
    send(3) { writeTypedObject<CallbackValue>(null, 0) }
    check(events.size == 1)
    send(3) { writeTypedObject(fan, 0) }
    check(events.size == 2 && events.last().single().id == fan.id)
    send(2) { writeTypedList(listOf(CallbackValue(temperature.id, 20f, 4, -203), fan)) }
    check(events.last().first().area == 4 && events.last().first().value == null)
    check(events.last().last().value == 3)
    println("VirtualCar callbacks OK")
}
