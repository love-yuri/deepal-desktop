package dev.deepal.desktop.vehicle

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import dev.deepal.desktop.core.systemBinder

private const val TAG = "PolymericClient"

// 原厂聚合服务的服务名、接口描述符、事务号、能力码、事件号与方法号，取自桌面.apk 的
// com.tinnove.polymericservice 与 com.wt.vehiclecenter.common.api.ApiManager。
private const val kService = "polymeric_service"
private const val kServiceInterface = "com.tinnove.polymericservice.IPolymericService"
private const val kEventInterface = "com.tinnove.polymericservice.IPolymericEventListener"
private const val kTxCallMethod = 1
private const val kTxRegisterEvent = 3
private const val kTxUnregisterEvent = 4
private const val kEventOnEvent = 1
private const val kAbilityCode = 1101 // ApiManager.currentAbilityCode（VehicleSetting）
private const val kPostAbilityCode = 1108 // AbilityConstants.ABILITY_TIRE_JOURNEY_CARD
private const val kEventCode = 6001 // ApiManager 注册的推送事件号
private const val kSdkVersion = 1001
private const val kMethodRegisterAliases = 1039 // requestRegisterPostAliasList
private const val kMethodGetUniversalValue = 1044 // getUniversalValue
private const val kCodeSuccess = "000000"
private const val kParamAlias = "request_params_vs_alias"
private const val kParamValue = "request_params_value"
private const val kParamExtra = "request_params_extra"
private const val kResultAlias = "result_params_alias"
private const val kResultValue = "result_params_value"
private const val kAliasDistance = "vc_alias_reev_recharge_energy_elec_driving_distance"
private const val kAliasConsumption = "vc_alias_reev_recharge_energy_elec_average_power"
private const val kRetryMs = 5_000L

private class CallResult(val code: String?, val msg: String?, val data: Any?)

/** 把推送事件里的别名写成车辆读数；未知别名忽略。 */
internal fun Reading.applyChargeAlias(alias: String, value: Any?) {
    when (alias) {
        kAliasDistance -> chargeKm = L06Signals.chargeKm(value)
        kAliasConsumption -> chargeConsumption = L06Signals.chargeConsumption(value)
    }
}

/**
 * IPolymericEventListener 的回调入口。接口描述符与交易号取自原厂 AIDL 桩：
 * onEvent(int abilityCode, int methodCode, WTResultModel result)，数据为
 * {result_params_alias, result_params_value} 的 Map。回调在 Binder 线程执行，
 * 只解析事件并转交工作线程。
 */
internal class PolymericListener(private val changed: (String, Any?) -> Unit) : Binder() {
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != kEventOnEvent) return super.onTransact(code, data, reply, flags)
        return try {
            data.enforceInterface(kEventInterface)
            val abilityCode = data.readInt()
            val methodCode = data.readInt()
            if (data.readInt() == 0) return true
            val resultCode = data.readString()
            data.readString() // msg
            val resultData = data.readValue(PolymericListener::class.java.classLoader)
            if (abilityCode != kPostAbilityCode || methodCode != kEventCode || resultCode != kCodeSuccess) {
                return true
            }
            val map = resultData as? Map<*, *> ?: return true
            val alias = map[kResultAlias] as? String ?: return true
            changed(alias, map[kResultValue])
            true
        } catch (error: Exception) {
            Log.w(TAG, "解析聚合服务事件失败", error)
            true
        }
    }
}

/**
 * 原厂聚合服务（polymeric_service）的只读客户端。
 * 原厂桌面底部“补能后行驶”卡片通过 ApiManager 监听能力码 1108 的事件号 6001，
 * 并登记两个别名从事件的数据 Map 更新；这里使用同源事件、方法号和别名，
 * 只在首次连接或断线重连时读取一次初值，之后全部由事件回调驱动。
 */
internal class PolymericClient {
    private var service: IBinder? = null // 缓存的系统服务 Binder
    private var listener: Binder? = null // 已注册的事件回调，注销时复用同一对象
    private var bound = false // 当前 Binder 是否已注册事件监听并登记别名
    private var retryAt = 0L // 服务不可用时下次允许重试的时刻

    /**
     * 每秒检查连接状态；首次连接到服务时注册事件监听、登记别名并读一次初值。
     * 已连接时不做读取，后续数据由 [PolymericListener] 的事件回调推进。
     * @param now 当前时刻，用来判断退避
     * @param listener 事件回调 Binder
     * @param reading 读取初值写入的车辆状态
     * @return 当前是否已连接并完成事件监听登记
     */
    fun ensure(now: Long, listener: Binder, reading: Reading): Boolean {
        val binder = service(now)
        if (binder == null) {
            clear(reading)
            return false
        }
        if (bound) return true
        if (!bind(binder, listener, reading)) {
            clear(reading)
            drop()
            return false
        }
        return true
    }

