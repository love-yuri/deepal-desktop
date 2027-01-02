package dev.deepal.desktop.vehicle

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import dev.deepal.desktop.Native
import dev.deepal.desktop.core.Channel
import dev.deepal.desktop.core.DriveAssistKey
import dev.deepal.desktop.core.Task
import dev.deepal.desktop.core.VehicleKey
import dev.deepal.desktop.core.Workers
import kotlin.math.roundToInt

private const val TAG = "VehicleService"
private const val kEnergy = "android.car.permission.CAR_ENERGY"
private const val kCarSpeedPermission = "android.car.permission.CAR_SPEED"
private const val kPermissionRequest = 101
private const val kPeriodMs = 1_000L // 车外温度与聚合服务连接检查
private const val kClusterSpeedInvalid = 65535 // 无效信号，不能用来确认收到真实的零车速
private const val kClusterSpeedMax = 360 // 原厂显示上限
private val kKnownGears = setOf(4, 2, 1, 8) // VehicleGear 的 P、R、N、D

/** 车外温度在 JNI 里的未知值，与 native 的约定一致。 */
internal const val kOutsideUnknown = Int.MIN_VALUE

/** 有效车速按原厂规则截断取整，保留无效信号与真实静止的区别。 */
internal fun decodeClusterSpeed(raw: Int): Int {
    if (raw !in 0 until kClusterSpeedInvalid) return -1
    return (raw * 0.01f).toInt().coerceAtMost(kClusterSpeedMax)
}

/** Android Car 的非负数值属性；单位保持 Android Car 的定义。 */
private fun number(value: Any?): Float? = (value as? Number)?.toFloat()?.takeIf { it.isFinite() && it >= 0f }

/** 仅在 vehicle 线程修改读数。C518 不为同一字段订阅第二个来源。 */
private class Session(context: Context, library: Boolean) : CarPropertySink {
    private val car = if (library) CarProperties(context) else null
    private val virtual = if (Build.MODEL == "C518" || !library) VirtualCarClient() else null
    private val polymeric = if (Build.MODEL == "C518") PolymericClient() else null
    private val reading = Reading()
    private val published = Reading()
    private var carLevel: Float? = null
    private var carCapacity: Float? = null
    private var carNominal: Float? = null
    private var residualDeciKwh: Int? = null
    private var socPermille: Int? = null
    @Volatile var navigationEnergy: ArrivalEnergy? = null
        private set
    private val assistSeen = hashMapOf<Int, Any?>()
    private var lastSpeed: Int? = null
    private var currentGear = -1
    private var highBeam = -1
    private var autoHold = -1 // 仅仪表绿灯表示正在自动驻车
    private var turnLeft = -1 // 顶栏转向灯：-1 未知，0 关闭，1 点亮
    private var turnRight = -1
    private val belts = ClusterBelts()
    private var charging = -1
    private var discharging = -1
    private var brakeSwitch: Int? = null
    private var brakeControl: Int? = null
    private var publishedBrake = -1
    private var accLight: Int? = null // 仪表 ACC 指示灯原值，null 未知
    private var iaccLight: Int? = null // 仪表 IACC 指示灯原值
    private var ncaLight: Int? = null // 仪表 NCA 指示灯原值
    private var publishedHighBeam = -1
    private var publishedAutoHold = -1
    private var publishedTurnLeft = -1
    private var publishedTurnRight = -1
    private var publishedBelts = -1
    private var publishedCharging = -1
    private var publishedDischarging = -1
    private var publishedSmartMode = -1
    private var publishedSmartTone = 0
    private val clusterSpeeds = ClusterSpeeds()
    private var publishedLimit = -1
    private var publishedCruise = -1
    private var poll: Task? = null
    @Volatile var started = true

    private val listener = VirtualCarListener(
        { events ->
            if (started) Workers.run {
                if (!started) return@run
                for (event in events) reading.apply(event)
                publishEvents()
            }
        },
        { code, id ->
            Log.w(TAG, "原厂属性回调出错 code=$code id=$id")
            if (started) Workers.run {
                reading.apply(VirtualEvent(id, 0, null))
                publishEvents()
            }
        }
    )

