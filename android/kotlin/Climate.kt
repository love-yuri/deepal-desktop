package dev.deepal.desktop

import android.car.Car
import android.car.VehiclePropertyIds as Id
import android.car.hardware.CarPropertyConfig
import android.car.hardware.CarPropertyValue
import android.car.hardware.property.CarPropertyManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.ArraySet
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToInt

/** 顺序对应 ClimateData；轮询与命令串行执行，主线程不等待车机 Binder。 */
object Climate {
    private val keys = listOf("driver", "passenger", "fan", "front", "rear", "ac", "power", "recirc")
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val pending = AtomicBoolean()
    @Volatile private var generation = 0
    @Volatile private var ready = false
    private var poll: ScheduledFuture<*>? = null
    private var reader: HvacReader? = null
    private var message = ""
    private var until = 0L
    private external fun publish(values: IntArray, status: String)

    private fun unavailable(reason: String) {
        ready = false
        publish(IntArray(keys.size) { -1 }, reason)
    }

    fun start(context: Context) {
        val app = context.applicationContext
        if (runCatching { Class.forName("android.car.Car") }.isFailure) {
            unavailable("此设备无法调节车辆空调")
            return
        }
        val session = ++generation
        poll = worker.scheduleWithFixedDelay({
            if (session != generation) return@scheduleWithFixedDelay
            if (app.checkSelfPermission("android.car.permission.CONTROL_CAR_CLIMATE") != PackageManager.PERMISSION_GRANTED) {
                unavailable("未获车机空调控制权限")
                return@scheduleWithFixedDelay
            }
            try {
                val source = reader ?: HvacReader(app).also { reader = it }
                val values = source.sample()
                ready = values.any { it >= 0 }
                val status = when {
                    SystemClock.elapsedRealtime() < until -> message
                    !ready -> "无可读空调属性，请检查车机服务和权限"
                    else -> "已连接 · ${values.count { it >= 0 }} 项可读，灰色按钮暂不可用"
                }
                publish(values, status)
            } catch (_: Exception) {
                reset()
                unavailable("无法连接空调服务")
            } catch (_: LinkageError) {
                unavailable("车机接口版本不兼容")
            }
        }, 0, 1, TimeUnit.SECONDS)
    }

    /** 不排队重放触摸。单次写入后只读确认，不自动重试写入。 */
    fun command(key: String, delta: Int): Boolean {
        val index = keys.indexOf(key)
        if (!ready || index < 0 || (if (index < 3) delta !in listOf(-1, 1) else delta != 0)) return false
        val session = generation
        val deadline = SystemClock.elapsedRealtime() + 1200
        if (!pending.compareAndSet(false, true)) return false
        worker.execute {
            try {
                if (generation != session || !ready) return@execute
                val source = reader ?: return@execute
                message = try {
                    source.change(index, delta) { generation == session && SystemClock.elapsedRealtime() < deadline }
                } catch (_: SecurityException) {
                    "车机拒绝控制权限"
                } catch (_: Exception) {
                    "操作未确认，请检查车机状态"
                }
                until = SystemClock.elapsedRealtime() + 3500
                if (generation == session) publish(source.sample(), message)
            } catch (_: Exception) {
                unavailable("空调状态读取失败")
            } finally {
                pending.set(false)
            }
        }
        return true
    }

    private fun reset() {
        runCatching { reader?.close() }
        reader = null
        until = 0L
    }

    fun stop() {
        ready = false
        generation++
        poll?.cancel(false)
        worker.execute { reset() }
    }
}

/** 仅当系统提供 android.car 且已授权时加载。区域取自车机配置，不向所有区域广播写入。 */
private class HvacReader(context: Context) {
    private val car = checkNotNull(Car.createCar(context))
    private val ids = intArrayOf(Id.HVAC_TEMPERATURE_SET, Id.HVAC_TEMPERATURE_SET, Id.HVAC_FAN_SPEED,
        Id.HVAC_DEFROSTER, Id.HVAC_DEFROSTER, Id.HVAC_AC_ON, Id.HVAC_POWER_ON, Id.HVAC_RECIRC_ON)
    // 首排左/右座位位掩码为 1/4，前后风窗为 1/2。其他开关只操作驾驶员所在分区。
    private val masks = intArrayOf(1, 4, 1, 1, 2, 1, 1, 1)
    private val manager get() = car.getCarManager(Car.PROPERTY_SERVICE) as CarPropertyManager
    private val requested = ArraySet<Int>().apply { ids.forEach { add(it) } }
    private var config = emptyMap<Int, CarPropertyConfig<*>>()
    private var refresh = 0L

    private fun area(index: Int, cfg: CarPropertyConfig<*>): Int? {
        val mask = masks[index]
        return cfg.areaIds.singleOrNull { if (index == 3 || index == 4) it == mask else it and mask != 0 }
    }

    private fun read(index: Int): Int {
        val cfg = config[ids[index]] ?: return -1
        val zone = area(index, cfg) ?: return -1
        val property = manager.getProperty<Any>(ids[index], zone) ?: return -1
        if (property.status != CarPropertyValue.STATUS_AVAILABLE) return -1
        return when (val v = property.value) {
            is Float -> if (index < 2 && v.isFinite() && v in 0f..60f && abs(v * 2 - (v * 2).roundToInt()) < 0.01f) (v * 2).roundToInt() else -1
            is Int -> if (index == 2 && v >= 0) v else -1
            is Boolean -> if (index < 3) -1 else if (v) 1 else 0
            else -> -1
        }
    }

    fun sample(): IntArray {
        check(car.isConnected)
        val now = SystemClock.elapsedRealtime()
        if (now >= refresh) {
            config = manager.getPropertyList(requested).associateBy { it.propertyId }
            refresh = now + 30000
        }
        return IntArray(ids.size) { i -> runCatching { read(i) }.getOrDefault(-1) }
    }

    fun change(index: Int, delta: Int, current: () -> Boolean): String {
        val id = ids[index]
        val cfg = config[id] ?: return "车机未提供该属性"
        val zone = area(index, cfg) ?: return "车机未提供对应区域"
        if (cfg.access != CarPropertyConfig.VEHICLE_PROPERTY_ACCESS_READ_WRITE) return "该属性不可写"
        val old = read(index)
        if (old < 0) return "当前值不可用，未发送指令"
        val target = when (index) {
            0, 1 -> {
                // VHAL 温控配置前三项单位为 0.1 °C，按车机给出的步长调节。
                val range = cfg.configArray
                if (range.size < 3 || range[2] !in 1..100 || range[2] % 5 != 0) return "温度步长不支持"
                val next = old * 5 + delta * range[2]
                if (next !in range[0]..range[1] || (next - range[0]) % range[2] != 0) return "温度超出可调范围"
                if (!current()) return "请求已过期"
                manager.setFloatProperty(id, zone, next / 10f)
                next / 5
            }
            2 -> {
                val min = cfg.getMinValue(zone) as? Int ?: return "未提供最低风量"
                val max = cfg.getMaxValue(zone) as? Int ?: return "未提供最高风量"
                val next = old + delta
                if (next !in min..max || next < 0) return "风量超出可调范围"
                if (!current()) return "请求已过期"
                manager.setIntProperty(id, zone, next)
                next
            }
            else -> {
                if (!current()) return "请求已过期"
                manager.setBooleanProperty(id, zone, old == 0)
                1 - old
            }
        }
        repeat(4) {
            if (read(index) == target) return "车辆已回报目标值"
            Thread.sleep(120)
        }
        return "已请求，尚未收到目标值"
    }

    fun close() = car.disconnect()
}
