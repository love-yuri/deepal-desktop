package dev.deepal.desktop.hvac

import android.car.VehiclePropertyIds as Id
import android.car.hardware.CarPropertyConfig
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import dev.deepal.desktop.Native
import dev.deepal.desktop.core.Channel
import dev.deepal.desktop.core.HvacKey
import dev.deepal.desktop.core.Workers
import dev.deepal.desktop.vehicle.CarProperties
import dev.deepal.desktop.vehicle.CarPropertySink
import dev.deepal.desktop.vehicle.VirtualCarClient
import dev.deepal.desktop.vehicle.VirtualCarListener
import kotlin.math.abs
import kotlin.math.roundToInt

private const val TAG = "HvacService"
private const val kControlClimate = "android.car.permission.CONTROL_CAR_CLIMATE"

/** 把一轮读回编成 native 期望的一条消息：八项读数、可调位图、八项步长。 */
private fun encodeRound(values: IntArray, mask: Int, steps: IntArray): IntArray {
    val count = L06Hvac.entries.size
    return IntArray(count * 2 + 1) { index ->
        when {
            index < count -> values[index]
            index == count -> mask
            else -> steps[index - count - 1]
        }
    }
}

/** 全部读数未知的一轮，停止或设备不支持时上报。 */
private fun unavailableRound(): IntArray =
    encodeRound(IntArray(L06Hvac.entries.size) { -1 }, 0, IntArray(L06Hvac.entries.size) { 1 })

/**
 * 空调服务。读取和命令在 vehicle 线程串行执行；每次点按只发送目标，不等待读回。
 * 一轮读回作为一条消息上报，界面不会看到半新半旧的组合。
 * 仅从属性回调获取数值，无定时读取。
 */
internal object HvacService {
    @Volatile private var active: Session? = null

    /** 开始读取；没有任何可用路径时上报全部不可用及原因。 */
    fun start(context: Context) {
        if (active != null) stop()
        val client = if (Build.MODEL == "C518") VirtualCarClient() else null
        val library = runCatching { Class.forName("android.car.Car") }.isSuccess
        if (!library && client == null) {
            Native.publishInts(Channel.HVAC, HvacKey.ROUND, unavailableRound())
            Native.publishText(Channel.HVAC, HvacKey.DIAGNOSTIC, "此设备无法调节车辆空调")
            return
        }
        val session = Session(context.applicationContext, client, library)
        active = session
        Workers.run { session.begin() }
    }

    fun command(key: String, target: Int): Boolean {
        val field = L06Hvac.entries.find { it.key == key } ?: return false
        return field.acceptsTarget(target) && active?.command(field, target) == true
    }

    /** native 侧就绪后重发一轮读回，补上启动竞态期间丢掉的上报。 */
    fun republish() {
        val session = active
        Workers.run { if (session !== null && session === active) session.publish(force = true) }
    }

    /** 停止读取并清空 native 侧的读数；卡在车机调用上的任务不等待。 */
    fun stop() {
        val session = active
        active = null
        session?.live = false
        Native.publishInts(Channel.HVAC, HvacKey.ROUND, unavailableRound())
        Native.publishText(Channel.HVAC, HvacKey.DIAGNOSTIC, "")
        Workers.run { session?.close() }
    }

    /** C518 只订阅原厂空调；其他车型使用已授权的 Android Car 回调。 */
    private class Session(val app: Context, val client: VirtualCarClient?, val library: Boolean) : CarPropertySink {
        val virtual = client?.let { L06Climate(it) }
        val ids = L06Hvac.entries.map { it.id }.distinct().toIntArray()
        val values = IntArray(L06Hvac.entries.size) { -1 }
        val steps = IntArray(values.size) { 1 }
        private val listener = VirtualCarListener(
            { events ->
                if (live) Workers.run {
                    if (!live) return@run
                    for (event in events) virtual?.update(values, event.id, event.area, event.value)
                    updateMask()
                }
            },
            { code, id ->
                Log.w(TAG, "原厂空调属性回调出错 code=$code id=$id")
                if (live) Workers.run {
                    if (!live) return@run
                    virtual?.update(values, id, null, null)
                    updateMask()
                }
            }
        )
        var standard: HvacReader? = null
        private var lastRound: IntArray? = null
        private var lastStatus: String? = null
        @Volatile var live = true
        @Volatile private var mask = 0

        fun begin() {
            if (!live) return
            val vendor = client
            if (vendor != null) {
                runCatching {
                    vendor.register(ids, listener) {
                        if (live) Workers.run {
                            values.fill(-1)
                            mask = 0
                            publish()
                        }
                    }
                }.onFailure { Log.w(TAG, "注册原厂空调回调失败", it) }
            } else if (library && app.checkSelfPermission(kControlClimate) == PackageManager.PERMISSION_GRANTED) {
                standard = HvacReader(app).also { it.subscribe(this) }
            }
            publish()
        }

        fun close() {
            live = false
            client?.unregister(ids, listener)
            standard?.close()
        }

        override fun changed(id: Int, area: Int, value: Any?) {
            if (live) Workers.run {
                if (!live) return@run
                val reader = standard ?: return@run
                mask = reader.update(values, steps, mask, id, area, value)
                publish()
            }
        }

