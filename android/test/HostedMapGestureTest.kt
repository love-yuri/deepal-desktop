package dev.deepal.desktop

import dev.deepal.desktop.shell.HostedMapGesture

/** 只在 JVM 内模拟高德的地图接口。 */
class GestureTestMap(var max: Int = 22, var accepts: Boolean = true) {
    val writes = mutableListOf<Int>()

    fun getEngineID() = 7
    fun getAMapController() = this
    fun getMaxZoomLevel() = max
    fun setMapMaxLevel(id: Int, value: Float): Boolean {
        check(id == getEngineID())
        if (!accepts) return false
        max = value.toInt()
        writes += max
        return true
    }
}

fun main() {
    val gesture = HostedMapGesture()
    val map = GestureTestMap()
    gesture.begin(map)
    gesture.begin(map)
    check(gesture.active && map.writes == listOf(16))
    gesture.restore(map)
    check(!gesture.active && map.writes == listOf(16, 22))

    // 其他页面已经设置了自己的范围，首页退出时不能将它清掉。
    gesture.begin(map)
    map.max = 15
    gesture.restore(map)
    check(map.max == 15)
    for (other in listOf(map, GestureTestMap(16), GestureTestMap(0), GestureTestMap(accepts = false))) {
        gesture.begin(other)
        check(!gesture.active)
    }
    val replacement = GestureTestMap(20)
    gesture.begin(GestureTestMap())
    gesture.restore(replacement)
    check(!gesture.active && replacement.writes.isEmpty())
    gesture.begin(replacement)
    gesture.restore(replacement)
    check(replacement.writes == listOf(16, 20))
    gesture.begin(replacement)
    gesture.restore(null)
    check(!gesture.active)
    println("HostedMapGesture PASS")
}
