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
import java.lang.reflect.Method
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

private const val kEnergy = "android.car.permission.CAR_ENERGY"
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
private const val kTxGetValue = 3
private const val kTxIsConnected = 7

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
private const val kLowBeam = 826278785 // ID_HEADLIGHTS_ON：近光灯，2 开启、1 关闭
private const val kAirTemperature = 945815826 // ID_INOUT_AIR_TEMP：区域 2 为车外温度，°C
private const val kOutsideArea = 2
private const val kEnvironmentTemperature = 828375582 // ID_ENVIRONMENTAL_TEMP：环境温度，°C

// 原厂左侧卡片的解码规则，见 com.adayo.apacard.utils.DataFormatUtil。
private const val kRangeLimit = 2047 // 只把 0–2046 km 当作有效续航
private const val kConsumptionLimit = 510 // 电耗原值的上限
private const val kConsumptionOffset = 200 // 电耗原值的偏移
private const val kTripLimitMetres = 9_999_999
private const val kTripLimitMinutes = 65_534
private const val kTripSlackMetres = 2_000f // 行驶时间按分钟取整，起步的最后一分钟留出余量
private const val kMetresPerMinute = 200_000f / 60f // 200 km/h，用来排除被误读的其他信号

private const val kFromCar = "CAR"
private const val kFromSocDisplay = "PCU_SOC_DSP"
private const val kFromSocBattery = "PB_SOC"
private const val kFromRangeDisplay = "EDTE_DISP"
private const val kFromRangeRemaining = "EV_REMAINING"
private const val kFromTrip = "THIS_TRIP"
private val kSocSignals = listOf(kSocDisplay to kFromSocDisplay, kSocBattery to kFromSocBattery)
private val kRangeSignals = listOf(kRangeDisplay to kFromRangeDisplay, kRangeRemaining to kFromRangeRemaining)

private const val kDenySoc = 1
private const val kDenyRange = 2
private const val kDenyTrip = 4
private const val kDenyGear = 8
private const val kDenyLamp = 16
private const val kDenyTemperature = 32

/** 数据源的连接状态，数值只出现在诊断字符串里。 */
private object Link {
    const val WAIT = 0 // 尚未完成第一轮读取
    const val OK = 1 // 已经读到数据
    const val NO_CAR = 2 // 服务在运行，但没有连到车辆
    const val NO_SERVICE = 3 // 车机没有这项服务
    const val NO_API = 4 // 系统隐藏接口不可用
    const val NO_LIBRARY = 5 // 系统没有 android.car
    const val ERROR = 6 // 连接或读取失败，等待重试
}


/** 虚拟车服务不可用；link 说明原因，取值见 Link。 */
private class VcarLink(val link: Int) : Exception()

/** 一轮行程读数；时间或电耗为 null 表示该分项未知。 */
private class Trip(val metres: Int, val minutes: Int?, val consumption: Float?)

/** 某个数据源一轮读取的结果，null 一律表示未知。 */
private class Reading {
    var link = Link.WAIT // 连接状态
    var denied = 0 // 被服务拒绝访问的属性，见 kDeny*
    var soc: Int? = null // 动力电池电量，%
    var socFrom = "" // 电量来源标签
    var range: Int? = null // 剩余续航，km
    var rangeFrom = "" // 续航来源标签
    var minutes: Int? = null // 本次行驶时间，min
    var tripKm: Float? = null // 本次行驶里程，km
    var consumption: Float? = null // 平均电耗，kWh/100km，回馈多于耗电的行程可以为负
    var tripFrom = "" // 行程来源标签
    var gear: Int? = null // 挡位字符编码
    var locked: Int? = null // 车锁：1 全部上锁，0 有车门未锁
    var lamps: Int? = null // 近光灯：1 开启，0 关闭
    var outside: Int? = null // 车外温度，°C
}

/** 一轮读取及其完成时刻，合并线程据此判断读数是否过期。 */
private class Timed(val at: Long, val reading: Reading)

/** 交给原生缓存的快照，未知值已换成约定的缺省值。 */
private data class Snapshot(val range: Int, val battery: Int, val minutes: Int, val tripKm: Float, val consumption: Float, val gear: Int, val locked: Int, val lamps: Int, val outside: Int, val diagnostic: String)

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

/**
 * 原厂虚拟车服务的只读客户端，按 com.openos.virtualcar 的 AIDL 桩手工编码 Binder 调用。
 * 只调用取服务、查询连接和读值三个事务，不写入任何属性。
 */