    private val polymericListener = PolymericListener { alias, value ->
        if (started) Workers.run {
            if (!started) return@run
            reading.applyChargeAlias(alias, value)
            publishPeriodic()
        }
    }

    fun begin() {
        if (!started) return
        virtual?.let { client ->
            runCatching {
                client.register(VirtualCarClient.vehicleIds, listener) {
                    if (started) Workers.run {
                        for (id in VirtualCarClient.vehicleIds) reading.apply(VirtualEvent(id, 0, null))
                        publishEvents()
                    }
                }
            }.onFailure { Log.w(TAG, "注册原厂车况回调失败", it) }
            // every 首次立即执行，不额外读取初值。
            if (started) poll = Workers.every(kPeriodMs, skipIfBusy = true) {
                if (started) {
                    val now = SystemClock.elapsedRealtime()
                    client.sample(now, reading)
                    polymeric?.ensure(now, polymericListener, reading)
                    publishPeriodic()
                }
            }
        }
        if (started) car?.subscribe(carIds(), this)
    }

    fun close() {
        started = false
        poll?.cancel()
        polymeric?.close()
        virtual?.unregister(VirtualCarClient.vehicleIds, listener)
        car?.release()
    }

    private fun publishPeriodic(force: Boolean = false) {
        if (!started) return
        if (force || reading.chargeKm != published.chargeKm) {
            published.chargeKm = reading.chargeKm
            Native.publishFloat(Channel.VEHICLE, VehicleKey.CHARGE_KM, reading.chargeKm ?: -1f)
        }
        if (force || reading.chargeConsumption != published.chargeConsumption) {
            published.chargeConsumption = reading.chargeConsumption
            updateNavigationEnergy()
            Native.publishFloat(Channel.VEHICLE, VehicleKey.CHARGE_CONSUMPTION, reading.chargeConsumption ?: -1000f)
        }
        if (force || reading.outside != published.outside) {
            published.outside = reading.outside
            Native.publishInt(Channel.VEHICLE, VehicleKey.OUTSIDE, reading.outside ?: kOutsideUnknown)
        }
    }

    private fun publishCluster(force: Boolean = false) {
        if (!started) return
        if (force || publishedLimit != clusterSpeeds.limitKph) {
            publishedLimit = clusterSpeeds.limitKph
            Native.publishInt(Channel.DRIVE_ASSIST, DriveAssistKey.SPEED_LIMIT_KPH, publishedLimit)
        }
        if (force || publishedCruise != clusterSpeeds.cruiseKph) {
            publishedCruise = clusterSpeeds.cruiseKph
            Native.publishInt(Channel.DRIVE_ASSIST, DriveAssistKey.CRUISE_KPH, publishedCruise)
        }
        val brake = when {
            brakeSwitch == 1 || brakeControl == 1 || brakeControl == 101 -> 1
            brakeSwitch == 0 || brakeControl == 0 -> 0
            else -> -1
        }
        if (force || brake != publishedBrake) {
            publishedBrake = brake
            Native.publishInt(Channel.VEHICLE, VehicleKey.BRAKE, brake)
        }
        if (force || highBeam != publishedHighBeam) {
            publishedHighBeam = highBeam
            Native.publishInt(Channel.VEHICLE, VehicleKey.HIGH_BEAM, highBeam)
        }
        if (force || autoHold != publishedAutoHold) {
            publishedAutoHold = autoHold
            Native.publishInt(Channel.VEHICLE, VehicleKey.AUTO_HOLD, autoHold)
        }
        if (force || turnLeft != publishedTurnLeft) {
            publishedTurnLeft = turnLeft
            Native.publishInt(Channel.VEHICLE, VehicleKey.TURN_LEFT, turnLeft)
        }
        if (force || turnRight != publishedTurnRight) {
            publishedTurnRight = turnRight
            Native.publishInt(Channel.VEHICLE, VehicleKey.TURN_RIGHT, turnRight)
        }
        val warnings = belts.warnings
        if (force || warnings != publishedBelts) {
            publishedBelts = warnings
            Native.publishInt(Channel.VEHICLE, VehicleKey.BELT_WARNINGS, warnings)
        }
        if (force || charging != publishedCharging) {
            publishedCharging = charging
            Native.publishInt(Channel.VEHICLE, VehicleKey.CHARGING, charging)
        }
        if (force || discharging != publishedDischarging) {
            publishedDischarging = discharging
            Native.publishInt(Channel.VEHICLE, VehicleKey.DISCHARGING, discharging)
        }
        val state = L06Signals.smartDrive(accLight, iaccLight, ncaLight)
        val mode = state?.first ?: -1
        val tone = state?.second ?: 0
        if (force || mode != publishedSmartMode) {
            publishedSmartMode = mode
            Native.publishInt(Channel.DRIVE_ASSIST, DriveAssistKey.SMART_MODE, mode)
        }
        if (force || tone != publishedSmartTone) {
            publishedSmartTone = tone
            Native.publishInt(Channel.DRIVE_ASSIST, DriveAssistKey.SMART_TONE, tone)
        }
    }

