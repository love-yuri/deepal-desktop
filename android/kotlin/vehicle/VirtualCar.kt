package dev.deepal.desktop.vehicle

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import android.os.SystemClock
import dev.deepal.desktop.core.systemBinder
import dev.deepal.desktop.hvac.L06Climate
import dev.deepal.desktop.hvac.L06Hvac
import kotlin.math.roundToInt

// 原厂 openos 虚拟车服务。服务名、接口描述符和事务号取自桌面.apk 内 com.openos.virtualcar 的 AIDL 桩。
private const val kVcarService = "virtualcar_service"
private const val kVcarInterface = "com.openos.virtualcar.IVirtualCar"
private const val kVcarPropertyInterface = "com.openos.virtualcar.IVirturalCarProperty"
private const val kVcarListenerInterface = "com.openos.virtualcar.IVirtualCarPropertyEventListener"
private const val kVcarPropertyService = "virtualcar_property_service"
private const val kTxGetPropertyService = 2
private const val kTxSetValue = 2
private const val kTxGetValue = 3
private const val kTxRegister = 5
private const val kTxUnregister = 6
private const val kTxIsConnected = 7
private const val kTxGetPropertyConfig = 9
private const val kListenerChanged = 2
private const val kListenerSingle = 3
private const val kListenerError = 4
private const val kCallbackLimit = 256 // 一次回调里允许的最多属性数

// 虚拟车服务的状态码，取自 com.openos.virtualcar.StatusCode。
private const val kStatusOk = 0
private const val kStatusNoExist = -202
private const val kStatusAccessDenied = -203

// 虚拟车属性编号，取自桌面.apk 内 VirtualCarSensorManager、VirtualCarCabinManager 等的具名常量。
private const val kSocDisplay = 826279295 // ID_PCU_SOC_DSP：仪表显示的电量，%
private const val kRangeDisplay = 826279620 // ID_PCU_EDTE_DISP：仪表显示的纯电续航，km
private const val kTripMetres = 826279312 // ID_REEV_THIS_TRIP_ELEC_DRIVING_DISTANCE：本次行程纯电里程，m
private const val kTripMinutes = 826279313 // ID_REEV_THIS_TRIP_ELEC_DRIVING_TIME：本次行程纯电行驶时间，min
private const val kTripConsumption = 826279375 // ID_REEV_THIS_TRIP_ELEC_AVERAGE_POWER：本次行程平均电耗，(原值-200)/10
private const val kGear = 826278449 // SENSOR_TYPE_CURRENT_GEAR：位值与 VehicleGear 相同
private const val kLowBeam = 826278785 // ID_HEADLIGHTS_ON：近光灯，2 开启、1 关闭
private const val kAirTemperature = 945815826 // ID_INOUT_AIR_TEMP：区域 2 为车外温度，°C
private const val kOutsideArea = 2
private const val kVendorValid = 960498194 // ID_VENDOR_DATA_VALID，区域 4
private const val kTimeout = 829437214 // ID_IP_TIME_OUT_SIGNAL

private const val kFastRetryMs = 5_000L
private const val kDenyRetryMs = 60_000L

// 原厂左侧卡片的解码规则，见 com.adayo.apacard.utils.DataFormatUtil。
private const val kRangeLimit = 2047 // 只把 0–2046 km 当作有效续航
private const val kConsumptionLimit = 510 // 电耗原值的上限
private const val kConsumptionOffset = 200 // 电耗原值的偏移
private const val kTripLimitMetres = 9_999_999
private const val kTripLimitMinutes = 65_534
private const val kTripSlackMetres = 2_000f // 行驶时间按分钟取整，起步的最后一分钟留出余量
private const val kMetresPerMinute = 200_000f / 60f // 200 km/h，用来排除被误读的其他信号
private val kKnownGears = setOf(4, 2, 1, 8) // VehicleGear 的 P、R、N、D

private class VcarUnavailable : Exception()

/** 一轮行程读数；时间或电耗为 null 表示该分项未知。 */
private class Trip(val metres: Int, val minutes: Int?, val consumption: Float?)

/** 周期采样和事件更新各自只修改自己的字段。 */
internal class Reading {
    var soc: Int? = null
    var range: Int? = null
    var gear: Int? = null
    var lamps: Int? = null
    var minutes: Int? = null
    var tripKm: Float? = null
    var consumption: Float? = null
    var outside: Int? = null

