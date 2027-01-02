package dev.deepal.desktop.amap

import com.autonavi.jni.ae.route.route.CalcRouteResult
import com.autonavi.jni.ae.route.route.Route
import com.autonavi.jni.eyrie.amap.tbt.NaviManager

/** 与本次引导事件一起核对，不能把缺失值、浮点数或溢出的 ID 截断为另一条路线。 */
internal class GuideProgress(
    id: Any?,
    total: Any?,
    remaining: Any?,
    time: Any?,
    focus: Any?,
    curSeg: Any? = null,
    segmentRemain: Any? = null,
    lights: Any? = null,
    driveTime: Any? = null,
    driven: Any? = null,
    maneuver: Any? = null,
) {
    val pathId = pathId(id)
    val metres = integer(total)
    val remainingMetres = integer(remaining)
    val remainingSeconds = integer(time)
    val segmentIndex = optionalInteger(curSeg)?.takeIf { it >= 0 }
    val segmentRemainMetres = optionalInteger(segmentRemain)?.takeIf { it in 0..metres }
    val remainLightCount = optionalInteger(lights)?.takeIf { it >= 0 }
    val driveSeconds = optionalInteger(driveTime)?.takeIf { it >= 0 }
    val drivenMetres = optionalInteger(driven)?.takeIf { it >= 0 }
    val maneuverId = optionalInteger(maneuver)?.takeIf { it >= 0 }

    init {
        check(pathId != 0L && metres > 0 && remainingMetres in 0..metres && remainingSeconds >= 0) { "引导进度无效" }
        if (focus != null && focus.toString() != "null") {
            val selected = focus.toString().toLongOrNull()?.let { it and 0xffffffffL }
            check(selected == pathId) { "等待选线与引导一致" }
        }
    }

    // 高德路线编号为 32 位无符号整数，JS 可能以大于 Int.MAX_VALUE 的正数传来。
    private fun pathId(value: Any?): Long {
        val raw = checkNotNull(value?.toString()?.toLongOrNull()) { "路线编号无效" }
        check(raw in 1L..0xffffffffL) { "路线编号无效" }
        return raw
    }

    private fun integer(value: Any?) = checkNotNull(value?.toString()?.toIntOrNull()) { "引导字段无效" }

    // 高德扩展字段缺失、为 null 或不符合目标范围时按未提供处理，不参与主路线选择。
    private fun optionalInteger(value: Any?): Int? {
        if (value == null) return null
        val text = value.toString()
        if (text == "null") return null
        return text.toIntOrNull()
    }
}

/** 高德回调给出的当前引导路线。只保存本进程的数值副本，原始道路与转向枚举保留高德语义。 */
internal class GuideRoute(
    val pathId: Long,
    val metres: Int,
    val segments: List<Segment>,
    val seconds: Int = 0,
    val strategy: Int = 0,
    val naviId: String = "",
    val isOnline: Boolean = false,
    val isHolidayFree: Boolean = false,
    val isTruckPath: Boolean = false,
    val lightCount: Int = 0,
    val start: Point? = null,
    val end: Point? = null,
    val trafficLights: List<Point> = emptyList(),
    val cityCodes: IntArray = IntArray(0),
) {
    class Point(val lon: Double, val lat: Double)

    class Segment(
        val metres: Int,
        val action: Int,
        val assist: Int,
        val links: List<Link>,
        val seconds: Int = 0,
        val lightCount: Int = 0,
        val tollCost: Int = 0,
        val tollPathName: String = "",
        val rightPassArea: Boolean = false,
    )

    class Link(
        val topologyId: Long,
        val metres: Int,
        val roadClass: Int,
        val type: Int,
        val lonLat: DoubleArray,
        val roadName: String = "",
        val formWay: Int = 0,
        val cityCode: Int = 0,
        val urId: Int = 0,
        val tileId: Long = 0,
        val ownership: Int = 0,
        val isToll: Boolean = false,
        val hasLights: Boolean = false,
        val isRestricting: Boolean = false,
        val trafficSpeed: Int = 0,
        val trafficTime: Int = 0,
        val trafficStatus: Int = 0,
    )

    companion object {
        /** 与高德 RealNaviEventManager 共用路线池，只请求引导回调指向的那条，不取推荐路线兜底。 */
        fun read(progress: GuideProgress): GuideRoute {
            val manager = NaviManager.getInstance()
            val pointer = manager.createPathResult(intArrayOf(progress.pathId.toInt()))
            check(pointer != 0L) { "路线结果不可用" }
            try {
                val result = CalcRouteResult().apply { setPtr(pointer) }
                check(result.pathCount == 1) { "路线已失效" }
                val route = checkNotNull(result.getRoute(0)) { "无法读取主路线" }
                check((route.pathId and 0xffffffffL) == progress.pathId) { "主路线编号不一致" }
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
                    val status = safe(null) { link.linkTrafficStatus }
                    Link(
                        topologyId = link.topoId64,
                        metres = link.length,
                        roadClass = link.linkRoadClass,
                        type = link.linkType,
                        lonLat = points.copyOf(),
                        roadName = safe("") { link.linkRoadName ?: "" },
                        formWay = safe(0) { link.linkFormWay.ordinal },
                        cityCode = safe(0) { link.linkCityCode },
                        urId = safe(0) { link.linkUrID },
                        tileId = safe(0L) { link.tileId.toLong() },
                        ownership = safe(0) { link.linkOwnership },
                        isToll = safe(false) { link.isToll },
                        hasLights = safe(false) { link.haveTrafficLights() },
                        isRestricting = safe(false) { link.isRestricting() },
                        trafficSpeed = safe(0) { status?.speed ?: 0 },
                        trafficTime = safe(0) { status?.passTime ?: 0 },
                        trafficStatus = safe(0) { status?.status ?: 0 },
                    )
                }
                Segment(
                    metres = segment.segLength,
                    action = segment.mainAction,
                    assist = segment.assistAction,
                    links = links,
                    seconds = safe(0) { segment.segTime },
                    lightCount = safe(0) { segment.trafficLightNum },
                    tollCost = safe(0) { segment.segTollCost },
                    tollPathName = safe("") { segment.segTollPathName ?: "" },
                    rightPassArea = safe(false) { segment.isRightPassArea },
                )
            }
            return GuideRoute(
                pathId = route.pathId and 0xffffffffL,
                metres = route.routeLength,
                segments = segments,
                seconds = safe(0) { route.routeTime },
                strategy = safe(0) { route.routeStrategy },
                naviId = safe("") { route.naviID ?: "" },
                isOnline = safe(false) { route.isOnline },
                isHolidayFree = safe(false) { route.isHolidayFree },
                isTruckPath = safe(false) { route.isTruckPath },
                lightCount = safe(0) { route.trafficLightNum },
                start = safe(null) { route.startPoint?.let { Point(it.longitude, it.latitude) } },
                end = safe(null) { route.endPoint?.let { Point(it.longitude, it.latitude) } },
                trafficLights = safe(emptyList()) {
                    route.allTrafficLight?.mapNotNull { it?.let { Point(it.longitude, it.latitude) } } ?: emptyList()
                },
                cityCodes = safe(IntArray(0)) { route.cityAdcodeList ?: IntArray(0) },
            )
        }

        private inline fun <T> safe(default: T, block: () -> T): T =
            runCatching(block).getOrDefault(default)
    }
}