private class VirtualCarReader {
    private var lookup: Method? = null // ServiceManager.getService
    private var properties: IBinder? = null // virtualcar_property_service
    private var reason = Link.ERROR // 退避期间沿用的连接状态
    private var retryAt = 0L // 下一次允许重新取服务的时间
    private val backoff = HashMap<Long, Long>() // 各属性的退避到期时间
    private var roundDenied = 0 // 本轮被拒绝访问的属性

    /** 读一轮属性；服务不可用时只报告连接状态，数值保持未知。 */
    fun read(now: Long): Reading {
        val reading = Reading()
        roundDenied = 0
        try {
            reading.link = if (connected(now)) Link.OK else Link.NO_CAR
            if (reading.link != Link.OK) return reading
            for ((id, from) in kSocSignals) {
                val soc = decodeSoc(value(now, id, 0, kDenySoc))
                if (soc != null) {
                    reading.soc = soc
                    reading.socFrom = from
                    break
                }
            }
            for ((id, from) in kRangeSignals) {
                val range = decodeRange(value(now, id, 0, kDenyRange))
                if (range != null) {
                    reading.range = range
                    reading.rangeFrom = from
                    break
                }
            }
            val trip = decodeTrip(value(now, kTripMetres, 0, kDenyTrip), value(now, kTripMinutes, 0, kDenyTrip), value(now, kTripConsumption, 0, kDenyTrip))
            if (trip != null) {
                reading.minutes = trip.minutes
                reading.tripKm = trip.metres / 1000f
                reading.consumption = trip.consumption
                reading.tripFrom = kFromTrip
            }
            reading.gear = decodeGear(value(now, kGear, 0, kDenyGear))
            reading.lamps = decodeLamps(value(now, kLowBeam, 0, kDenyLamp))
            reading.outside = decodeTemperature(value(now, kAirTemperature, kOutsideArea, kDenyTemperature)) ?: decodeTemperature(value(now, kEnvironmentTemperature, 0, kDenyTemperature))
        } catch (e: VcarLink) {
            reading.link = e.link
        } catch (e: Exception) {
            drop()
            reading.link = Link.ERROR
        }
        reading.denied = roundDenied
        return reading
    }

    /** 属性服务是否已经连到车辆；查询失败按未连接处理，不影响后面的数值读取。 */
    private fun connected(now: Long): Boolean {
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
     * @param denied 被拒绝访问时记入诊断的标志位
     */
    private fun value(now: Long, id: Int, area: Int, denied: Int): Any? {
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
                if (status == kStatusAccessDenied) roundDenied = roundDenied or denied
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
        if (now < retryAt) throw VcarLink(reason)
        val remote = locate()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(kVcarInterface)
            data.writeString(kVcarPropertyService)
            if (!remote.transact(kTxGetPropertyService, data, reply, 0)) fail(Link.NO_SERVICE)
            reply.readException()
            val found = reply.readStrongBinder() ?: fail(Link.NO_SERVICE)
            properties = found
            return found
        } catch (e: RemoteException) {
            fail(Link.ERROR)
        } finally {
            reply.recycle()
            data.recycle()
        }
        throw VcarLink(reason)
    }

    /** 经系统的 ServiceManager 找到 virtualcar_service。 */
    private fun locate(): IBinder {
        val method = lookup ?: findLookup() ?: fail(Link.NO_API)
        val binder = try {
            method.invoke(null, kVcarService) as? IBinder
        } catch (e: ReflectiveOperationException) {
            null
        } catch (e: LinkageError) {
            null
        }
        if (binder == null || !binder.isBinderAlive) fail(Link.NO_SERVICE)
        return binder
    }

    /** 反射 ServiceManager.getService；Android 14 上它是不受支持但仍可访问的接口。 */
    private fun findLookup(): Method? {
        lookup?.let { return it }
        return runCatching { Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java) }
            .getOrNull()?.also { lookup = it }
    }

    /** 记下连接状态并退避一段时间，然后以连接异常结束当前的读取。 */
    private fun fail(link: Int): Nothing {
        reason = link
        retryAt = SystemClock.elapsedRealtime() + if (link == Link.NO_API) kRetryMs else kFastRetryMs
        throw VcarLink(link)
    }

    /** 服务进程已经变化，丢弃缓存的 Binder，稍后重新取服务。 */
    private fun drop() {
        properties = null
        reason = Link.ERROR
        retryAt = SystemClock.elapsedRealtime() + kFastRetryMs
    }
}