    private fun publishEvents(force: Boolean = false) {
        if (!started) return
        if (force || reading.soc != published.soc || reading.range != published.range) updateNavigationEnergy()
        if (force || reading.soc != published.soc) {
            published.soc = reading.soc
            Native.publishInt(Channel.VEHICLE, VehicleKey.BATTERY, reading.soc ?: -1)
        }
        if (force || reading.range != published.range) {
            published.range = reading.range
            Native.publishInt(Channel.VEHICLE, VehicleKey.RANGE_KM, reading.range ?: -1)
        }
        if (force || reading.gear != published.gear) {
            published.gear = reading.gear
            Native.publishInt(Channel.VEHICLE, VehicleKey.GEAR, reading.gear ?: -1)
        }
        if (force || reading.lamps != published.lamps) {
            published.lamps = reading.lamps
            Native.publishInt(Channel.VEHICLE, VehicleKey.LAMPS, reading.lamps ?: -1)
        }
    }

    /** 仅 C518 的 range 为表显纯电续航，不能用其他车型的综合续航折算电量。 */
    private fun updateNavigationEnergy() {
        if (Build.MODEL == "C518") {
            navigationEnergy = arrivalEnergy(reading.soc, reading.range, reading.chargeConsumption, residualDeciKwh, socPermille)
        }
    }

    fun republish() {
        if (!started) return
        publishEvents(true)
        publishPeriodic(true)
        publishCluster(true)
        Native.publishInt(Channel.VEHICLE, VehicleKey.SPEED, lastSpeed ?: -1)
        Native.publishInt(Channel.VEHICLE, VehicleKey.CURRENT_GEAR, currentGear)
        for ((id, value) in assistSeen) publishAssist(id, value)
    }

    fun permissionsChanged() {
        if (started) car?.subscribeMissing()
    }

    // CarPropertySink 的回调在 CarService 指定的线程执行，转交到 vehicle 线程与其他更新串行。
    override fun changed(id: Int, area: Int, value: Any?) {
        if (started) Workers.run { onCar(id, area, value) }
    }

    override fun unavailable(id: Int, area: Int) {
        changed(id, area, null)
    }

