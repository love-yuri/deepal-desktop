package dev.deepal.desktop

import android.app.Activity
import android.car.Car
import android.car.VehicleGear
import android.car.VehiclePropertyIds
import android.car.hardware.CarPropertyValue
import android.car.hardware.property.CarPropertyManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import android.os.SystemClock
import android.util.ArraySet
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

private const val kEnergy = "android.car.permission.CAR_ENERGY"
private const val kCarSpeedPermission = "android.car.permission.CAR_SPEED"
private const val kPermissionRequest = 101
private const val kPeriodMs = 1_000L
private const val kStaleMs = 15_000L
private const val kRetryMs = 30_000L
private const val kFastRetryMs = 5_000L
private const val kDenyRetryMs = 60_000L

// 原厂 openos 虚拟车服务。服务名、接口描述符和事务号取自桌面.apk 内 com.openos.virtualcar 的 AIDL 桩。
private const val kVcarService = "virtualcar_service"
private const val kVcarInterface = "com.openos.virtualcar.IVirtualCar"
private const val kVcarPropertyInterface = "com.openos.virtualcar.IVirturalCarProperty"
private const val kVcarPropertyService = "virtualcar_property_service"
private const val kTxGetPropertyService = 2
private const val kTxSetValue = 2
private const val kTxGetValue = 3
private const val kTxIsConnected = 7
private const val kTxGetPropertyConfig = 9

// 虚拟车服务的状态码，取自 com.openos.virtualcar.StatusCode。
private const val kStatusOk = 0
private const val kStatusNoExist = -202
private const val kStatusAccessDenied = -203

// 虚拟车属性编号，取自桌面.apk 内 VirtualCarSensorManager、VirtualCarCabinManager 等的具名常量。
private const val kSocDisplay = 826279295 // ID_PCU_SOC_DSP：仪表显示的电量，%
private const val kSocBattery = 826278488 // SENSOR_TYPE_POWER_BATTERY_REMAIN_SOC：动力电池剩余电量
private const val kRangeDisplay = 826279620 // ID_PCU_EDTE_DISP：仪表显示的纯电续航，km
private const val kRangeRemaining = 826278541 // SENSOR_TYPE_EV_REMAINING：纯电续航，km
private const val kTripMetres = 826279312 // ID_REEV_THIS_TRIP_ELEC_DRIVING_DISTANCE：本次行程纯电里程，m
private const val kTripMinutes = 826279313 // ID_REEV_THIS_TRIP_ELEC_DRIVING_TIME：本次行程纯电行驶时间，min
private const val kTripConsumption = 826279375 // ID_REEV_THIS_TRIP_ELEC_AVERAGE_POWER：本次行程平均电耗，(原值-200)/10
private const val kGear = 826278449 // SENSOR_TYPE_CURRENT_GEAR：位值与 VehicleGear 相同
private const val kCarSpeed = 828375554 // SENSOR_TYPE_CAR_SPEED：车速，km/h
private const val kLowBeam = 826278785 // ID_HEADLIGHTS_ON：近光灯，2 开启、1 关闭
private const val kAirTemperature = 945815826 // ID_INOUT_AIR_TEMP：区域 2 为车外温度，°C
private const val kOutsideArea = 2
private const val kVendorValid = 960498194 // ID_VENDOR_DATA_VALID，区域 4
private const val kTimeout = 829437214 // ID_IP_TIME_OUT_SIGNAL
private const val kEnvironmentTemperature = 828375582 // ID_ENVIRONMENTAL_TEMP：环境温度，°C

// 原厂左侧卡片的解码规则，见 com.adayo.apacard.utils.DataFormatUtil。
private const val kRangeLimit = 2047 // 只把 0–2046 km 当作有效续航
private const val kConsumptionLimit = 510 // 电耗原值的上限
private const val kConsumptionOffset = 200 // 电耗原值的偏移
private const val kTripLimitMetres = 9_999_999
private const val kTripLimitMinutes = 65_534
private const val kTripSlackMetres = 2_000f // 行驶时间按分钟取整，起步的最后一分钟留出余量
private const val kMetresPerMinute = 200_000f / 60f // 200 km/h，用来排除被误读的其他信号
private const val kCarSpeedLimit = 400f // km/h，超出视为误读