/** 隔离可选的 Android Automotive SDK 符号，只在有 android.car 的系统里创建。 */
private class CarReader(private val context: Context) {
    private var car: Car? = null
    private var supported: Map<Int, IntArray>? = null // 支持的属性及其区域；取不到清单时为 null
    private val blocked = mutableSetOf<Int>() // 本轮缓存期内被拒绝读取的属性
    private var refreshAt = 0L
    private var retryAt = 0L
    private var energyGranted = false

    private val requested = ArraySet<Int>().apply {
        add(VehiclePropertyIds.RANGE_REMAINING)
        add(VehiclePropertyIds.EV_BATTERY_LEVEL)
        add(VehiclePropertyIds.EV_CURRENT_BATTERY_CAPACITY)
        add(VehiclePropertyIds.INFO_EV_BATTERY_CAPACITY)
        add(VehiclePropertyIds.GEAR_SELECTION)
        add(VehiclePropertyIds.HEADLIGHTS_STATE)
        add(VehiclePropertyIds.DOOR_LOCK)
        add(VehiclePropertyIds.ENV_OUTSIDE_TEMPERATURE)
    }

    /** 读一轮；服务不可用时只报告连接状态，数值保持未知。 */
    fun read(now: Long): Reading {
        val reading = Reading()
        try {
            reading.link = sample(now, reading)
        } catch (e: Exception) {
            close()
            reading.link = Link.ERROR
        } catch (e: LinkageError) {
            close()
            reading.link = Link.ERROR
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

    /** 连接 CarService 并逐项读取，返回连接状态。 */
    private fun sample(now: Long, reading: Reading): Int {
        val source = car ?: connect(now) ?: return Link.NO_SERVICE
        check(source.isConnected) { "car service is disconnected" }
        val manager = source.getCarManager(Car.PROPERTY_SERVICE) as CarPropertyManager
        manager.refresh()
        val level = manager.number(VehiclePropertyIds.EV_BATTERY_LEVEL)
        val capacity = manager.number(VehiclePropertyIds.EV_CURRENT_BATTERY_CAPACITY)?.takeIf { it > 0f } ?: manager.number(VehiclePropertyIds.INFO_EV_BATTERY_CAPACITY)
        if (level != null && capacity != null && capacity > 0 && level <= capacity) {
            reading.soc = (100 * level / capacity).roundToInt().coerceIn(0, 100)
            reading.socFrom = kFromCar
        }
        val range = manager.number(VehiclePropertyIds.RANGE_REMAINING)?.div(1000f)?.roundToInt()
        if (range != null) {
            reading.range = range
            reading.rangeFrom = kFromCar
        }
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
        val doors = VehiclePropertyIds.DOOR_LOCK
        val locks = (supported?.get(doors) ?: intArrayOf()).map { manager.value(doors, it) as? Boolean }
        reading.locked = when {
            false in locks -> 0
            locks.isNotEmpty() && locks.all { it == true } -> 1
            else -> null
        }
        reading.outside = (manager.value(VehiclePropertyIds.ENV_OUTSIDE_TEMPERATURE, 0) as? Number)?.toFloat()?.takeIf { it.isFinite() && it in -80f..90f }?.roundToInt()
        return Link.OK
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
        if (now < refreshAt && granted == energyGranted) return
        // 取不到配置清单时逐项直接读取，由 getProperty 报告哪些属性不支持。
        supported = runCatching { getPropertyList(requested).associate { it.propertyId to it.areaIds } }.getOrNull()
        blocked.clear()
        energyGranted = granted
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
private class Session(val virtual: VirtualCarReader, val car: CarReader?) {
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
 * @param context 用来查询权限状态
 * @param latestVirtual 虚拟车服务的最近一轮
 * @param latestCar Android Car 的最近一轮
 * @param token 会话编号，已停止的会话不再发布
 */
private fun merge(context: Context, latestVirtual: AtomicReference<Timed?>, latestCar: AtomicReference<Timed?>, token: Int) {
    try {
        val now = SystemClock.elapsedRealtime()
        val virtual = latestVirtual.get()
        val android = latestCar.get()
        val v = virtual?.reading?.takeIf { now - virtual.at < kStaleMs }
        val c = android?.reading?.takeIf { now - android.at < kStaleMs }
        val denied = v?.denied ?: 0
        val diagnostic = when {
            v?.soc != null || c?.soc != null || v?.range != null || c?.range != null -> {
                val soc = v?.socFrom?.ifEmpty { null } ?: if (c?.soc != null) "Android Car" else "未上报"
                val range = v?.rangeFrom?.ifEmpty { null } ?: if (c?.range != null) "Android Car" else "未上报"
                "电量来源：$soc　续航来源：$range"
            }
            denied and kDenySoc != 0 -> "未获动力电池读取权限"
            c?.link == Link.NO_LIBRARY && v?.link != Link.OK -> "此设备未连接车辆服务"
            c?.link == Link.OK && context.checkSelfPermission(kEnergy) != PackageManager.PERMISSION_GRANTED -> "请在系统设置中允许读取车辆能源数据"
            v?.link == Link.OK || c?.link == Link.OK -> "已连接，车辆暂未上报电量和续航"
            v == null && c == null -> "正在连接车辆服务…"
            else -> "暂时无法读取车况，正在重试"
        }
        val snapshot = Snapshot(
            pick(v?.range, c?.range) ?: -1,
            pick(v?.soc, c?.soc) ?: -1,
            pick(v?.minutes, c?.minutes) ?: -1,
            pick(v?.tripKm, c?.tripKm) ?: -1f,
            pick(v?.consumption, c?.consumption) ?: -1000f,
            pick(v?.gear, c?.gear) ?: -1,
            pick(v?.locked, c?.locked) ?: -1,
            pick(v?.lamps, c?.lamps) ?: -1,
            pick(v?.outside, c?.outside) ?: Int.MIN_VALUE,
            diagnostic
        )
        synchronized(gate) {
            if (generation != token || snapshot == last) return
            last = snapshot
            VehicleData.publish(snapshot.range, snapshot.battery, snapshot.minutes, snapshot.tripKm, snapshot.consumption, snapshot.gear, snapshot.locked, snapshot.lamps, snapshot.outside, snapshot.diagnostic)
        }
    } catch (e: Exception) {
        // 周期任务里不能留下未处理的异常，否则之后的读取都会停止。
    }
}

/** 可选车机服务入口。先读原厂虚拟车服务，Android Car 标准属性作为后备。 */
object VehicleData {
    private var session: Session? = null // 当前采样会话，只在主线程读写

    /** 把只读快照交给原生缓存；未授权、无效或不支持的属性保持未知。 */
    external fun publish(range: Int, battery: Int, minutes: Int, tripKm: Float, consumption: Float, gear: Int, locked: Int, lamps: Int, outside: Int, diagnostic: String)

    /** 启动采样，并在运行时申请 Android Car 的能源读取权限。 */
    fun start(activity: Activity) {
        stop()
        val context = activity.applicationContext
        val library = runCatching { Class.forName("android.car.Car") }.isSuccess
        // 没有车机运行库且并非目标车机时，不轮询系统私有服务。
        if (!library && android.os.Build.MODEL != "C518" &&
            !context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) {
            publish(-1, -1, -1, -1f, -1000f, -1, -1, -1, Int.MIN_VALUE, "此设备未连接车辆服务")
            return
        }
        if (library && activity.checkSelfPermission(kEnergy) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(kEnergy), kPermissionRequest)
        }
        val reader = if (library) CarReader(context) else null
        val started = Session(VirtualCarReader(), reader)
        session = started
        val token = generation
        started.jobs += started.workers[0].scheduleWithFixedDelay({
            val now = SystemClock.elapsedRealtime()
            started.latestVirtual.set(Timed(now, started.virtual.read(now)))
        }, 0, kPeriodMs, TimeUnit.MILLISECONDS)
        if (reader == null) started.latestCar.set(Timed(Long.MAX_VALUE, Reading().apply { link = Link.NO_LIBRARY }))
        if (reader != null) started.jobs += started.workers[1].scheduleWithFixedDelay({
            val now = SystemClock.elapsedRealtime()
            started.latestCar.set(Timed(now, reader.read(now)))
        }, 0, kPeriodMs, TimeUnit.MILLISECONDS)
        started.jobs += started.workers[2].scheduleWithFixedDelay({ merge(context, started.latestVirtual, started.latestCar, token) }, 0, kPeriodMs, TimeUnit.MILLISECONDS)
    }

    /** 停止采样并清空快照；卡在车机调用上的线程不等待。 */
    fun stop() {
        val running = session ?: return
        session = null
        synchronized(gate) {
            generation++
            last = null
            runCatching { publish(-1, -1, -1, -1f, -1000f, -1, -1, -1, Int.MIN_VALUE, "") }
        }
        running.jobs.forEach { it.cancel(false) }
        running.workers[1].execute { running.car?.close() }
        running.workers.forEach { it.shutdown() }
    }
}
