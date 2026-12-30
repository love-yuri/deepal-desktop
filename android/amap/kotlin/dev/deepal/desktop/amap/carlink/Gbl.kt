package dev.deepal.desktop.amap.carlink

import java.lang.reflect.Method

/**
 * 高德车机版 GBL 引擎层（com.autonavi.gbl.**）的反射封装。引擎类随 CarUI 的两个 dex 原样带入，
 * 没有编译期jar，这里只按名字访问；名字全部来自 CarUI 的 CarLink 实现，版本变化时集中改这里。
 */
internal object Gbl {
    private const val kPrefix = "com.autonavi.gbl." // 引擎类的包前缀

    /** 引擎里的类。 */
    fun type(name: String): Class<*> = Class.forName(kPrefix + name)

    /** 引擎里带公开无参构造的模型类。 */
    fun create(name: String): Any = type(name).getDeclaredConstructor().newInstance()

    /** 读公开字段；对象为空或字段不存在时返回空。 */
    fun field(obj: Any?, name: String): Any? {
        val owner = obj ?: return null
        return runCatching { owner.javaClass.getField(name).get(owner) }.getOrNull()
    }

    /** 写公开字段。 */
    fun assign(obj: Any, name: String, value: Any?) {
        obj.javaClass.getField(name).set(obj, value)
    }

    /** 调公开方法。@param types 参数类型，@param args 实参 */
    fun call(obj: Any, name: String, vararg params: Pair<Class<*>, Any?>): Any? {
        val method: Method = obj.javaClass.getMethod(name, *params.map { it.first }.toTypedArray())
        return method.invoke(obj, *params.map { it.second }.toTypedArray())
    }

    /** 调公开静态方法。 */
    fun staticCall(type: Class<*>, name: String, vararg params: Pair<Class<*>, Any?>): Any? {
        val method: Method = type.getMethod(name, *params.map { it.first }.toTypedArray())
        return method.invoke(null, *params.map { it.second }.toTypedArray())
    }

    /** 整数字段转 Int；为空或不是数字时返回默认值。 */
    fun integer(value: Any?, default: Int = -1): Int = when (value) {
        is Number -> value.toInt()
        else -> default
    }

    /** 长整数字段转 Long。 */
    fun long(value: Any?, default: Long = -1L): Long = when (value) {
        is Number -> value.toLong()
        else -> default
    }

    /** 文本字段转 String；为空时返回空串。 */
    fun text(value: Any?): String = value as? String ?: ""

    /** 坐标字段转 Double：引擎里既有 double 也有字符串形式的坐标。 */
    fun decimal(value: Any?): Double = when (value) {
        is Number -> value.toDouble()
        is String -> value.toDoubleOrNull() ?: Double.NaN
        else -> Double.NaN
    }
}