    fun apply(event: VirtualEvent) {
        if (event.area != 0) return
        when (event.id) {
            kSocDisplay -> soc = decodeSoc(event.value)
            kRangeDisplay -> range = decodeRange(event.value)
            kGear -> gear = decodeGear(event.value)
            kLowBeam -> lamps = decodeLamps(event.value)
        }
    }

    fun clearPeriodic() {
        minutes = null
        tripKm = null
        consumption = null
        outside = null
    }

    /** C518 每秒只读行程三项、车外温度及其两个有效性标记。 */
    fun sample(read: (Int, Int) -> Any?) {
        val trip = decodeTrip(read(kTripMetres, 0), read(kTripMinutes, 0), read(kTripConsumption, 0))
        minutes = trip?.minutes
        tripKm = trip?.let { it.metres / 1000f }
        consumption = trip?.consumption
        outside = L06Signals.outside(read(kAirTemperature, kOutsideArea), read(kVendorValid, 4), read(kTimeout, 0))
    }
}

internal class VirtualEvent(val id: Int, val area: Int, val value: Any?)

private fun decodeSoc(value: Any?): Int? {
    val percent = (value as? Number)?.toFloat() ?: return null
    if (!percent.isFinite() || percent < 0f || percent > 100f) return null
    return percent.roundToInt()
}

private fun decodeRange(value: Any?): Int? {
    val kilometres = (value as? Number)?.toFloat() ?: return null
    if (!kilometres.isFinite() || kilometres < 0f || kilometres >= kRangeLimit) return null
    return kilometres.toInt()
}

/** 位值与 VehicleGear 相同：4 为 P、2 为 R、1 为 N、8 为 D；其他位值按未知处理。 */
private fun decodeGear(value: Any?): Int? {
    val gear = (value as? Number)?.toInt() ?: return null
    return if (gear in kKnownGears) gear else null
}

/** 虚拟车服务用 2 表示开、1 表示关，布尔值也按此换算。 */
private fun decodeLamps(value: Any?): Int? {
    val state = when (value) {
        is Boolean -> if (value) 2 else 1
        is Number -> value.toInt()
        else -> 0
    }
    return when (state) {
        2 -> 1
        1 -> 0
        else -> null
    }
}

private fun decodeTrip(metresValue: Any?, minutesValue: Any?, consumptionValue: Any?): Trip? {
    val distance = (metresValue as? Number)?.toFloat() ?: return null
    if (!distance.isFinite() || distance < 0f || distance > kTripLimitMetres) return null
    val rawMinutes = (minutesValue as? Number)?.toFloat()
    val minutes = rawMinutes?.takeIf { it.isFinite() && it >= 0f && it <= kTripLimitMinutes }?.toInt()
    // 里程除以行驶时间不可能超过车速上限，用来排除被误读的其他信号。
    if (minutes != null && distance > minutes * kMetresPerMinute + kTripSlackMetres) return null
    val rawConsumption = (consumptionValue as? Number)?.toInt()
    val consumption = if (distance > 0f && rawConsumption != null && rawConsumption in 0..kConsumptionLimit) (rawConsumption - kConsumptionOffset) / 10f else null
    return Trip(distance.toInt(), minutes, consumption)
}

/**
 * 原厂属性变化的回调入口。接口描述符与事务号取自原厂 IVirtualCarPropertyEventListener 的 AIDL 桩：
 * [kListenerChanged] onChangeEvent(List&lt;VirtualCarValue&gt;)、[kListenerSingle] onChangeSignleEvent(VirtualCarValue)、
 * [kListenerError] onErrorEvent(int, int)。
 * 回调是同步双向调用，在 Binder 线程执行；只解码事件并转交工作线程，不在回调里做 Binder 访问。
 */
