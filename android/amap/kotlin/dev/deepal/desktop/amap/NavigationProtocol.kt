package dev.deepal.desktop.amap

import java.io.ByteArrayOutputStream

/** 车端 SDMap 协议的极简 protobuf 编码器，字段号与高德导航的 Mainnavipathinfo/NaviInfoarr 等描述一致。 */
internal class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun bytes(): ByteArray = out.toByteArray()

    fun tag(field: Int, wire: Int) = varint(((field shl 3) or wire).toLong())

    fun varint(value: Long) {
        var v = value
        while ((v and 0x7fL.inv()) != 0L) {
            out.write(((v and 0x7f).toInt() or 0x80))
            v = v ushr 7
        }
        out.write((v and 0x7f).toInt())
    }

    fun int32(field: Int, value: Int) {
        if (value == 0) return
        tag(field, 0)
        varint(value.toLong())
    }

    fun uint32(field: Int, value: Int) {
        if (value == 0) return
        tag(field, 0)
        varint(value.toLong() and 0xffffffffL)
    }

    fun int64(field: Int, value: Long) {
        if (value == 0L) return
        tag(field, 0)
        varint(value)
    }

    fun uint64(field: Int, value: Long) = int64(field, value)

    fun bool(field: Int, value: Boolean) {
        if (!value) return
        tag(field, 0)
        out.write(1)
    }

    fun float(field: Int, value: Float) {
        if (value == 0f || value.isNaN()) return
        tag(field, 5)
        val bits = java.lang.Float.floatToRawIntBits(value)
        repeat(4) { out.write((bits ushr (it * 8)) and 0xff) }
    }

    fun double(field: Int, value: Double) {
        if (value == 0.0 || value.isNaN()) return
        tag(field, 1)
        val bits = java.lang.Double.doubleToRawLongBits(value)
        repeat(8) { out.write(((bits ushr (it * 8)) and 0xffL).toInt()) }
    }

    fun string(field: Int, value: String?) {
        if (value.isNullOrEmpty()) return
        bytes(field, value.toByteArray(Charsets.UTF_8))
    }

    fun message(field: Int, body: ByteArray) {
        if (body.isEmpty()) return
        tag(field, 2)
        varint(body.size.toLong())
        out.write(body)
    }

    fun bytes(field: Int, value: ByteArray) {
        tag(field, 2)
        varint(value.size.toLong())
        out.write(value)
    }

    fun int32Varint(field: Int, value: Int) {
        tag(field, 0)
        varint(value.toLong())
    }
}

internal class GuidePosition(
    val segmentIndex: Int,
    val linkIndex: Int,
    val segmentRemainMetres: Int,
    val linkRemainMetres: Int,
)

internal fun GuideRoute.locate(progress: GuideProgress): GuidePosition {
    require(segments.isNotEmpty())
    val remaining = progress.remainingMetres.coerceIn(0, metres)
    val driven = (metres - remaining).toLong()

    var segIndex = progress.segmentIndex?.takeIf { it in segments.indices }
    var segInto: Long
    if (segIndex != null) {
        val seg = segments[segIndex]
        val segRemain = progress.segmentRemainMetres?.coerceIn(0, seg.metres.coerceAtLeast(0))
        segInto = if (segRemain != null) {
            (seg.metres.toLong() - segRemain).coerceIn(0, seg.metres.coerceAtLeast(0).toLong())
        } else {
            val before = segments.subList(0, segIndex).sumOf { it.metres.coerceAtLeast(0).toLong() }
            (driven - before).coerceIn(0, seg.metres.coerceAtLeast(0).toLong())
        }
    } else {
        var acc = 0L
        var chosen = segments.lastIndex
        var into = 0L
        for ((i, seg) in segments.withIndex()) {
            val len = seg.metres.coerceAtLeast(0).toLong()
            if (driven < acc + len || i == segments.lastIndex) {
                chosen = i
                into = (driven - acc).coerceIn(0, len)
                break
            }
            acc += len
        }
        segIndex = chosen
        segInto = into
    }

    val seg = segments[segIndex]
    var linkIndex = 0
    var linkInto = 0L
    var acc = 0L
    for ((j, link) in seg.links.withIndex()) {
        val len = link.metres.coerceAtLeast(0).toLong()
        if (segInto < acc + len || j == seg.links.lastIndex) {
            linkIndex = j
            linkInto = (segInto - acc).coerceIn(0, len)
            break
        }
        acc += len
    }
    val link = seg.links[linkIndex]
    val segRemain = (seg.metres.toLong() - segInto).coerceIn(0, seg.metres.coerceAtLeast(0).toLong()).toInt()
    val linkRemain = (link.metres.toLong() - linkInto).coerceIn(0, link.metres.coerceAtLeast(0).toLong()).toInt()
    return GuidePosition(segIndex, linkIndex, segRemain, linkRemain)
}

