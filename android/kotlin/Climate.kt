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
import kotlin.math.abs
import kotlin.math.roundToInt

/** 轮询和命令在同一个后台线程串行执行。每次点按只发送目标，不等待读回。 */
object Climate {
    private val worker = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var active: Session? = null
    private external fun publish(values: IntArray, mask: Int, status: String, steps: IntArray)
    private external fun error(key: String, target: Int, message: String)

    private class Snapshot(val values: IntArray, val steps: IntArray, val virtual: Int, standard: Int) {
        val mask = virtual or standard
    }

    fun start(context: Context) {
        if (active != null) stop()
        val virtual = if (android.os.Build.MODEL == "C518") L06Climate(VirtualCarClient()) else null
        val library = runCatching { Class.forName("android.car.Car") }.isSuccess
        if (!library && virtual == null) {
            publish(IntArray(L06Hvac.entries.size) { -1 }, 0, "此设备无法调节车辆空调", IntArray(L06Hvac.entries.size) { 1 })
            return
        }
        val session = Session(context.applicationContext, virtual, library)
        active = session
        session.poll = worker.scheduleWithFixedDelay(session::sample, 0, 1, TimeUnit.SECONDS)
    }

    fun command(key: String, target: Int): Boolean {
        val field = L06Hvac.entries.find { it.key == key } ?: return false
        return field.acceptsTarget(target) && active?.command(field, target) == true
    }

    fun stop() {
        val session = active
        active = null
        session?.poll?.cancel(false)
        publish(IntArray(L06Hvac.entries.size) { -1 }, 0, "", IntArray(L06Hvac.entries.size) { 1 })
        worker.execute { session?.reset() }
    }

    private class Session(val app: Context, val virtual: L06Climate?, val library: Boolean) {
        var poll: ScheduledFuture<*>? = null
        @Volatile private var latest: Snapshot? = null
        private var reader: HvacReader? = null

        fun reset() {
            runCatching { reader?.close() }
            reader = null
        }

        fun sample() {
            if (active !== this) return
            val now = SystemClock.elapsedRealtime()
            val values = IntArray(L06Hvac.entries.size) { -1 }
            val steps = IntArray(L06Hvac.entries.size) { 1 }
            val vendor = runCatching { virtual?.sampleInto(now, values) ?: 0 }.getOrDefault(0)
            val denied = virtual?.denied ?: 0
            val granted = library && app.checkSelfPermission("android.car.permission.CONTROL_CAR_CLIMATE") == PackageManager.PERMISSION_GRANTED
            val standard = if (!granted) 0 else try {
                (reader ?: HvacReader(app).also { reader = it }).sampleInto(values, vendor or denied, steps)
            } catch (_: Exception) {
                reset()
                0
            } catch (_: LinkageError) {
                reset()
                0
            }
            val state = Snapshot(values, steps, vendor, standard)
            val count = values.count { it >= 0 }
            val status = when {
                count == 0 && virtual == null && !granted -> "暂无空调读数，未获控制权限"
                count == 0 -> "无可读空调属性，请检查车机服务和权限"
                denied != 0 -> "车机拒绝了部分控制权限，受限项只读"
                state.mask == 0 -> "只读 · ${count} 项可读，调节请打开原厂空调"
                vendor != 0 -> "原厂空调 · ${count} 项可读，调节以车辆回报为准"
                else -> "已连接 · ${count} 项可读，灰色按钮暂不可用"
            }
            if (active !== this) return
            latest = state
            publish(values, state.mask, status, steps)
        }

        fun command(field: L06Hvac, target: Int): Boolean {
            val state = latest ?: return false
            if (state.mask and field.bit == 0) return false
            worker.execute {
                if (active !== this) return@execute
                val fresh = latest
                val message = if (fresh == null || fresh.mask and field.bit == 0) {
                    "该空调项当前不可调节"
                } else try {
                    if (virtual != null && fresh.virtual and field.bit != 0) {
                        virtual.set(field, target, SystemClock.elapsedRealtime())
                    } else {
                        checkNotNull(reader).set(field.ordinal, target)
                    }
                } catch (_: SecurityException) {
                    "车机拒绝控制权限"
                } catch (_: Exception) {
                    "空调控制失败，请检查车机状态"
                } catch (_: LinkageError) {
                    "空调服务不可用"
                }
                if (message != null && active === this) error(field.key, target, message)
            }
            return true
        }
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

    fun sampleInto(values: IntArray, skip: Int, steps: IntArray): Int {
        check(car.isConnected)
        val now = SystemClock.elapsedRealtime()
        if (now >= refresh) {
            config = manager.getPropertyList(requested).associateBy { it.propertyId }
            refresh = now + 30000
        }
        var mask = 0
        for (i in ids.indices) {
            if (skip and (1 shl i) != 0) continue
            val value = runCatching { read(i) }.getOrDefault(-1)
            if (value < 0) continue
            values[i] = value
            val cfg = config[ids[i]]
            if (cfg?.access == CarPropertyConfig.VEHICLE_PROPERTY_ACCESS_READ_WRITE) {
                mask = mask or (1 shl i)
                // 温控配置步长单位为 0.1 °C；界面温度以半度为最小单位。
                if (i < 2) {
                    val range = cfg.configArray
                    steps[i] = if (range.size >= 3 && range[2] in 1..100 && range[2] % 5 == 0) range[2] / 5 else 1
                }
            }
        }
        return mask
    }

    fun set(index: Int, target: Int): String? {
        val id = ids[index]
        val cfg = config[id] ?: return "车机未提供该属性"
        val zone = area(index, cfg) ?: return "车机未提供对应区域"
        if (cfg.access != CarPropertyConfig.VEHICLE_PROPERTY_ACCESS_READ_WRITE) return "该属性不可写"
        return when (index) {
            0, 1 -> {
                // VHAL 温控配置前三项单位为 0.1 °C，按车机给出的步长核对目标。
                val range = cfg.configArray
                if (range.size < 3 || range[2] !in 1..100 || range[2] % 5 != 0) return "温度步长不支持"
                val next = target * 5
                if (next !in range[0]..range[1] || (next - range[0]) % range[2] != 0) return "温度超出可调范围"
                manager.setFloatProperty(id, zone, next / 10f)
                null
            }
            2 -> {
                val min = cfg.getMinValue(zone) as? Int ?: return "未提供最低风量"
                val max = cfg.getMaxValue(zone) as? Int ?: return "未提供最高风量"
                if (target !in min..max || target < 0) return "风量超出可调范围"
                manager.setIntProperty(id, zone, target)
                null
            }
            else -> {
                if (target !in 0..1) return "开关目标值无效"
                manager.setBooleanProperty(id, zone, target == 1)
                null
            }
        }
    }

    fun close() = car.disconnect()
}