internal class VirtualCarListener(
    private val changed: (List<VirtualEvent>) -> Unit,
    private val failed: (Int, Int) -> Unit
) : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code !in kListenerChanged..kListenerError || reply == null) return super.onTransact(code, data, reply, flags)
        data.enforceInterface(kVcarListenerInterface)
        return try {
            when (code) {
                kListenerChanged -> readChanges(data, data.readInt())
                kListenerSingle -> readChanges(data, 1)
                else -> failed(data.readInt(), data.readInt())
            }
            reply.writeNoException()
            true
        } catch (error: Exception) {
            // 原厂调用方在等回复；解析失败也要回复，否则对方一直阻塞。
            reply.writeException(error)
            true
        }
    }

    /** writeTypedList 的每一项与单项回调一样，都先写对象存在标记。 */
    private fun readChanges(data: Parcel, count: Int) {
        if (count == -1) return // null 列表
        check(count in 0..kCallbackLimit) { "回调属性数量异常: $count" }
        val events = ArrayList<VirtualEvent>(count)
        repeat(count) {
            if (data.readInt() != 0) events.add(readEvent(data))
        }
        if (events.isNotEmpty()) changed(events)
    }

    private fun readEvent(data: Parcel): VirtualEvent {
        data.readInt() // id & 0xff00
        val id = data.readInt()
        val area = data.readInt()
        val status = data.readInt()
        data.readLong() // timestamp
        data.readString() // 类型名
        val value = data.readValue(ClassLoader.getSystemClassLoader()) // 空值也有 writeValue
        return VirtualEvent(id, area, if (status == kStatusOk) value else null)
    }
}

/** 原厂虚拟车服务的客户端。车况采样和 C518 空调各持有独立实例，写接口仅接受八个空调分区。 */
internal class VirtualCarClient : L06Climate.Port {
    private var properties: IBinder? = null // virtualcar_property_service
    private var retryAt = 0L // 下一次允许重新取服务的时间
    private val backoff = HashMap<Long, Long>() // 各属性的退避到期时间

    private var subscription: IBinder? = null
    private var death: IBinder.DeathRecipient? = null

    fun sample(now: Long, reading: Reading) {
        try {
            if (!connected(now)) return reading.clearPeriodic()
            reading.sample { id, area -> value(now, id, area) }
        } catch (_: VcarUnavailable) {
            reading.clearPeriodic()
        } catch (_: Exception) {
            drop()
            reading.clearPeriodic()
        }
    }

    /**
     * 注册属性变化回调。服务端只按属性编号分发，回调里带区域，调用方需要自行过滤。
     * @param ids 关心的属性编号
     * @param listener 回调入口，由调用方持有并在停止时注销
     */
    fun register(ids: IntArray, listener: Binder, disconnected: () -> Unit) {
        val binder = service(SystemClock.elapsedRealtime())
        val recipient = IBinder.DeathRecipient { disconnected() }
        binder.linkToDeath(recipient, 0)
        try {
            transact(kTxRegister, { it.writeIntArray(ids); it.writeStrongBinder(listener) }) {}
            subscription = binder
            death = recipient
        } catch (error: Exception) {
            runCatching { binder.unlinkToDeath(recipient, 0) }
            throw error
        }
    }

    fun unregister(ids: IntArray, listener: Binder) {
        val binder = subscription ?: return
        subscription = null
        death?.let { runCatching { binder.unlinkToDeath(it, 0) } }
        death = null
        runCatching {
            transact<Unit>(kTxUnregister, { it.writeIntArray(ids); it.writeStrongBinder(listener) }, binder) {}
        }
    }