    /** 处理一个 Android Car 属性事件：按编号分发，不认识的属性只记录原值。 */
    private fun onCar(id: Int, area: Int, value: Any?) {
        if (!started) return
        when (id) {
            VehicleIds.BMS_RESIDUAL_ENERGY, VehicleIds.BMS_SOC_INFO -> if (area == 0) {
                if (id == VehicleIds.BMS_SOC_INFO) socPermille = value as? Int else residualDeciKwh = value as? Int
                updateNavigationEnergy()
            }
            VehicleIds.CLUSTER_SPEED -> {
                val raw = value as? Int
                reportSpeed(raw?.let(::decodeClusterSpeed) ?: -1, raw)
            }
            VehicleIds.GEAR_SELECTION -> {
                reading.gear = (value as? Number)?.toInt()?.takeIf { it in kKnownGears }
                publishEvents()
            }
            VehicleIds.CURRENT_GEAR -> {
                // 实际挡位的位值含义没有在实车核对，只记录原值。
                val gear = (value as? Number)?.toInt() ?: -1
                if (currentGear == gear) return
                currentGear = gear
                Log.i(TAG, "CURRENT_GEAR 原值=$gear")
                Native.publishInt(Channel.VEHICLE, VehicleKey.CURRENT_GEAR, gear)
            }
            VehicleIds.RANGE_REMAINING -> {
                // 标准定义为综合续航，米。
                reading.range = number(value)?.let { (it / 1000f).roundToInt() }
                publishEvents()
            }
            VehicleIds.EV_BATTERY_LEVEL -> {
                carLevel = number(value)
                publishBattery()
            }
            VehicleIds.EV_CURRENT_BATTERY_CAPACITY -> {
                carCapacity = number(value)?.takeIf { it > 0f }
                publishBattery()
            }
            VehicleIds.INFO_EV_BATTERY_CAPACITY -> {
                carNominal = number(value)
                publishBattery()
            }
            VehicleIds.HEADLIGHTS_STATE -> {
                reading.lamps = when ((value as? Number)?.toInt()) {
                    0 -> 0
                    1, 2 -> 1
                    else -> null
                }
                publishEvents()
            }
            VehicleIds.ENV_OUTSIDE_TEMPERATURE -> {
                reading.outside = (value as? Number)?.toFloat()
                    ?.takeIf { it.isFinite() && it in -80f..90f }?.roundToInt()
                publishPeriodic()
            }
            VehicleIds.DRV_FUNCTION_INFO -> if (area == 6 || area == 0 && value == null) {
                brakeSwitch = (value as? Number)?.toInt()
                publishCluster()
            }
            VehicleIds.DRIVE_COMMON_CTRL -> if (area == 2 || area == 0 && value == null) {
                brakeControl = (value as? Number)?.toInt()
                publishCluster()
            }
            VehicleIds.IVS_INFO_CHANNEL -> {
                clusterSpeeds.update(value as? ByteArray)
                Log.i(TAG, "IVS_INFO_CHANNEL 限速=${clusterSpeeds.limitKph} 巡航=${clusterSpeeds.cruiseKph}")
                publishCluster()
            }
            VehicleIds.CLUSTER_WARN_ICON_INFO -> onCluster(area, value)
            else -> assist(id, value)
        }
    }

    /** 仪表警告图标按区域独立更新，安全带和充放电不依赖挡位或电耗。 */
    private fun onCluster(area: Int, value: Any?) {
        when {
            value == null && area == 0 -> {
                // 属性整体不可用或服务断开时清除全部图标状态。
                highBeam = -1
                autoHold = -1
                turnLeft = -1
                turnRight = -1
                belts.reset()
                charging = -1
                discharging = -1
                accLight = null
                iaccLight = null
                ncaLight = null
                clusterSpeeds.icon(null)
            }
            area == VehicleIds.CLUSTER_SPEED_LIMIT -> {
                clusterSpeeds.icon(value as? Int)
                Log.i(TAG, "仪表限速图标=$value 限速=${clusterSpeeds.limitKph}")
            }
            area == VehicleIds.CLUSTER_HIGH_BEAM -> highBeam = L06Signals.indicator(value as? Int)
            area == VehicleIds.CLUSTER_AUTO_HOLD -> autoHold = L06Signals.autoHold(value as? Int, autoHold)
            area == VehicleIds.CLUSTER_TURN_LEFT -> turnLeft = L06Signals.turnSignal(value) ?: -1
            area == VehicleIds.CLUSTER_TURN_RIGHT -> turnRight = L06Signals.turnSignal(value) ?: -1
            area == VehicleIds.CLUSTER_DRIVER_BELT -> belts.driver(value as? Int)
            area == VehicleIds.CLUSTER_PASSENGER_BELT -> belts.passenger(value as? Int)
            area == VehicleIds.CLUSTER_REAR_BELT -> belts.rear(value as? Int)
            area == VehicleIds.CLUSTER_CHARGING -> charging = L06Signals.indicator(value as? Int)
            area == VehicleIds.CLUSTER_DISCHARGING -> discharging = L06Signals.indicator(value as? Int)
            area == VehicleIds.CLUSTER_ACC_LIGHT -> accLight = (value as? Number)?.toInt()
            area == VehicleIds.CLUSTER_IACC_LIGHT -> iaccLight = (value as? Number)?.toInt()
            area == VehicleIds.CLUSTER_NCA_LIGHT -> ncaLight = (value as? Number)?.toInt()
            else -> return
        }
        publishCluster()
    }