internal class LocationMatchInfo(
    val pathId: Long,
    val segIndex: Int,
    val linkIndex: Int,
    val pointIndex: Int,
    val onGuideRoad: Boolean,
    val formWay: Int,
    val linkType: Int,
    val roadClass: Int,
    val linkId: Long,
    val linkScore: Int,
    val roadCourse: Float,
    val matchRouteType: Int,
    val requestRouteInfo: String,
    val locInfoChange: Boolean,
)

/** 与车端智驾域约定的 SDMap 报文编码。 */
internal object NavigationProtocol {
    // 高德 GBL 路线几何在路径报文里按百万分之三点六度的整数坐标存放。
    private const val kCoordScale = 3_600_000.0

    private fun fixed(value: Double): Int = Math.round(value * kCoordScale).toInt()

    private fun coord2d(w: ProtoWriter, field: Int, lon: Double, lat: Double) {
        if (lon == 0.0 && lat == 0.0) return
        w.message(field, ProtoWriter().apply {
            double(1, lon)
            double(2, lat)
        }.bytes())
    }

    private fun fixedCoord2d(w: ProtoWriter, field: Int, lon: Double, lat: Double) {
        if (lon == 0.0 && lat == 0.0) return
        w.message(field, ProtoWriter().apply {
            double(1, fixed(lon).toDouble())
            double(2, fixed(lat).toDouble())
        }.bytes())
    }

    private fun fixedCoord2dInt(w: ProtoWriter, field: Int, lon: Int, lat: Int) {
        w.message(field, ProtoWriter().apply {
            int32(1, lon)
            int32(2, lat)
        }.bytes())
    }

    private fun segmentPoints(segment: GuideRoute.Segment): List<Pair<Int, Int>> {
        val points = ArrayList<Pair<Int, Int>>()
        for ((index, link) in segment.links.withIndex()) {
            for (p in link.lonLat.indices step 2) {
                val point = fixed(link.lonLat[p]) to fixed(link.lonLat[p + 1])
                if (index > 0 && p == 0 && points.lastOrNull() == point) continue
                points.add(point)
            }
        }
        return points
    }

    private fun timeAndDist(w: ProtoWriter, field: Int, seconds: Int, metres: Int) {
        w.message(field, timeAndDistBody(seconds, metres))
    }

    private fun timeAndDistBody(seconds: Int, metres: Int): ByteArray = ProtoWriter().apply {
        int32(1, seconds.coerceAtLeast(0))
        int32(2, metres.coerceAtLeast(0))
    }.bytes()

