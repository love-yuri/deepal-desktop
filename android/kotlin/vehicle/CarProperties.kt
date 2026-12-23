package dev.deepal.desktop.vehicle

import android.car.Car
import android.car.hardware.CarPropertyConfig
import android.car.hardware.CarPropertyValue
import android.car.hardware.property.CarPropertyManager
import android.content.Context
import android.content.pm.PackageManager
import android.util.ArraySet
import android.util.Log
import dev.deepal.desktop.core.Workers
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

private const val TAG = "CarProperties"
private const val kEnergy = "android.car.permission.CAR_ENERGY"
private const val kPowertrain = "android.car.permission.CAR_POWERTRAIN"
private const val kEnvironment = "android.car.permission.CAR_EXTERIOR_ENVIRONMENT"

/** 共用监听器的接收端。回调在 CarService 指定的线程执行，实现方应尽快转交，不在回调里做耗时工作。 */
internal interface CarPropertySink {
    /**
     * 属性值变化，或订阅后送来的首个值。
     * @param value 属性值；状态不可用时为空
     */
    fun changed(id: Int, area: Int, value: Any?)

    /** 属性不可用、被拒绝读取或订阅出错。 */
    fun unavailable(id: Int, area: Int)
}

/**
 * 全部 Android Car 属性共用的一个监听器：onChangeEvent 按 propertyId 分发给 sink，onErrorEvent 报告不可用。
 * 订阅前先确认车机支持该属性并且有读取权限，不支持的属性直接跳过。
 * 编译期 SDK 桩的 CarPropertyManager 与车机运行库方法名不同，注册和注销都经反射调用运行时接口。
 */
internal class CarProperties(private val context: Context) {
    private var car: Car? = null
    var manager: CarPropertyManager? = null
        private set
    val config = mutableMapOf<Int, CarPropertyConfig<*>>()
    @Volatile private var listener: Any? = null
    @Volatile private var sink: CarPropertySink? = null
    private var wanted: Set<Int> = emptySet()
    private val registered = mutableSetOf<Int>()

    /** 仅在连接就绪或授权变化时订阅，断开由系统回调清空。 */
    fun subscribe(ids: Set<Int>, sink: CarPropertySink) {
        this.sink = sink
        wanted = ids
        runCatching {
            car = Car.createCar(context, null, Car.CAR_WAIT_TIMEOUT_DO_NOT_WAIT) { source, ready ->
                if (this.sink != null) Workers.run {
                    if (source !== car) return@run
                    if (ready) {
                        manager = source.getCarManager(Car.PROPERTY_SERVICE) as? CarPropertyManager
                        subscribeMissing()
                    } else {
                        listener = null
                        manager = null
                        config.clear()
                        for (id in registered) sink.unavailable(id, 0)
                        registered.clear()
                    }
                }
            }
        }.onFailure { Log.w(TAG, "无法连接 CarService", it) }
    }

    fun subscribeMissing() {
        val manager = manager ?: return
        val missing = ArraySet(wanted - registered)
        if (missing.isEmpty()) return
        val supported = runCatching { manager.getPropertyList(missing) }.getOrNull()
        supported?.associateByTo(config) { it.propertyId }
        for (id in missing) {
            if ((supported == null || id in config) && permitted(id)) subscribeOne(manager, id)
        }
    }

    fun release() {
        sink = null
        unregister()
        runCatching { car?.disconnect() }
        car = null
        manager = null
        config.clear()
        registered.clear()
    }

    /** 已知权限先检查，厂商属性直接订阅，不额外读取探测。 */
    private fun permitted(id: Int): Boolean {
        val permission = when (id) {
            VehicleIds.GEAR_SELECTION, VehicleIds.CURRENT_GEAR -> kPowertrain
            VehicleIds.RANGE_REMAINING, VehicleIds.EV_BATTERY_LEVEL, VehicleIds.EV_CURRENT_BATTERY_CAPACITY -> kEnergy
            VehicleIds.ENV_OUTSIDE_TEMPERATURE -> kEnvironment
            else -> return true
        }
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    /** 用运行时接口注册共用监听器。 */
    private fun subscribeOne(manager: CarPropertyManager, id: Int) {
        try {
            val type = Class.forName("android.car.hardware.property.CarPropertyManager\$CarPropertyEventListener")
            val proxy = listener ?: Proxy.newProxyInstance(
                type.classLoader ?: CarPropertyManager::class.java.classLoader, arrayOf(type), Handler()
            ).also { listener = it }
            val method = CarPropertyManager::class.java.getMethod(
                "registerListener", type, Int::class.javaPrimitiveType!!, Float::class.javaPrimitiveType!!
            )
            // 注册时可能同步收到首个事件。
            if (method.invoke(manager, proxy, id, CarPropertyManager.SENSOR_RATE_ONCHANGE) == true) {
                registered += id
                Log.i(TAG, "已订阅 ${VehicleIds.name(id)}")
                return
            }
            Log.w(TAG, "订阅 ${VehicleIds.name(id)} 被拒绝")
        } catch (e: SecurityException) {
            Log.w(TAG, "订阅 ${VehicleIds.name(id)} 无权限", e)
        } catch (e: Throwable) {
            Log.w(TAG, "订阅 ${VehicleIds.name(id)} 失败", e)
        }
    }

    /** 断开前取消监听；监听器对象随之作废。 */
    private fun unregister() {
        val proxy = listener ?: return
        listener = null
        runCatching {
            val manager = manager ?: return@runCatching
            val type = proxy.javaClass.interfaces.firstOrNull() ?: return@runCatching
            CarPropertyManager::class.java.getMethod("unregisterListener", type).invoke(manager, proxy)
        }
    }

    /** 共用监听器的分发：按属性编号转交，不在这里解释值的含义。 */
    private inner class Handler : InvocationHandler {
        override fun invoke(proxy: Any, method: java.lang.reflect.Method, args: Array<Any?>?): Any? {
            if (proxy !== listener && method.name.startsWith("on")) return null
            when (method.name) {
                "onChangeEvent" -> when (val first = args?.firstOrNull()) {
                    // 注册后送来的单个值
                    is CarPropertyValue<*> -> dispatch(first)
                    is List<*> -> first.filterIsInstance<CarPropertyValue<*>>().forEach(::dispatch)
                }
                "onErrorEvent" -> {
                    // 新接口是 (propId, areaId)，旧接口是一个 CarPropertyValue。
                    val id = args?.getOrNull(0)
                    if (id is Int && args.getOrNull(1) is Int) {
                        sink?.unavailable(id, args[1] as Int)
                    } else {
                        (id as? CarPropertyValue<*>)?.let { sink?.unavailable(it.propertyId, it.areaId) }
                    }
                }
                "equals" -> return proxy === args?.getOrNull(0)
                "hashCode" -> return System.identityHashCode(proxy)
                "toString" -> return "deepalCarPropertyListener"
            }
            return null
        }

        private fun dispatch(value: CarPropertyValue<*>) {
            if (value.status == CarPropertyValue.STATUS_AVAILABLE) {
                sink?.changed(value.propertyId, value.areaId, value.value)
            } else {
                sink?.unavailable(value.propertyId, value.areaId)
            }
        }
    }
}