    /** 电量百分比：round(100 × 剩余 Wh ÷ 容量 Wh)，不是厂商表显 SOC；分母无效时不显示。 */
    private fun publishBattery() {
        val level = carLevel
        val capacity = carCapacity ?: carNominal
        reading.soc = if (level != null && capacity != null && capacity > 0f && level <= capacity) {
            (100 * level / capacity).roundToInt().coerceIn(0, 100)
        } else {
            null
        }
        publishEvents()
    }

    /** 智驾与巡航属性：含义待实车验证，只记录原值；值是整数时原样交给 native。 */
    private fun assist(id: Int, value: Any?) {
        if (assistSeen[id] == value) return
        assistSeen[id] = value
        Log.i("DriveAssist", "${VehicleIds.name(id)} id=$id 原值 ${value?.javaClass?.simpleName}:$value")
        publishAssist(id, value)
    }

    private fun publishAssist(id: Int, value: Any?) {
        val key = VehicleIds.driveAssist.indexOfFirst { it.second == id }
        if (key >= 0) Native.publishInt(Channel.DRIVE_ASSIST, key + 1, (value as? Number)?.toInt() ?: -1)
    }

    private fun reportSpeed(speed: Int, raw: Int?) {
        val last = lastSpeed
        if (speed == last) return
        if (speed < 0) {
            Log.w(TAG, "IP_CLUSTER_SPEED raw=$raw")
        } else if (last == null || last == -1) {
            Log.i(TAG, "IP_CLUSTER_SPEED onChangeEvent raw=$raw speed=$speed km/h")
        }
        lastSpeed = speed
        Native.publishInt(Channel.VEHICLE, VehicleKey.SPEED, speed)
    }

    /** 需要订阅的 Android Car 属性：仪表车速、仪表图标、实际挡位和智驾；其他车型订阅标准车况。 */
    private fun carIds(): Set<Int> = buildSet {
        add(VehicleIds.CLUSTER_SPEED)
        add(VehicleIds.CLUSTER_WARN_ICON_INFO)
        if (Build.MODEL == "C518") {
            add(VehicleIds.IVS_INFO_CHANNEL)
            add(VehicleIds.DRV_FUNCTION_INFO)
            add(VehicleIds.DRIVE_COMMON_CTRL)
            add(VehicleIds.BMS_RESIDUAL_ENERGY)
            add(VehicleIds.BMS_SOC_INFO)
        }
        add(VehicleIds.CURRENT_GEAR)
        if (virtual == null) {
            add(VehicleIds.GEAR_SELECTION)
            add(VehicleIds.RANGE_REMAINING)
            add(VehicleIds.EV_BATTERY_LEVEL)
            add(VehicleIds.EV_CURRENT_BATTERY_CAPACITY)
            add(VehicleIds.INFO_EV_BATTERY_CAPACITY)
            add(VehicleIds.HEADLIGHTS_STATE)
            add(VehicleIds.ENV_OUTSIDE_TEMPERATURE)
        }
        VehicleIds.driveAssist.forEach { add(it.second) }
    }
}

/** 车辆状态按变化字段上报。 */
internal object VehicleService {
    @Volatile private var session: Session? = null // 当前会话，只在主线程读写

    val navigationEnergy: ArrivalEnergy? get() = session?.navigationEnergy