private class VcarUnavailable : Exception()

/** 一轮行程读数；时间或电耗为 null 表示该分项未知。 */
private class Trip(val metres: Int, val minutes: Int?, val consumption: Float?)

/** 某个数据源一轮读取的结果，null 一律表示未知。 */
internal class Reading {
    var soc: Int? = null // 动力电池电量，%
    var range: Int? = null // 剩余续航，km
    var minutes: Int? = null // 本次行驶时间，min
    var tripKm: Float? = null // 本次行驶里程，km
    var consumption: Float? = null // 平均电耗，kWh/100km，回馈多于耗电的行程可以为负
    var gear: Int? = null // 挡位字符编码
    var lamps: Int? = null // 近光灯：1 开启，0 关闭
    var speed: Int? = null // 当前车速，km/h
    var outside: Int? = null // 车外温度，°C
}

/** 一轮读取及其完成时刻，合并线程据此判断读数是否过期。 */
private class Timed(val at: Long, val reading: Reading)

/** 交给原生缓存的快照，未知值已换成约定的缺省值。 */
private data class Snapshot(val range: Int, val battery: Int, val minutes: Int, val tripKm: Float, val consumption: Float, val gear: Int, val lamps: Int, val outside: Int, val speed: Int)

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

private fun decodeTemperature(value: Any?): Int? {
    val celsius = (value as? Number)?.toFloat() ?: return null
    if (!celsius.isFinite() || celsius < -80f || celsius > 90f) return null
    return celsius.roundToInt()
}

private fun decodeSpeed(kph: Float): Int? =
    if (kph.isFinite() && kph >= 0f && kph <= kCarSpeedLimit) kph.roundToInt() else null