    private fun estimateSeconds(route: GuideRoute, progress: GuideProgress, distance: Int): Int {
        val ratio = if (progress.remainingMetres > 0) {
            progress.remainingSeconds.toLong() * distance.coerceAtLeast(0) / progress.remainingMetres
        } else {
            0L
        }
        return ratio.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    private fun segmentTime(route: GuideRoute, segment: GuideRoute.Segment): Int {
        if (segment.seconds > 0) return segment.seconds
        if (route.seconds > 0 && route.metres > 0 && segment.metres > 0) {
            return (route.seconds.toLong() * segment.metres / route.metres).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        }
        return 0
    }

    private fun linkTime(route: GuideRoute, segment: GuideRoute.Segment, link: GuideRoute.Link): Int {
        if (link.trafficTime > 0) return link.trafficTime
        val segTime = segmentTime(route, segment)
        if (segTime > 0 && segment.metres > 0 && link.metres > 0) {
            return (segTime.toLong() * link.metres / segment.metres).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        }
        if (link.trafficSpeed > 0 && link.metres > 0) {
            return (link.metres * 36L / (link.trafficSpeed * 10L)).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        }
        return 0
    }

    private fun nextRoadName(route: GuideRoute, segmentIndex: Int): String {
        val next = route.segments.getOrNull(segmentIndex + 1)
        return next?.links?.firstOrNull()?.roadName?.takeIf { it.isNotEmpty() }
            ?: route.segments.getOrNull(segmentIndex)?.links?.lastOrNull()?.roadName
            ?: ""
    }

    private fun naviManeuverInfo(maneuverId: Int, segmentIndex: Int, linkIndex: Int): ByteArray = ProtoWriter().apply {
        int32(1, maneuverId)
        int32(2, segmentIndex)
        int32(3, linkIndex)
        bool(7, true)
    }.bytes()

    private fun crossInfo(
        route: GuideRoute,
        pathId: Long,
        segmentIndex: Int,
        distance: Int,
        seconds: Int,
        maneuverId: Int,
    ): ByteArray {
        val segment = route.segments[segmentIndex]
        return ProtoWriter().apply {
            int64(1, pathId)
            int32(2, segmentIndex)
            int32(3, segment.action)
            int32(4, segment.assist)
            int32(5, maneuverId)
            if (maneuverId != 0) int32(6, maneuverId)
            message(7, naviManeuverInfo(maneuverId, segmentIndex, 0))
            string(8, nextRoadName(route, segmentIndex))
            int32(9, distance)
            int32(10, seconds)
        }.bytes()
    }

    private fun panelInfo(
        route: GuideRoute,
        segmentIndex: Int,
        linkIndex: Int,
        segmentRemain: Int,
        segmentSeconds: Int,
        maneuverId: Int,
    ): ByteArray = ProtoWriter().apply {
        int32(1, maneuverId)
        message(2, naviManeuverInfo(maneuverId, segmentIndex, linkIndex))
        message(3, timeAndDistBody(segmentSeconds, segmentRemain))
        string(4, nextRoadName(route, segmentIndex))
        int32(5, (segmentIndex + 1).coerceAtMost(route.segments.lastIndex))
        int32(6, 0)
    }.bytes()

    private fun pathSegmentInfo(route: GuideRoute, index: Int, segment: GuideRoute.Segment): ByteArray =
        ProtoWriter().apply {
            bool(1, true)
            int64(2, route.pathId)
            int32(3, index)
            int32(4, segment.action)
            int32(5, segment.assist)
            int64(7, segment.metres.toLong())
            int32(8, segment.tollCost)
            int64(12, segmentTime(route, segment).toLong())
            int64(13, segment.lightCount.toLong())
            int64(14, segment.links.size.toLong())
            for ((lon, lat) in segmentPoints(segment)) fixedCoord2dInt(this, 10, lon, lat)
            for ((j, link) in segment.links.withIndex()) {
                message(15, pathLinkInfo(route, index, j, segment, link))
            }
            bool(18, segment.rightPassArea)
            string(22, segment.tollPathName)
        }.bytes()

    private fun pathLinkInfo(
        route: GuideRoute,
        segmentIndex: Int,
        linkIndex: Int,
        segment: GuideRoute.Segment,
        link: GuideRoute.Link,
    ): ByteArray {
        val travelTime = linkTime(route, segment, link)
        return ProtoWriter().apply {
            int64(1, route.pathId)
            int32(2, segmentIndex)
            int32(3, linkIndex)
            int32(4, link.metres)
            int64(5, travelTime.toLong())
            for (p in link.lonLat.indices step 2) {
                fixedCoord2d(this, 7, link.lonLat[p], link.lonLat[p + 1])
            }
            string(8, link.roadName)
            int64(10, link.topologyId)
            int32(11, link.urId)
            int64(12, link.tileId)
            if (linkIndex == segment.links.lastIndex) {
                int32(15, segment.action)
                int32(16, segment.assist)
            }
            int64(17, link.cityCode.toLong())
            int32(18, link.type)
            int32(19, link.formWay)
            int32(20, link.roadClass)
            int32(22, link.ownership)
            bool(23, link.isToll)
            bool(27, link.hasLights)
            bool(30, link.isRestricting)
            int32(32, link.trafficSpeed)
        }.bytes()
    }

    fun pathInfo(route: GuideRoute): ByteArray {
        val w = ProtoWriter()
        w.int64(1, route.pathId)
        w.int32(2, 1) // GBL PathTypeDrive
        w.int64(3, route.metres.toLong())
        w.int64(5, route.seconds.toLong())
        w.int64(6, route.seconds.toLong())
        w.int64(7, route.lightCount.toLong())
        for (p in route.trafficLights) coord2d(w, 8, p.lon, p.lat)
        w.string(11, route.naviId)
        w.bool(12, route.isOnline)
        for ((i, segment) in route.segments.withIndex()) {
            w.message(13, pathSegmentInfo(route, i, segment))
        }
        w.bool(27, route.isHolidayFree)
        w.bool(30, route.isTruckPath)
        w.int32(32, 1)
        w.int32(36, 1)
        for (code in route.cityCodes) w.int64(39, code.toLong())
        for (segment in route.segments) {
            val points = segmentPoints(segment)
            points.lastOrNull()?.let { (lon, lat) -> fixedCoord2dInt(w, 38, lon, lat) }
        }
        route.start?.let { start ->
            w.message(44, ProtoWriter().apply {
                double(1, start.lon)
                double(2, start.lat)
            }.bytes())
        }
        route.end?.let { end ->
            w.message(45, ProtoWriter().apply {
                double(1, end.lon)
                double(2, end.lat)
            }.bytes())
        }
        return w.bytes()
    }

    fun naviInfoArr(route: GuideRoute, progress: GuideProgress, position: GuidePosition): ByteArray {
        val segment = route.segments[position.segmentIndex]
        val link = segment.links.getOrNull(position.linkIndex)
        val panel = panelInfo(
            route,
            position.segmentIndex,
            position.linkIndex,
            position.segmentRemainMetres,
            estimateSeconds(route, progress, position.segmentRemainMetres),
            progress.maneuverId ?: 0,
        )
        val navi = ProtoWriter().apply {
            uint64(1, route.pathId)
            int32(2, 0) // NaviTypeGPS
            timeAndDist(this, 3, progress.remainingSeconds, progress.remainingMetres)
            int32(5, progress.remainLightCount ?: 0)
            int32(6, position.linkRemainMetres)
            int32(7, position.segmentIndex)
            int32(8, position.linkIndex)
            int32(10, link?.roadClass ?: 0)
            string(11, link?.roadName ?: "")
            int32(13, progress.driveSeconds ?: 0)
            int32(14, progress.drivenMetres ?: route.metres - progress.remainingMetres)
            int32(15, link?.cityCode ?: 0)
            int32(16, link?.trafficSpeed ?: 0)
            var dist = position.segmentRemainMetres.toLong()
            for (step in 0 until 3) {
                val index = position.segmentIndex + step
                if (index > route.segments.lastIndex) break
                if (step > 0) {
                    dist += route.segments[index - 1].metres.coerceAtLeast(0).toLong()
                }
                val distance = dist.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val maneuver = if (step == 0) progress.maneuverId ?: 0 else 0
                message(19, crossInfo(route, route.pathId, index, distance,
                    estimateSeconds(route, progress, distance), maneuver))
            }
            int32(20, 0)
            message(21, panel)
        }
        return ProtoWriter().apply { message(1, navi.bytes()) }.bytes()
    }

    fun locInfo(
        lon: Double,
        lat: Double,
        altitude: Double,
        speedMetresPerSecond: Float,
        course: Float,
        accuracy: Float,
        verticalAccuracy: Float,
        sourceType: Int,
        utcMillis: Long,
        tickMillis: Long,
        match: LocationMatchInfo? = null,
    ): ByteArray {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = if (utcMillis > 0) utcMillis else System.currentTimeMillis()
        val position = ProtoWriter().apply {
            double(1, lon)
            double(2, lat)
            double(3, altitude)
        }.bytes()
        return ProtoWriter().apply {
            int32(1, 1) // isUse
            int32(3, sourceType)
            float(4, altitude.toFloat())
            float(5, speedMetresPerSecond)
            float(6, accuracy)
            float(7, accuracy)
            float(8, verticalAccuracy)
            message(9, position)
            float(10, course)
            if (match != null) {
                if (match.segIndex >= 0) int32Varint(14, match.segIndex)
                if (match.linkId > 0L) int64(18, match.linkId)
                if (match.requestRouteInfo.isNotEmpty()) string(27, match.requestRouteInfo)
                val matched = ProtoWriter().apply {
                    message(1, position)
                    float(2, course)
                    if (match.roadCourse.isFinite() && match.roadCourse > -900f) float(3, match.roadCourse)
                    float(6, course)
                    message(7, position)
                    if (match.linkId > 0L) int64(9, match.linkId)
                    if (match.formWay >= 0) int32Varint(13, match.formWay)
                    if (match.linkType >= 0) int32Varint(14, match.linkType)
                    if (match.roadClass >= 0) int32Varint(15, match.roadClass)
                    if (match.segIndex >= 0) int32Varint(17, match.segIndex)
                    if (match.linkIndex >= 0) int32Varint(18, match.linkIndex)
                    if (match.pointIndex >= 0) int32Varint(19, match.pointIndex)
                    bool(21, match.onGuideRoad)
                    if (match.pathId > 0L) int64(22, match.pathId)
                    if (match.linkScore >= 0) int32Varint(23, match.linkScore)
                    if (match.matchRouteType >= 0) int32Varint(24, match.matchRouteType)
                }.bytes()
                message(40, matched)
                bool(45, match.locInfoChange)
            }
            message(36, ProtoWriter().apply {
                int32(1, cal.get(java.util.Calendar.YEAR))
                int32(2, cal.get(java.util.Calendar.MONTH) + 1)
                int32(3, cal.get(java.util.Calendar.DAY_OF_MONTH))
                int32(4, cal.get(java.util.Calendar.HOUR_OF_DAY))
                int32(5, cal.get(java.util.Calendar.MINUTE))
                int32(6, cal.get(java.util.Calendar.SECOND))
                int32(7, cal.get(java.util.Calendar.MILLISECOND))
            }.bytes())
            int64(37, tickMillis)
            int64(38, tickMillis)
        }.bytes()
    }

    fun naviStopInfo(traceId: Long, naviType: Int): ByteArray = ProtoWriter().apply {
        int64(1, traceId)
        int32(2, naviType)
    }.bytes()

    fun naviArriveInfo(traceId: Long, naviType: Int): ByteArray = ProtoWriter().apply {
        int64(1, traceId)
        int32(2, naviType)
    }.bytes()

    fun roadSpeed(speed: Int): ByteArray = ProtoWriter().apply {
        int32(1, speed)
    }.bytes()
}