    private inline fun <T> transact(
        code: Int, encode: (Parcel) -> Unit, source: IBinder? = properties, decode: (Parcel) -> T
    ): T {
        val binder = source ?: throw VcarUnavailable()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(kVcarPropertyInterface)
            encode(data)
            if (!binder.transact(code, data, reply, 0)) throw RemoteException("virtualcar refused $code")
            reply.readException()
            return decode(reply)
        } catch (e: RemoteException) {
            drop()
            throw e
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** VirtualPropertyConfig 的区域为 SparseArray，空 AreaConfig 表示没有额外的上下限。 */
    override fun config(field: L06Hvac): Map<Int, L06Climate.Limits> =
        transact(kTxGetPropertyConfig, { it.writeInt(field.id) }) { reply ->
            if (reply.readInt() != 1 || reply.readInt() != 3) return@transact emptyMap() // READ_WRITE
            reply.readInt() // areaType
            val count = reply.readInt()
            check(count in 0..(reply.dataAvail() / 4))
            repeat(count) { reply.readInt() }
            reply.readString() // configString
            check(reply.readInt() == field.id)
            val areas = mutableMapOf<Int, L06Climate.Limits>()
            val size = reply.readInt()
            check(size in 1..32)
            repeat(size) {
                val area = reply.readInt()
                val type = reply.readString()
                if (type == null) {
                    areas[area] = L06Climate.Limits(null, null)
                } else {
                    check(type == "com.openos.virtualcar.entity.VirtualPropertyConfig\$AreaConfig")
                    areas[area] = L06Climate.Limits(reply.readValue(null) as Number?, reply.readValue(null) as Number?)
                }
            }
            val expected = if (field.temperature) "java.lang.Float" else "java.lang.Integer"
            check(reply.readString() == expected)
            areas
        }

    /** IVirturalCarProperty.setValue(new VirtualCarValue(id, area, value))，只发送一次。 */
    override fun write(field: L06Hvac, value: Number): Int = transact(kTxSetValue, { data ->
        data.writeInt(1) // 非空 Parcelable
        data.writeInt(field.id and 0xff00)
        data.writeInt(field.id)
        data.writeInt(field.area)
        data.writeInt(kStatusOk)
        data.writeLong(0L)
        data.writeString(value.javaClass.name)
        data.writeValue(value)
    }) { it.readInt() }

    /** 属性服务是否已经连到车辆。 */
    override fun connected(now: Long): Boolean {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(kVcarPropertyInterface)
            if (!service(now).transact(kTxIsConnected, data, reply, 0)) return false
            reply.readException()
            return reply.readInt() != 0
        } catch (e: RemoteException) {
            drop()
        } finally {
            reply.recycle()
            data.recycle()
        }
        return false
    }

    /**
     * 读取一个属性。
     * @param now 当前时刻，用来判断退避
     * @param id 属性编号
     * @param area 区域编号
     */
    private fun value(now: Long, id: Int, area: Int = 0): Any? {
        val service = service(now)
        val key = (id.toLong() shl 32) or (area.toLong() and 0xffff_ffffL)
        if (now < backoff[key] ?: 0L) return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(kVcarPropertyInterface)
            data.writeInt(id)
            data.writeInt(area)
            if (!service.transact(kTxGetValue, data, reply, 0)) throw RemoteException("virtualcar refused getValue")
            reply.readException()
            if (reply.readInt() == 0) return null // 服务没有这个属性的值
            reply.readInt() // 分类
            if (reply.readInt() != id || reply.readInt() != area) return null
            val status = reply.readInt()
            reply.readLong() // 时间戳
            val type = reply.readString()
            if (status != kStatusOk) {
                // 不存在的属性和被拒绝访问的属性不会马上变化，过一段时间再试。
                if (status == kStatusNoExist || status == kStatusAccessDenied) backoff[key] = now + kDenyRetryMs
                return null
            }
            if (type == null || type == "null") return null
            return reply.readValue(ClassLoader.getSystemClassLoader())
        } catch (e: RemoteException) {
            drop()
        } catch (e: Exception) {
            backoff[key] = now + kFastRetryMs
        } finally {
            reply.recycle()
            data.recycle()
        }
        return null
    }

    /** 返回属性服务的 Binder；没有缓存或服务进程已变化时经 virtualcar_service 重新取得。 */
    private fun service(now: Long): IBinder {
        properties?.let { cached ->
            if (cached.isBinderAlive) return cached
            properties = null
        }
        if (now < retryAt) throw VcarUnavailable()
        val remote = systemBinder(kVcarService) ?: fail()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(kVcarInterface)
            data.writeString(kVcarPropertyService)
            if (!remote.transact(kTxGetPropertyService, data, reply, 0)) fail()
            reply.readException()
            val found = reply.readStrongBinder() ?: fail()
            properties = found
            return found
        } catch (e: RemoteException) {
            fail()
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun fail(): Nothing {
        drop()
        throw VcarUnavailable()
    }

    /** 服务进程已经变化，丢弃缓存的 Binder，稍后重新取服务。 */
    private fun drop() {
        properties = null
        retryAt = SystemClock.elapsedRealtime() + kFastRetryMs
    }

    companion object {
        val vehicleIds = intArrayOf(kSocDisplay, kRangeDisplay, kGear, kLowBeam)
    }
}