    /** 启动订阅与采样，并申请能源与车速权限。 */
    fun start(activity: Activity) {
        stop()
        val context = activity.applicationContext
        val library = runCatching { Class.forName("android.car.Car") }.isSuccess
        // 没有车机运行库且并非目标车机时，不访问系统私有服务。
        if (!library && Build.MODEL != "C518" &&
            !activity.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) {
            publishUnavailable()
            return
        }
        if (library) {
            val needed = buildList {
                if (Build.MODEL != "C518" && activity.checkSelfPermission(kEnergy) != PackageManager.PERMISSION_GRANTED) add(kEnergy)
                if (activity.checkSelfPermission(kCarSpeedPermission) != PackageManager.PERMISSION_GRANTED) add(kCarSpeedPermission)
            }
            if (needed.isNotEmpty()) {
                // 桌面实例统一登记等待状态：权限页显示期间不启动托管界面，避免权限页被顶掉后残留全屏窗口挡住触摸。
                val desktop = activity as? dev.deepal.desktop.DesktopActivity
                if (desktop != null) {
                    desktop.requestRuntimePermissions(needed.toTypedArray(), kPermissionRequest)
                } else {
                    activity.requestPermissions(needed.toTypedArray(), kPermissionRequest)
                }
            }
        }
        val started = Session(context, library)
        session = started
        Workers.run { started.begin() }
    }

    /** native 侧就绪后重发当前状态，补上启动竞态期间丢掉的上报。 */
    fun republish() {
        val running = session ?: return
        Workers.run { running.republish() }
    }

    fun onPermissionsResult(requestCode: Int) {
        if (requestCode != kPermissionRequest) return
        val running = session ?: return
        Workers.run { running.permissionsChanged() }
    }

    /** 停止采样并清空状态；卡在车机调用上的任务不等待。 */
    fun stop() {
        val running = session ?: return
        session = null
        // 先让会话闭嘴，再复位为未知，保证未知值是最后一次上报。
        running.started = false
        publishUnavailable()
        Workers.run { running.close() }
    }

    /** 把全部车辆状态复位为未知。 */
    private fun publishUnavailable() {
        for (key in 1..VehicleIds.driveAssist.size) Native.publishInt(Channel.DRIVE_ASSIST, key, -1)
        Native.publishInt(Channel.DRIVE_ASSIST, DriveAssistKey.SMART_MODE, -1)
        Native.publishInt(Channel.DRIVE_ASSIST, DriveAssistKey.SMART_TONE, 0)
        Native.publishInt(Channel.DRIVE_ASSIST, DriveAssistKey.SPEED_LIMIT_KPH, -1)
        Native.publishInt(Channel.DRIVE_ASSIST, DriveAssistKey.CRUISE_KPH, -1)
        Native.publishInt(Channel.VEHICLE, VehicleKey.SPEED, -1)
        Native.publishInt(Channel.VEHICLE, VehicleKey.GEAR, -1)
        Native.publishInt(Channel.VEHICLE, VehicleKey.CURRENT_GEAR, -1)
        Native.publishInt(Channel.VEHICLE, VehicleKey.RANGE_KM, -1)
        Native.publishInt(Channel.VEHICLE, VehicleKey.BATTERY, -1)
        Native.publishFloat(Channel.VEHICLE, VehicleKey.CHARGE_KM, -1f)
        Native.publishFloat(Channel.VEHICLE, VehicleKey.CHARGE_CONSUMPTION, -1000f)
        Native.publishInt(Channel.VEHICLE, VehicleKey.LAMPS, -1)
        Native.publishInt(Channel.VEHICLE, VehicleKey.HIGH_BEAM, -1)
        Native.publishInt(Channel.VEHICLE, VehicleKey.AUTO_HOLD, -1)
        Native.publishInt(Channel.VEHICLE, VehicleKey.OUTSIDE, kOutsideUnknown)
        Native.publishInt(Channel.VEHICLE, VehicleKey.TURN_LEFT, -1)
        Native.publishInt(Channel.VEHICLE, VehicleKey.TURN_RIGHT, -1)
        Native.publishInt(Channel.VEHICLE, VehicleKey.BRAKE, -1)
        Native.publishInt(Channel.VEHICLE, VehicleKey.BELT_WARNINGS, -1)
        Native.publishInt(Channel.VEHICLE, VehicleKey.CHARGING, -1)
        Native.publishInt(Channel.VEHICLE, VehicleKey.DISCHARGING, -1)
    }
}
