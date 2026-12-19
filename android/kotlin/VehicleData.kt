package dev.deepal.desktop

import android.app.Activity
import android.car.Car
import android.car.VehicleGear
import android.car.VehiclePropertyIds
import android.car.hardware.CarPropertyValue
import android.car.hardware.property.CarPropertyManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.ArraySet
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

private const val kEnergy = "android.car.permission.CAR_ENERGY"
private const val kRetryMs = 30_000L

/** 可选车机服务入口，不在未安装 android.car 的系统中加载 Car 类。 */
object VehicleData {
    private var reader: CarReader? = null
    private var retryAt = 0L
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private var job: java.util.concurrent.ScheduledFuture<*>? = null

    /** 发布只读快照；未授权、无效或不支持的属性为 -1。 */
    private external fun publish(range: Int, battery: Int, gear: Int, locked: Int, lamps: Int, outside: Int)

    /** 运行时仅申请可交互授权的车况读取权限。 */
    fun start(activity: Activity) {
        if (runCatching { Class.forName("android.car.Car") }.isFailure) return
        if (activity.checkSelfPermission(kEnergy) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(kEnergy), 101)
        }
        val context = activity.applicationContext
        job = worker.scheduleWithFixedDelay({
            if (SystemClock.elapsedRealtime() < retryAt) return@scheduleWithFixedDelay
            try {
                val source = reader ?: CarReader(context).also { reader = it }
                val values = source.read()
                publish(values.range, values.battery, values.gear, values.locked, values.lamps, values.outside)
            } catch (_: Exception) {
                disconnect()
            } catch (_: LinkageError) {
                disconnect()
            }
        }, 0, 1, TimeUnit.SECONDS)
    }

    /** 断开服务并清除旧快照。 */
    private fun disconnect() {
        runCatching { reader?.close() }
        reader = null
        retryAt = SystemClock.elapsedRealtime() + kRetryMs
        publish(-1, -1, -1, -1, -1, Int.MIN_VALUE)
    }

    /** 销毁时按采样顺序释放连接。 */
    fun stop() {
        job?.cancel(false)
        job = null
        worker.execute {
            disconnect()
            retryAt = 0L
        }
    }
}

private data class Sample(val range: Int, val battery: Int, val gear: Int, val locked: Int, val lamps: Int, val outside: Int)

/** 隔离可选的 Android Automotive SDK 符号。 */
private class CarReader(private val context: Context) {
    private val car = checkNotNull(Car.createCar(context))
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
    private val available = mutableMapOf<Int, IntArray>()
    private var refreshAt = 0L
    private var energyGranted = false

    /** 仅查询所需属性，首次授权后无需等待缓存到期。 */
    private fun CarPropertyManager.refresh() {
        val now = SystemClock.elapsedRealtime()
        val granted = context.checkSelfPermission(kEnergy) == PackageManager.PERMISSION_GRANTED
        if (now < refreshAt && granted == energyGranted) return
        available.clear()
        for (config in getPropertyList(requested)) available[config.propertyId] = config.areaIds
        energyGranted = granted
        refreshAt = now + kRetryMs
    }

    /** 同一属性的失败不影响其他属性。 */
    private fun CarPropertyManager.value(id: Int, area: Int = 0): Any? {
        if (id !in available) return null
        return try {
            getProperty<Any>(id, area)?.takeIf { it.status == CarPropertyValue.STATUS_AVAILABLE }?.value
        } catch (_: SecurityException) {
            available.remove(id)
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    /** 单位换算和枚举映射，不从总里程推算单次行程。 */
    fun read(): Sample {
        check(car.isConnected)
        val manager = car.getCarManager(Car.PROPERTY_SERVICE) as CarPropertyManager
        manager.refresh()
        fun number(id: Int) = (manager.value(id) as? Number)?.toFloat()?.takeIf { it.isFinite() && it >= 0 }
        val range = number(VehiclePropertyIds.RANGE_REMAINING)?.div(1000)?.roundToInt() ?: -1
        val level = number(VehiclePropertyIds.EV_BATTERY_LEVEL)
        val capacity = number(VehiclePropertyIds.EV_CURRENT_BATTERY_CAPACITY)?.takeIf { it > 0 }
            ?: number(VehiclePropertyIds.INFO_EV_BATTERY_CAPACITY)
        val battery = if (level != null && capacity != null && capacity > 0) {
            (100 * level / capacity).roundToInt().coerceIn(0, 100)
        } else -1
        val gear = when (manager.value(VehiclePropertyIds.GEAR_SELECTION)) {
            VehicleGear.GEAR_PARK -> 'P'.code
            VehicleGear.GEAR_REVERSE -> 'R'.code
            VehicleGear.GEAR_NEUTRAL -> 'N'.code
            VehicleGear.GEAR_DRIVE -> 'D'.code
            else -> -1
        }
        val lamps = when (manager.value(VehiclePropertyIds.HEADLIGHTS_STATE)) {
            0 -> 0
            1, 2 -> 1
            else -> -1
        }
        val doors = VehiclePropertyIds.DOOR_LOCK
        val areas = available[doors]
        val locks = areas?.map { manager.value(doors, it) as? Boolean }.orEmpty()
        val locked = when {
            false in locks -> 0
            locks.isNotEmpty() && locks.all { it == true } -> 1
            else -> -1
        }
        val outside = (manager.value(VehiclePropertyIds.ENV_OUTSIDE_TEMPERATURE) as? Number)
            ?.toFloat()?.takeIf { it.isFinite() && it in -80f..90f }?.roundToInt() ?: Int.MIN_VALUE
        return Sample(range, battery, gear, locked, lamps, outside)
    }

    /** 断开 CarService。 */
    fun close() = car.disconnect()
}