        override fun unavailable(id: Int, area: Int) = changed(id, area, null)

        private fun updateMask() {
            mask = virtual?.writable(SystemClock.elapsedRealtime(), values) ?: 0
            publish()
        }

        /** 只重发缓存。一个批次最多发送一轮，重复事件不经过 JNI。 */
        fun publish(force: Boolean = false) {
            if (!live) return
            val previous = lastRound
            if (!force && previous != null && previous[values.size] == mask &&
                values.indices.all { previous[it] == values[it] && previous[it + values.size + 1] == steps[it] }) return
            val round = encodeRound(values, mask, steps)
            lastRound = round
            Native.publishInts(Channel.HVAC, HvacKey.ROUND, round)
            val count = values.count { it >= 0 }
            val status = when {
                count == 0 && virtual == null && standard == null -> "暂无空调读数，未获控制权限"
                count == 0 -> "暂无空调回调数据"
                (virtual?.denied ?: 0) != 0 -> "车机拒绝了部分控制权限，受限项只读"
                mask == 0 -> "只读 · ${count} 项可读，调节请打开原厂空调"
                virtual != null -> "原厂空调 · ${count} 项可读，调节以车辆回报为准"
                else -> "已连接 · ${count} 项可读，灰色按钮暂不可用"
            }
            if (force || status != lastStatus) {
                lastStatus = status
                Native.publishText(Channel.HVAC, HvacKey.DIAGNOSTIC, status)
            }
        }

        /**
         * 下发一条控制命令；命令在 vehicle 线程排队，读回由后续回调确认。
         * @return 命令是否已受理，不代表车辆已执行
         */
        fun command(field: L06Hvac, target: Int): Boolean {
            if (!live || mask and field.bit == 0) return false
            Workers.run {
                if (!live) return@run
                val message = if (mask and field.bit == 0) {
                    "该空调项当前不可调节"
                } else try {
                    if (virtual != null) {
                        virtual.set(field, target, SystemClock.elapsedRealtime())
                    } else {
                        checkNotNull(standard).set(field.ordinal, target)
                    }
                } catch (_: SecurityException) {
                    "车机拒绝控制权限"
                } catch (_: Exception) {
                    "空调控制失败，请检查车机状态"
                } catch (_: LinkageError) {
                    "空调服务不可用"
                }
                if (message != null && live) {
                    if (virtual != null && virtual.denied and field.bit != 0) {
                        mask = mask and field.bit.inv()
                        publish()
                    }
                    // 失败分两条上报：先目标值，后说明；native 只对仍在等待该项该目标值时回退。
                    Native.publishInt(Channel.HVAC, HvacKey.ERROR_TARGET + field.ordinal, target)
                    Native.publishText(Channel.HVAC, HvacKey.ERROR_MESSAGE, message)
                }
            }
            return true
        }
    }
}

/** 仅当系统提供 android.car 且已授权时加载。区域取自车机配置，不向所有区域广播写入。 */
private class HvacReader(context: Context) {
    private val changes = CarProperties(context)
    private val ids = intArrayOf(Id.HVAC_TEMPERATURE_SET, Id.HVAC_TEMPERATURE_SET, Id.HVAC_FAN_SPEED,
        Id.HVAC_DEFROSTER, Id.HVAC_DEFROSTER, Id.HVAC_AC_ON, Id.HVAC_POWER_ON, Id.HVAC_RECIRC_ON)
    // 首排左/右座位位掩码为 1/4，前后风窗为 1/2。其他开关只操作驾驶员所在分区。
    private val masks = intArrayOf(1, 4, 1, 1, 2, 1, 1, 1)
    fun subscribe(sink: CarPropertySink) = changes.subscribe(ids.toSet(), sink)

    private fun area(index: Int, cfg: CarPropertyConfig<*>): Int? {
        val mask = masks[index]
        return cfg.areaIds.singleOrNull { if (index == 3 || index == 4) it == mask else it and mask != 0 }
    }

    private fun decode(index: Int, v: Any?): Int =
        when (v) {
            is Float -> if (index < 2 && v.isFinite() && v in 0f..60f && abs(v * 2 - (v * 2).roundToInt()) < 0.01f) (v * 2).roundToInt() else -1
            is Int -> if (index == 2 && v >= 0) v else -1
            is Boolean -> if (index < 3) -1 else if (v) 1 else 0
            else -> -1
        }

    fun update(values: IntArray, steps: IntArray, previous: Int, id: Int, area: Int, raw: Any?): Int {
        var mask = previous
        val cfg = changes.config[id]
        for (i in ids.indices) {
            if (ids[i] != id) continue
            if (area != 0 && (cfg == null || area(i, cfg) != area)) continue
            mask = mask and (1 shl i).inv()
            steps[i] = 1
            values[i] = if (area == 0) -1 else decode(i, raw)
            if (values[i] >= 0 && cfg?.access == CarPropertyConfig.VEHICLE_PROPERTY_ACCESS_READ_WRITE) {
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
        val manager = changes.manager ?: return "车辆未连接"
        val cfg = changes.config[id] ?: return "车机未提供该属性"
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

    fun close() = changes.release()
}
