package dev.deepal.desktop.hvac

/** C518 的配置仅说明属性支持读写，应用是否获准由每次 setValue 的结果决定。 */
internal class L06Climate(private val port: Port) {
    data class Limits(val min: Number?, val max: Number?) {
        fun allows(value: Number): Boolean =
            (min == null || value.toDouble() >= min.toDouble()) &&
                (max == null || value.toDouble() <= max.toDouble())
    }

    interface Port {
        fun connected(now: Long): Boolean
        fun config(field: L06Hvac): Map<Int, Limits>
        fun write(field: L06Hvac, value: Number): Int
    }

    private val configs = mutableMapOf<Int, Map<Int, Limits>>()
    private var refresh = 0L
    var denied = 0
        private set

    /** 区域独立更新；错误回调若没有区域，只清空该属性的相关区域。 */
    fun update(values: IntArray, id: Int, area: Int?, value: Any?) {
        for (field in L06Hvac.entries) {
            if (field.id == id && (area == null || field.area == area)) {
                values[field.ordinal] = field.decode(value)
            }
        }
    }

    /** 根据已收到的真实值计算可调项。配置只在有事件时按需刷新。 */
    fun writable(now: Long, values: IntArray): Int {
        if (now >= refresh) {
            configs.clear()
            refresh = now + 30_000
        }
        var mask = 0
        for (field in L06Hvac.entries) {
            val old = values[field.ordinal]
            if (old < 0 || denied and field.bit != 0) continue
            val areas = configs.getOrPut(field.id) { runCatching { port.config(field) }.getOrDefault(emptyMap()) }
            val limits = areas[field.area] ?: continue
            val adjustable = if (field.temperature || field == L06Hvac.FAN) {
                field.target(old, -1)?.let(limits::allows) == true || field.target(old, 1)?.let(limits::allows) == true
            } else field.target(old, 0)?.let(limits::allows) == true
            if (adjustable) mask = mask or field.bit
        }
        return mask
    }

    /** 按界面目标值写一次；不等待读回，结果由属性回调确认。 */
    fun set(field: L06Hvac, target: Int, now: Long): String? {
        if (denied and field.bit != 0) return "车机拒绝该项控制权限"
        if (!port.connected(now)) return "车辆未连接，未发送指令"
        val areas = port.config(field)
        configs[field.id] = areas
        val limits = areas[field.area] ?: return "该区域不可调节"
        val value = field.writeValue(target) ?: return "目标值超出可调范围"
        if (!limits.allows(value)) return "已到调节范围边界"
        val status = try {
            port.write(field, value)
        } catch (_: SecurityException) {
            denied = denied or field.bit
            return "车机拒绝该项控制权限"
        } catch (e: IllegalStateException) {
            // 原厂 VirtualCarPropertyManager 也会从异常消息的前四位取 StatusCode。
            val code = e.message?.take(4)?.toIntOrNull()
            if (code == null || code !in -299..-200) throw e
            code
        }
        if (status == -203) {
            denied = denied or field.bit
            return "车机拒绝该项控制权限（-203）"
        }
        if (status != 0) return "车机未接受调节（$status）"
        return null
    }
}
