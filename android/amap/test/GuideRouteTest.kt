package dev.deepal.desktop.amap

import com.autonavi.jni.ae.route.route.Route
import com.autonavi.jni.ae.route.route.RouteLink
import com.autonavi.jni.ae.route.route.RouteSegment

// 仅用于 JVM 测试。以编译桩代替 JNI 句柄，不要求设备或地图服务。
private class Link(private val id: Long, private val points: DoubleArray) : RouteLink() {
    override fun getTopoId64() = id
    override fun getLength() = 100
    override fun getLinkRoadClass() = 4
    override fun getLinkType() = 0
    override fun getLinkCoor() = points.copyOf()
}

private class Segment(private val links: List<Link?>) : RouteSegment() {
    override fun getMainAction() = 2
    override fun getAssistAction() = 1
    override fun getSegLength() = links.size * 100
    override fun getLinkCount() = links.size
    override fun getLink(index: Int) = links[index]
}

private class Path(private val segments: List<Segment?>) : Route() {
    override fun getPathId() = 37L
    override fun getRouteLength() = 300
    override fun getSegmentCount() = segments.size
    override fun getSegment(index: Int) = segments[index]
}

fun main() {
    check(GuideProgress("37", 300, 0, 0, 37).remainingMetres == 0)
    check(GuideProgress(37, 300, 100, 5, null).remainingSeconds == 5)
    for (id in listOf(null, "abc", 0, 1.7, -1, 4294967333L)) {
        check(runCatching { GuideProgress(id, 300, 200, 10, null) }.isFailure)
    }
    check(runCatching { GuideProgress(37, 300, 200, 10, 38) }.isFailure)
    check(runCatching { GuideProgress(37, 300, 301, 10, 37) }.isFailure)
    check(runCatching { GuideProgress(37, 300, 200, -1, 37) }.isFailure)
    val points = doubleArrayOf(119.1, 31.0, 119.2, 31.0)
    val a = Link(Long.MAX_VALUE, points)
    val b = Link(2, doubleArrayOf(119.2, 31.0, 119.3, 31.0))
    val c = Link(3, doubleArrayOf(119.3, 31.0, 119.4, 31.0))
    val original = Path(listOf(Segment(listOf(a, b)), Segment(listOf(c))))
    val route = GuideRoute.copyOf(original)
    points.fill(0.0)
    check(route.pathId == 37L && route.metres == 300)
    check(route.segments.map { it.metres } == listOf(200, 100))
    check(route.segments.all { it.action == 2 && it.assist == 1 })
    val links = route.segments.flatMap { it.links }
    check(links.map { it.topologyId } == listOf(Long.MAX_VALUE, 2L, 3L))
    check(links.first().lonLat[0] == 119.1)
    check(links.all { it.metres == 100 && it.roadClass == 4 && it.type == 0 })

    fun reject(vararg segments: Segment?) {
        check(runCatching { GuideRoute.copyOf(Path(segments.toList())) }.exceptionOrNull() is IllegalStateException)
    }
    reject()
    reject(null)
    reject(Segment(emptyList()))
    reject(Segment(listOf(b, null)))
    reject(Segment(listOf(b, a)))
    for (invalid in listOf(doubleArrayOf(12.0, 45.0, 65.0), doubleArrayOf(Double.NaN, 2.0, 1.0, 3.0),
                           doubleArrayOf(1.0, 91.0, 2.0, 3.0), doubleArrayOf(181.0, 2.0, 2.0, 3.0))) {
        reject(Segment(listOf(b, Link(7, invalid))))
    }
    println("GuideRoute OK")
}