/** 位值与 VehicleGear 相同：4 为 P、2 为 R、1 为 N、8 为 D。 */
private fun decodeGear(value: Any?): Int? {
    val gear = (value as? Number)?.toInt() ?: return null
    return when (gear) {
        4 -> 'P'.code
        2 -> 'R'.code
        1 -> 'N'.code
        8 -> 'D'.code
        else -> null
    }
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

/** 车况采样和 C518 空调各持有独立实例。写接口仅接受八个空调分区。 */
internal class VirtualCarClient : L06Climate.Port {
    private var properties: IBinder? = null // virtualcar_property_service
    private var retryAt = 0L // 下一次允许重新取服务的时间
    private val backoff = HashMap<Long, Long>() // 各属性的退避到期时间

    /** 读一轮属性；服务不可用时数值保持未知。 */
    fun read(now: Long): Reading {
        val reading = Reading()
        try {
            if (!connected(now)) return reading
            reading.soc = decodeSoc(value(now, kSocDisplay)) ?: decodeSoc(value(now, kSocBattery))
            reading.range = decodeRange(value(now, kRangeDisplay)) ?: decodeRange(value(now, kRangeRemaining))
            val trip = decodeTrip(value(now, kTripMetres, 0), value(now, kTripMinutes, 0), value(now, kTripConsumption, 0))
            if (trip != null) {
                reading.minutes = trip.minutes
                reading.tripKm = trip.metres / 1000f
                reading.consumption = trip.consumption
            }
            reading.gear = decodeGear(value(now, kGear, 0))
            reading.lamps = decodeLamps(value(now, kLowBeam, 0))
            reading.speed = (value(now, kCarSpeed) as? Number)?.toFloat()?.let(::decodeSpeed)
            val outside = value(now, kAirTemperature, kOutsideArea)
            reading.outside = if (android.os.Build.MODEL == "C518") {
                L06Signals.outside(outside, value(now, kVendorValid, 4), value(now, kTimeout, 0))
            } else decodeTemperature(outside) ?: decodeTemperature(value(now, kEnvironmentTemperature, 0))
        } catch (_: VcarUnavailable) {
            // 连接仍在退避期，保留已取得的读数。
        } catch (e: Exception) {
            drop()
        }
        return reading
    }

    override fun read(field: L06Hvac): Any? = value(SystemClock.elapsedRealtime(), field.id, field.area)

    private inline fun <T> climateTransaction(code: Int, encode: (Parcel) -> Unit, decode: (Parcel) -> T): T {
        val binder = properties ?: throw VcarUnavailable()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(kVcarPropertyInterface)
            encode(data)
            if (!binder.transact(code, data, reply, 0)) throw RemoteException("virtualcar refused $code")
            reply.readException()
            check(reply.dataAvail() >= 4)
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
        climateTransaction(kTxGetPropertyConfig, { it.writeInt(field.id) }) { reply ->
            if (reply.readInt() != 1 || reply.readInt() != 3) return@climateTransaction emptyMap() // READ_WRITE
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
    override fun write(field: L06Hvac, value: Number): Int = climateTransaction(kTxSetValue, { data ->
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
}

/** 隔离可选的 Android Automotive SDK 符号，只在有 android.car 的系统里创建。 */
private class CarReader(private val context: Context) {
    private var car: Car? = null
    private var supported: Set<Int>? = null // 支持的属性；取不到清单时为 null
    private val blocked = mutableSetOf<Int>() // 本轮缓存期内被拒绝读取的属性
    private var refreshAt = 0L
    private var retryAt = 0L
    private var energyGranted = false
    private var speedGranted = false

    private val requested = ArraySet<Int>().apply {
        add(VehiclePropertyIds.RANGE_REMAINING)
        add(VehiclePropertyIds.EV_BATTERY_LEVEL)
        add(VehiclePropertyIds.EV_CURRENT_BATTERY_CAPACITY)
        add(VehiclePropertyIds.INFO_EV_BATTERY_CAPACITY)
        add(VehiclePropertyIds.GEAR_SELECTION)
        add(VehiclePropertyIds.HEADLIGHTS_STATE)
        add(VehiclePropertyIds.ENV_OUTSIDE_TEMPERATURE)
        add(VehiclePropertyIds.PERF_VEHICLE_SPEED)
        add(VehiclePropertyIds.PERF_VEHICLE_SPEED_DISPLAY)
    }

    /** 读一轮；服务不可用时数值保持未知。 */
    fun read(now: Long): Reading {
        val reading = Reading()
        try {
            sample(now, reading)
        } catch (e: Exception) {
            close()
        } catch (e: LinkageError) {
            close()
        }
        return reading
    }

    /** 断开 CarService，等待重试间隔后再连接。 */
    fun close() {
        runCatching { car?.disconnect() }
        car = null
        supported = null
        retryAt = SystemClock.elapsedRealtime() + kRetryMs
    }

    /** 连接 CarService 并逐项读取。 */
    private fun sample(now: Long, reading: Reading) {
        val source = car ?: connect(now) ?: return
        check(source.isConnected) { "car service is disconnected" }
        val manager = source.getCarManager(Car.PROPERTY_SERVICE) as CarPropertyManager
        manager.refresh()
        val level = manager.number(VehiclePropertyIds.EV_BATTERY_LEVEL)
        val capacity = manager.number(VehiclePropertyIds.EV_CURRENT_BATTERY_CAPACITY)?.takeIf { it > 0f } ?: manager.number(VehiclePropertyIds.INFO_EV_BATTERY_CAPACITY)
        if (level != null && capacity != null && capacity > 0 && level <= capacity) {
            reading.soc = (100 * level / capacity).roundToInt().coerceIn(0, 100)
        }
        reading.range = manager.number(VehiclePropertyIds.RANGE_REMAINING)?.div(1000f)?.roundToInt()
        reading.gear = when (manager.value(VehiclePropertyIds.GEAR_SELECTION, 0)) {
            VehicleGear.GEAR_PARK -> 'P'.code
            VehicleGear.GEAR_REVERSE -> 'R'.code
            VehicleGear.GEAR_NEUTRAL -> 'N'.code
            VehicleGear.GEAR_DRIVE -> 'D'.code
            else -> null
        }
        reading.lamps = when (manager.value(VehiclePropertyIds.HEADLIGHTS_STATE, 0)) {
            0 -> 0
            1, 2 -> 1
            else -> null
        }
        reading.outside = (manager.value(VehiclePropertyIds.ENV_OUTSIDE_TEMPERATURE, 0) as? Number)?.toFloat()?.takeIf { it.isFinite() && it in -80f..90f }?.roundToInt()
        // Android Car 的车速单位为 m/s，换算为车机显示的 km/h。
        reading.speed = (manager.number(VehiclePropertyIds.PERF_VEHICLE_SPEED_DISPLAY)
            ?: manager.number(VehiclePropertyIds.PERF_VEHICLE_SPEED))?.times(3.6f)?.let(::decodeSpeed)
    }

    /** 连接 CarService；车机没有这项服务时返回 null 并推迟重试。 */
    private fun connect(now: Long): Car? {
        if (now < retryAt) throw IllegalStateException("waiting for car service retry")
        val created = Car.createCar(context)
        if (created == null) retryAt = now + kRetryMs
        car = created
        return created
    }

    /** 只查询需要的属性；授权状态变化后的下一轮立即刷新。 */
    private fun CarPropertyManager.refresh() {
        val now = SystemClock.elapsedRealtime()
        val granted = context.checkSelfPermission(kEnergy) == PackageManager.PERMISSION_GRANTED
        val speedAllowed = context.checkSelfPermission(kCarSpeedPermission) == PackageManager.PERMISSION_GRANTED
        if (now < refreshAt && granted == energyGranted && speedAllowed == speedGranted) return
        // 取不到配置清单时逐项直接读取，由 getProperty 报告哪些属性不支持。
        supported = runCatching { getPropertyList(requested).mapTo(mutableSetOf()) { it.propertyId } }.getOrNull()
        blocked.clear()
        energyGranted = granted
        speedGranted = speedAllowed
        refreshAt = now + kRetryMs
    }

    /** 读取全局区域的非负数值，单位保持 Android Car 的定义。 */
    private fun CarPropertyManager.number(id: Int): Float? = (value(id, 0) as? Number)?.toFloat()?.takeIf { it.isFinite() && it >= 0f }

    /** 单个属性的失败不影响其他属性。 */
    private fun CarPropertyManager.value(id: Int, area: Int): Any? {
        val known = supported
        if (id in blocked || (known != null && id !in known)) return null
        return try {
            getProperty<Any>(id, area)?.takeIf { it.status == CarPropertyValue.STATUS_AVAILABLE }?.value
        } catch (e: SecurityException) {
            blocked.add(id)
            null
        } catch (e: RuntimeException) {
            null
        }
    }
}

/** 一次采样会话：两个读取线程互不阻塞，合并线程只读取它们最近一轮的结果。 */
private class Session(val virtual: VirtualCarClient, val car: CarReader?) {
    val latestVirtual = AtomicReference<Timed?>()
    val latestCar = AtomicReference<Timed?>()
    val workers = listOf(
        Executors.newSingleThreadScheduledExecutor { runnable -> Thread(runnable, "deepal-vcar") },
        Executors.newSingleThreadScheduledExecutor { runnable -> Thread(runnable, "deepal-car") },
        Executors.newSingleThreadScheduledExecutor { runnable -> Thread(runnable, "deepal-merge") }
    )
    val jobs = ArrayList<ScheduledFuture<*>>()
}

private val gate = Any()
private var generation = 0 // 会话编号，只在 gate 内读写
private var last: Snapshot? = null // 上次发布的快照，只在 gate 内读写

/** 两个来源里优先取虚拟车服务的读数，其次取 Android Car，都没有时为 null。 */
private fun <T> pick(vcar: T?, car: T?): T? = vcar ?: car

/**
 * 合并两路最近一轮的结果并发布；超时没有新读数的来源按未知处理。
 * @param latestVirtual 虚拟车服务的最近一轮
 * @param latestCar Android Car 的最近一轮
 * @param token 会话编号，已停止的会话不再发布
 */
private fun merge(latestVirtual: AtomicReference<Timed?>, latestCar: AtomicReference<Timed?>, token: Int) {
    try {
        val now = SystemClock.elapsedRealtime()
        val virtual = latestVirtual.get()
        val android = latestCar.get()
        val v = virtual?.reading?.takeIf { now - virtual.at < kStaleMs }
        val c = android?.reading?.takeIf { now - android.at < kStaleMs }
        val snapshot = Snapshot(
            pick(v?.range, c?.range) ?: -1,
            pick(v?.soc, c?.soc) ?: -1,
            pick(v?.minutes, c?.minutes) ?: -1,
            pick(v?.tripKm, c?.tripKm) ?: -1f,
            pick(v?.consumption, c?.consumption) ?: -1000f,
            pick(v?.gear, c?.gear) ?: -1,
            pick(v?.lamps, c?.lamps) ?: -1,
            pick(v?.outside, c?.outside) ?: Int.MIN_VALUE,
            pick(v?.speed, c?.speed) ?: -1
        )
        synchronized(gate) {
            if (generation != token || snapshot == last) return
            last = snapshot
            VehicleData.publish(snapshot.range, snapshot.battery, snapshot.minutes, snapshot.tripKm, snapshot.consumption, snapshot.gear, snapshot.lamps, snapshot.outside, snapshot.speed)
        }
    } catch (e: Exception) {
        // 周期任务里不能留下未处理的异常，否则之后的读取都会停止。
    }
}

/** 可选车机服务入口。先读原厂虚拟车服务，Android Car 标准属性作为后备。 */
object VehicleData {
    private var session: Session? = null // 当前采样会话，只在主线程读写

    /** 把只读快照交给原生缓存；未授权、无效或不支持的属性保持未知。 */
    external fun publish(range: Int, battery: Int, minutes: Int, tripKm: Float, consumption: Float, gear: Int, lamps: Int, outside: Int, speedKph: Int)

    /** 启动采样，并在运行时申请 Android Car 的能源读取权限。 */
    fun start(activity: Activity) {
        stop()
        val context = activity.applicationContext
        val library = runCatching { Class.forName("android.car.Car") }.isSuccess
        // 没有车机运行库且并非目标车机时，不轮询系统私有服务。
        if (!library && android.os.Build.MODEL != "C518" &&
            !context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) {
            publish(-1, -1, -1, -1f, -1000f, -1, -1, Int.MIN_VALUE, -1)
            return
        }
        if (library) {
            val needed = buildList {
                if (activity.checkSelfPermission(kEnergy) != PackageManager.PERMISSION_GRANTED) add(kEnergy)
                if (activity.checkSelfPermission(kCarSpeedPermission) != PackageManager.PERMISSION_GRANTED) add(kCarSpeedPermission)
            }
            if (needed.isNotEmpty()) activity.requestPermissions(needed.toTypedArray(), kPermissionRequest)
        }
        val reader = if (library) CarReader(context) else null
        val started = Session(VirtualCarClient(), reader)
        session = started
        val token = generation
        started.jobs += started.workers[0].scheduleWithFixedDelay({
            val now = SystemClock.elapsedRealtime()
            started.latestVirtual.set(Timed(now, started.virtual.read(now)))
        }, 0, kPeriodMs, TimeUnit.MILLISECONDS)
        if (reader != null) started.jobs += started.workers[1].scheduleWithFixedDelay({
            val now = SystemClock.elapsedRealtime()
            started.latestCar.set(Timed(now, reader.read(now)))
        }, 0, kPeriodMs, TimeUnit.MILLISECONDS)
        started.jobs += started.workers[2].scheduleWithFixedDelay({ merge(started.latestVirtual, started.latestCar, token) }, 0, kPeriodMs, TimeUnit.MILLISECONDS)
    }

    /** 停止采样并清空快照；卡在车机调用上的线程不等待。 */
    fun stop() {
        val running = session ?: return
        session = null
        synchronized(gate) {
            generation++
            last = null
            runCatching { publish(-1, -1, -1, -1f, -1000f, -1, -1, Int.MIN_VALUE, -1) }
        }
        running.jobs.forEach { it.cancel(false) }
        running.workers[1].execute { running.car?.close() }
        running.workers.forEach { it.shutdown() }
    }
}