    /** 会话结束时注销事件监听并清理缓存。 */
    fun close() {
        val binder = service
        val current = listener
        if (binder != null && current != null && binder.isBinderAlive) {
            eventTransact(binder, kTxUnregisterEvent, current)
        }
        service = null
        listener = null
        bound = false
        retryAt = 0L
    }

    /** 注册事件监听、登记别名，并同步读取一次初值；任一步失败都要求下次重试。 */
    private fun bind(binder: IBinder, listener: Binder, reading: Reading): Boolean {
        if (!eventTransact(binder, kTxRegisterEvent, listener)) return false
        val params = mapOf(
            kParamValue to kPostAbilityCode,
            kParamExtra to linkedSetOf(kAliasDistance, kAliasConsumption)
        )
        val registered = invoke(binder, kMethodRegisterAliases, params)
        if (registered == null) return false
        if (registered.code != kCodeSuccess) {
            Log.w(TAG, "登记自充电起别名失败 code=${registered.code} msg=${registered.msg}")
        }
        val distance = readAlias(binder, kAliasDistance)
        val consumption = readAlias(binder, kAliasConsumption)
        if (distance == null || consumption == null) return false
        if (distance.code != kCodeSuccess) {
            Log.w(TAG, "读取自充电起里程失败 code=${distance.code} msg=${distance.msg}")
        }
        if (consumption.code != kCodeSuccess) {
            Log.w(TAG, "读取自充电起电耗失败 code=${consumption.code} msg=${consumption.msg}")
        }
        reading.chargeKm = if (distance.code == kCodeSuccess) L06Signals.chargeKm(distance.data) else null
        reading.chargeConsumption = if (consumption.code == kCodeSuccess) L06Signals.chargeConsumption(consumption.data) else null
        Log.i(TAG, "自充电起初值 里程=${distance.data} 电耗=${consumption.data}")
        this.listener = listener
        bound = true
        return true
    }

    /** 读取一个通用信号别名；传输失败返回 null，服务返回错误码时仍返回结果便于区分。 */
    private fun readAlias(binder: IBinder, alias: String): CallResult? =
        invoke(binder, kMethodGetUniversalValue, mapOf(kParamAlias to alias))

    /** 注册或注销事件监听；这两个事务在服务端是单向调用，不读取回复。 */
    private fun eventTransact(binder: IBinder, transaction: Int, listener: Binder): Boolean {
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(kServiceInterface)
            data.writeInt(Process.myPid())
            data.writeInt(kPostAbilityCode)
            data.writeInt(kEventCode)
            data.writeStrongBinder(listener)
            return binder.transact(transaction, data, null, IBinder.FLAG_ONEWAY)
        } catch (error: Exception) {
            Log.w(TAG, "事件事务 $transaction 失败", error)
            return false
        } finally {
            data.recycle()
        }
    }

    /** 发起 IPolymericService.callMethod(WTRequestModel)；返回结果或 null。 */
    private fun invoke(binder: IBinder, method: Int, params: Map<String, Any?>): CallResult? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(kServiceInterface)
            data.writeInt(1) // 非空 WTRequestModel
            data.writeInt(kAbilityCode)
            data.writeInt(method)
            data.writeMap(params)
            data.writeInt(kSdkVersion)
            if (!binder.transact(kTxCallMethod, data, reply, 0)) {
                throw RemoteException("polymeric refused $method")
            }
            reply.readException()
            if (reply.readInt() == 0) return null
            val code = reply.readString()
            val msg = reply.readString()
            val value = reply.readValue(PolymericClient::class.java.classLoader)
            return CallResult(code, msg, value)
        } catch (error: Exception) {
            Log.w(TAG, "调用 method=$method 失败", error)
            return null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** 取得服务 Binder；不存在、已断开或处于退避期时返回空。 */
    private fun service(now: Long): IBinder? {
        service?.let { cached ->
            if (cached.isBinderAlive) return cached
            service = null
            listener = null
            bound = false
        }
        if (now < retryAt) return null
        val binder = systemBinder(kService)
        if (binder == null) {
            retryAt = now + kRetryMs
            return null
        }
        service = binder
        return binder
    }

    private fun clear(reading: Reading) {
        reading.chargeKm = null
        reading.chargeConsumption = null
    }

    /** 服务进程已经变化，丢弃缓存的 Binder，稍后重新取服务。 */
    private fun drop() {
        service = null
        listener = null
        bound = false
        retryAt = SystemClock.elapsedRealtime() + kRetryMs
    }
}
