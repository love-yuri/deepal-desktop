package dev.deepal.desktop.amap

private class Field(val number: Int, val wire: Int, val varint: Long = 0, val bytes: ByteArray = ByteArray(0)) {
    fun text() = bytes.toString(Charsets.UTF_8)
    fun double() = java.lang.Double.longBitsToDouble(
        (0 until 8).fold(0L) { acc, i -> acc or ((bytes[i].toLong() and 0xff) shl (i * 8)) }
    )
}

private fun parse(bytes: ByteArray): List<Field> {
    val out = mutableListOf<Field>()
    var i = 0
    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val b = bytes[i++].toInt() and 0xff
            result = result or ((b and 0x7f).toLong() shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
    }
    while (i < bytes.size) {
        val key = varint().toInt()
        val number = key ushr 3
        when (val wire = key and 7) {
            0 -> out.add(Field(number, wire, varint = varint()))
            1 -> {
                val v = bytes.copyOfRange(i, i + 8); i += 8
                out.add(Field(number, wire, bytes = v))
            }
            2 -> {
                val n = varint().toInt()
                val v = bytes.copyOfRange(i, i + n); i += n
                out.add(Field(number, wire, bytes = v))
            }
            5 -> {
                val v = bytes.copyOfRange(i, i + 4); i += 4
                out.add(Field(number, wire, bytes = v))
            }
            else -> error("wire $wire")
        }
    }
    return out
}

private fun List<Field>.all(number: Int) = filter { it.number == number }
private fun List<Field>.one(number: Int) = all(number).single()
private fun List<Field>.varint(number: Int) = all(number).singleOrNull()?.varint ?: 0L

private fun sampleRoute() = GuideRoute(
    pathId = 3_000_000_000L,
    metres = 300,
    seconds = 60,
    strategy = 13,
    naviId = "navi-id",
    isOnline = true,
    isHolidayFree = true,
    lightCount = 2,
    start = GuideRoute.Point(119.1, 31.0),
    end = GuideRoute.Point(119.3, 31.2),
    trafficLights = listOf(GuideRoute.Point(119.15, 31.05)),
    cityCodes = intArrayOf(330100),
    segments = listOf(
        GuideRoute.Segment(
            100, 2, 1, listOf(
                GuideRoute.Link(
                    11L, 100, 7, 1, doubleArrayOf(119.1, 31.0, 119.2, 31.1),
                    roadName = "测试路", formWay = 1, cityCode = 330100, urId = 5, tileId = 9L,
                    ownership = 2, isToll = true, hasLights = true, isRestricting = false,
                    trafficSpeed = 40, trafficTime = 9, trafficStatus = 2,
                ),
            ),
            seconds = 20, lightCount = 1, tollCost = 3, tollPathName = "收费路段", rightPassArea = true,
        ),
        GuideRoute.Segment(
            200, 3, 4, listOf(
                GuideRoute.Link(12L, 100, 4, 0, doubleArrayOf(119.2, 31.1, 119.25, 31.15),
                    roadName = "第一段", formWay = 2, cityCode = 330100, urId = 6, tileId = 10L),
                GuideRoute.Link(13L, 100, 4, 0, doubleArrayOf(119.25, 31.15, 119.3, 31.2),
                    roadName = "第二段", formWay = 2, cityCode = 330100, urId = 7, tileId = 11L),
            ),
            seconds = 40, lightCount = 1,
        ),
    ),
)

fun main() {
    val progress = GuideProgress(
        3_000_000_000L, 300, 100, 5, 3_000_000_000L,
        1, 150, 3, "bad", -1, "bad",
    )
    check(progress.pathId == 3_000_000_000L)
    check(progress.segmentIndex == 1 && progress.segmentRemainMetres == 150 && progress.remainLightCount == 3)
    check(progress.driveSeconds == null && progress.drivenMetres == null && progress.maneuverId == null)

    val route = sampleRoute()
    val position = route.locate(progress)
    check(position.segmentIndex == 1 && position.linkIndex == 0)
    check(position.segmentRemainMetres == 150 && position.linkRemainMetres == 50)
    val second = route.locate(GuideProgress(3_000_000_000L, 300, 0, 0, null))
    check(second.segmentIndex == 1 && second.linkIndex == 1 && second.linkRemainMetres == 0)

    val path = parse(NavigationProtocol.pathInfo(route))
    check(path.varint(1) == 3_000_000_000L && path.varint(2) == 1L && path.varint(3) == 300L)
    check(path.varint(4) == 0L && path.varint(5) == 60L && path.varint(7) == 2L)
    check(path.varint(32) == 1L && path.varint(36) == 1L)
    check(path.one(11).text() == "navi-id" && path.varint(12) == 1L)
    check(path.all(8).single().let { parse(it.bytes).one(1).double().let { lon -> kotlin.math.abs(lon - 119.15) < 1e-9 } })
    check(path.varint(39) == 330100L)
    val ends = path.all(38).map { parse(it.bytes) }
    check(ends.size == 2 && ends[0].varint(1) == 429_120_000L && ends[0].varint(2) == 111_960_000L)
    val segments = path.all(13)
    check(segments.size == 2)
    val first = parse(segments[0].bytes)
    check(first.varint(1) == 1L && first.varint(2) == 3_000_000_000L && first.varint(3) == 0L)
    check(first.varint(4) == 2L && first.varint(5) == 1L && first.varint(7) == 100L)
    check(first.varint(13) == 1L && first.varint(14) == 1L && first.text2(22) == "收费路段")
    val segmentPoints = first.all(10).map { parse(it.bytes) }
    check(segmentPoints.size == 2 && segmentPoints[0].varint(1) == 428_760_000L && segmentPoints[1].varint(2) == 111_960_000L)
    val firstLink = parse(first.one(15).bytes)
    check(firstLink.varint(4) == 100L && firstLink.varint(18) == 1L && firstLink.varint(19) == 1L)
    check(firstLink.varint(15) == 2L && firstLink.varint(16) == 1L && firstLink.text2(8) == "测试路")
    val coords = firstLink.all(7).map { parse(it.bytes) }
    check(coords.size == 2 && coords[0].one(1).double() == 428_760_000.0)
    check(coords[1].one(2).double() == 111_960_000.0)

    val info = NavigationProtocol.naviInfoArr(route, progress, position)
    val wrapper = parse(info).single()
    val navi = parse(wrapper.bytes)
    check(navi.varint(1) == 3_000_000_000L && navi.varint(5) == 3L)
    check(navi.varint(6) == 50L && navi.varint(7) == 1L && navi.varint(8) == 0L)
    check(navi.varint(10) == 4L && navi.text2(11) == "第一段")
    val remain = parse(navi.one(3).bytes)
    check(remain.varint(1) == 5L && remain.varint(2) == 100L)
    check(navi.all(19).size == 1 && navi.one(21).bytes.isNotEmpty())

    val loc = parse(NavigationProtocol.locInfo(
        120.4, 31.3, 4.5, 3.2f, 90f, 1.5f, 2f, 0, 1_700_000_000_000L, 1234L,
    ))
    val pos = parse(loc.one(9).bytes)
    check(kotlin.math.abs(pos.one(1).double() - 120.4) < 1e-9)
    check(kotlin.math.abs(pos.one(2).double() - 31.3) < 1e-9)
    check(loc.varint(37) == 1234L)
    println("NavigationProtocol OK")
}

private fun List<Field>.text2(number: Int): String = all(number).single().text()
