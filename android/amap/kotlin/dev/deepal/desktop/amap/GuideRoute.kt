package dev.deepal.desktop.amap

import com.autonavi.jni.ae.route.route.CalcRouteResult
import com.autonavi.jni.ae.route.route.Route
import com.autonavi.jni.eyrie.amap.tbt.NaviManager

/** 与本次引导事件一起核对，不能把缺失值、浮点数或溢出的 ID 截断为另一条路线。 */
internal class GuideProgress(id: Any?, total: Any?, remaining: Any?, time: Any?, focus: Any?) {
    val pathId = integer(id)
    val metres = integer(total)
    val remainingMetres = integer(remaining)
    val remainingSeconds = integer(time)

    init {
        check(pathId > 0 && metres > 0 && remainingMetres in 0..metres && remainingSeconds >= 0) { "引导进度无效" }
        check(focus == null || integer(focus) == pathId) { "等待选线与引导一致" }
    }

    private fun integer(value: Any?) = checkNotNull(value?.toString()?.toIntOrNull()) { "引导字段无效" }
}

/** 高德回调给出的当前引导路线。只保存本进程的数值副本，原始道路与转向枚举保留高德语义。 */
internal class GuideRoute(val pathId: Long, val metres: Int, val segments: List<Segment>) {
    class Segment(val metres: Int, val action: Int, val assist: Int, val links: List<Link>)
    class Link(val topologyId: Long, val metres: Int, val roadClass: Int, val type: Int, val lonLat: DoubleArray)

    companion object {
        /** 与高德 RealNaviEventManager 共用路线池，只请求引导回调指向的那条，不取推荐路线兜底。 */
        fun read(progress: GuideProgress): GuideRoute {
            val manager = NaviManager.getInstance()
            val pointer = manager.createPathResult(intArrayOf(progress.pathId))
            check(pointer != 0L) { "路线结果不可用" }
            try {
                val result = CalcRouteResult().apply { setPtr(pointer) }
                check(result.pathCount == 1) { "路线已失效" }
                val route = checkNotNull(result.getRoute(0)) { "无法读取主路线" }
                check(route.pathId == progress.pathId.toLong()) { "主路线编号不一致" }
                check(route.routeLength == progress.metres) { "主路线里程不一致" }
                return copyOf(route)
            } finally {
                manager.releasePathResult(pointer)
            }
        }

        // Route / RouteSegment / RouteLink 都引用上层原生对象，绝不跨回调持有。
        fun copyOf(route: Route): GuideRoute {
            val count = route.segmentCount
            check(count in 1..4096 && route.routeLength > 0) { "无有效路段" }
            var linksLeft = 50000
            var pointsLeft = 500000
            val segments = List(count) { i ->
                val segment = checkNotNull(route.getSegment(i)) { "路段缺失" }
                val size = segment.linkCount
                check(size in 1..linksLeft && segment.segLength >= 0) { "道路数量或长度异常" }
                linksLeft -= size
                val links = List(size) { j ->
                    val link = checkNotNull(segment.getLink(j)) { "道路缺失" }
                    val points = checkNotNull(link.linkCoor) { "形状点缺失" }
                    check(points.size in 4..pointsLeft * 2 && points.size % 2 == 0 && link.length >= 0) {
                        "道路几何或长度异常"
                    }
                    pointsLeft -= points.size / 2
                    for (p in points.indices step 2) {
                        val lon = points[p]
                        val lat = points[p + 1]
                        check(lon in -180.0..180.0 && lat in -90.0..90.0 && (lon != 0.0 || lat != 0.0)) {
                            "道路坐标无效"
                        }
                    }
                    Link(link.topoId64, link.length, link.linkRoadClass, link.linkType, points)
                }
                Segment(segment.segLength, segment.mainAction, segment.assistAction, links)
            }
            return GuideRoute(route.pathId, route.routeLength, segments)
        }
    }
}
