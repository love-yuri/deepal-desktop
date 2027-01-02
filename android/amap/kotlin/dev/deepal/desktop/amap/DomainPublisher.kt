package dev.deepal.desktop.amap

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.changan.common.cthuappntfservicev.CurrentPosition
import com.changan.common.cthuappntfservicev.DDSData_Msg
import com.changan.common.cthuappntfservicev.Destination
import com.changan.common.cthuappntfservicev.FavoriteItemBeans_Struct
import com.changan.common.cthuappntfservicev.Poi
import com.changan.common.cthuappntfservicev.roadLevelType
import com.changan.service.cthuappntfservicev.Basc_SDMap2Skeleton
import com.changan.service.cthuappntfservicev.Basc_SDMapSkeleton
import com.changan.service.cthuappntfservicev.Basic_SDMap_InfoSkeleton
import java.io.File
import java.math.BigInteger

/**
 * 把托管高德的实车主路线、实时引导和定位按原厂车端协议发布到智驾域。
 * 只在存在车端 DDS 配置的 arm64 车机上启用；其他环境保持不可用，不影响高德本身。
 */
internal class DomainPublisher : GuideSession.Output {
    private companion object {
        const val kTag = "DomainPublisher"
        const val kConfigPath = "/vendor/etc/b216_znxc.xml"
        const val kLocationIntervalMillis = 1000L
    }

    private class SdMapInfoService : Basic_SDMap_InfoSkeleton()

    private inner class SdMapService : Basc_SDMapSkeleton() {
        override fun Get_CurrentPosition(): CurrentPosition? = null
        override fun Get_LNavResidualDis(): BigInteger? {
            positionQueries++
            return null
        }
        override fun Get_MapSDPath(): DDSData_Msg? = null
        override fun Get_NaviStatus(): Int {
            statusQueries++
            return statusValue
        }
        override fun Get_ParkingLotStatus(): Int = 0
        override fun Get_PoiDistance(str: String?): Double = 0.0
        override fun Get_getEndPoint(): Poi? {
            endPointQueries++
            return endPoint()
        }
        override fun RR_AlongWaySearch(str: String?): Int = 0
        override fun RR_NaviToDestination(destination: Destination?): Int = 0
    }

    private inner class SdMap2Service : Basc_SDMap2Skeleton() {
        override fun Get_AdCode(): Int {
            map2Queries++
            return 0
        }
        override fun Get_FullDataSDPath(): DDSData_Msg? = null
        override fun Get_HomeOrCompany(): FavoriteItemBeans_Struct? = null
        override fun Get_TotalDistance(): BigInteger? {
            map2Queries++
            return null
        }
        override fun RR_ArroundSearch(str: String?): Int = 0
        override fun RR_SearchNearestPoi(lon: Double, lat: Double): Int = 0
    }

    private val main = Handler(Looper.getMainLooper())
    private val locationLoop = object : Runnable {
        override fun run() {
            if (!started) return
            publishLocation()
            main.postDelayed(this, kLocationIntervalMillis)
        }
    }
    private val available = File(kConfigPath).canRead() && Build.SUPPORTED_ABIS.any { it.contains("arm64") }
    private var infoService: SdMapInfoService? = null
    private var mapService: SdMapService? = null
    private var map2Service: SdMap2Service? = null
    private var state = if (available) "idle" else "unavailable"
    private var started = false
    @Volatile private var activeRoute: GuideRoute? = null
    @Volatile private var lastRemainingMetres = 0
    @Volatile private var statusValue = -1
    @Volatile private var statusQueries = 0
    @Volatile private var endPointQueries = 0
    @Volatile private var positionQueries = 0
    @Volatile private var map2Queries = 0
    private var lastRoadClass = -1
    private var lastLinkType = -1
    private var speedLinks = 0
    private var routeSends = 0
    private var progressSends = 0
    private var remainSends = 0
    private var locationSends = 0
    private var stopSends = 0
    private var roadLevelSends = 0
    private var lastError: String? = null
    private var locationLogged = false

    @Synchronized
    fun start() {
        if (started) return
        if (!initialize()) return
        started = true
        main.removeCallbacks(locationLoop)
        main.post(locationLoop)
    }

    @Synchronized
    fun stop() {
        if (!started) return
        started = false
        main.removeCallbacks(locationLoop)
        val route = activeRoute
        if (route != null) endGuidance(route, GuideSession.End.DETACHED)
        else setStatus(-1)
    }

    private fun initialize(): Boolean {
        if (state == "ready") return true
        if (!available) {
            state = "unavailable"
            return false
        }
        return runCatching {
            System.loadLibrary("C518SOA")
            val info = SdMapInfoService().also { it.init(kConfigPath) }
            val map = SdMapService().also { it.init(kConfigPath) }
            val map2 = SdMap2Service().also { it.init(kConfigPath) }
            infoService = info
            mapService = map
            map2Service = map2
            state = "ready"
            lastError = null
            // 与原厂 DDSDataManager.start 一致：启动时先清掉上一次遗留的导航状态。
            publish { info.Ntf_NaviStopInfo(message(NavigationProtocol.naviStopInfo(Long.MAX_VALUE, 0))) }
            statusValue = -1
            publish { map.Ntf_NaviStatus(statusValue) }
            Log.i(kTag, "智驾域 DDS 发布器已启动")
            true
        }.getOrElse {
            state = "unavailable"
            lastError = errorName(it)
            Log.w(kTag, "智驾域 DDS 发布器初始化失败", it)
            false
        }
    }

    @Synchronized
    override fun onRoute(route: GuideRoute, progress: GuideProgress) {
        if (!started) return
        val info = infoService ?: return
        val links = route.segments.sumOf { it.links.size }
        val payload = NavigationProtocol.pathInfo(route)
        setStatus(0)
        if (!publish { info.Ntf_NavMainPathInfo(message(payload)) }) {
            return
        }
        activeRoute = route
        lastRemainingMetres = progress.remainingMetres
        speedLinks = route.segments.sumOf { segment -> segment.links.count { it.trafficSpeed > 0 } }
        routeSends++
        lastRoadClass = -1
        lastLinkType = -1
        lastError = null
        Log.i(kTag, "已发布主路线 segments=${route.segments.size} links=$links bytes=${payload.size}")
        onProgress(progress)
    }

    private fun endPoint(): Poi? {
        val route = activeRoute ?: return null
        val end = route.end ?: return null
        return Poi().apply {
            name = ""
            address = ""
            poiCategory = ""
            lat = end.lat
            lon = end.lon
            distance = lastRemainingMetres
        }
    }

    @Synchronized
    override fun onProgress(progress: GuideProgress) {
        if (!started) return
        val route = activeRoute ?: return
        if (route.pathId != progress.pathId || route.metres != progress.metres) return
        lastRemainingMetres = progress.remainingMetres
        val info = infoService ?: return
        val position = route.locate(progress)
        val payload = NavigationProtocol.naviInfoArr(route, progress, position)
        if (publish { info.Ntf_NaviInfoArr(message(payload)) }) {
            progressSends++
            lastError = null
        }
        val remain = BigInteger.valueOf(progress.remainingMetres.toLong())
        if (publish { map2Service?.Ntf_RemainDistance(remain) != null }) {
            // 返回 null 表示服务尚未就绪，不计数。
            remainSends++
        }
        val link = route.segments[position.segmentIndex].links.getOrNull(position.linkIndex)
        if (link != null && (link.roadClass != lastRoadClass || link.type != lastLinkType)) {
            val level = roadLevelType().apply {
                roadLevel = link.roadClass
                roadType = link.type
            }
            if (publish { mapService?.Ntf_onRoadLevelChange(level) != null }) {
                lastRoadClass = link.roadClass
                lastLinkType = link.type
                roadLevelSends++
            }
        }
    }

    @Synchronized
    override fun onEnd(reason: GuideSession.End, updates: Int) {
        val route = activeRoute ?: return
        if (reason == GuideSession.End.CHANGED) {
            activeRoute = null
            return
        }
        endGuidance(route, reason)
    }

    private fun endGuidance(route: GuideRoute, reason: GuideSession.End) {
        activeRoute = null
        val payload = NavigationProtocol.naviStopInfo(route.pathId, 0)
        if (publish { infoService?.Ntf_NaviStopInfo(message(payload)) != null }) stopSends++
        setStatus(-1)
        lastRoadClass = -1
        lastLinkType = -1
        Log.i(kTag, "已发布导航结束 reason=$reason")
    }

    private fun setStatus(value: Int): Boolean {
        if (statusValue == value) return true
        if (!publish { mapService?.Ntf_NaviStatus(value) != null }) return false
        statusValue = value
        return true
    }

    @Synchronized
    private fun publishLocation() {
        val info = infoService ?: return
        val fix = readLocation() ?: return
        val payload = NavigationProtocol.locInfo(
            lon = fix.lon,
            lat = fix.lat,
            altitude = fix.altitude,
            speedMetresPerSecond = fix.speedMetresPerSecond,
            course = fix.course,
            accuracy = fix.accuracy,
            verticalAccuracy = fix.verticalAccuracy,
            sourceType = fix.sourceType,
            utcMillis = fix.utcMillis,
            tickMillis = SystemClock.elapsedRealtime(),
            match = fix.match,
        )
        if (publish { info.Ntf_LocInfo(message(payload)) }) {
            locationSends++
            if (!locationLogged) {
                locationLogged = true
                Log.i(kTag, "已开始发布定位")
            }
        }
    }

    private class Fix(
        val lon: Double,
        val lat: Double,
        val altitude: Double,
        val speedMetresPerSecond: Float,
        val course: Float,
        val accuracy: Float,
        val verticalAccuracy: Float,
        val sourceType: Int,
        val utcMillis: Long,
        val match: LocationMatchInfo?,
    )

    private fun readLocation(): Fix? = runCatching {
        val service = Class.forName("com.amap.AppInterfaces").getMethod("getLocationService").invoke(null)
            ?: return null
        val fix = service.javaClass.getMethod("getLatestLocation").invoke(service) ?: return null
        fun read(name: String): Any? = runCatching {
            fix.javaClass.getMethod(name).invoke(fix)
        }.getOrNull()
        val lon = (read("getLongitude") as? Number)?.toDouble() ?: return null
        val lat = (read("getLatitude") as? Number)?.toDouble() ?: return null
        if (lon !in -180.0..180.0 || lat !in -90.0..90.0 || (lon == 0.0 && lat == 0.0)) return null
        val speed = (read("getSpeed") as? Number)?.toFloat() ?: 0f
        val kmh = read("isSpeedKmh") as? Boolean == true
        val accuracy = (read("getAccuracy") as? Number)?.toFloat() ?: 0f
        val utc = (read("getLocationUtcTime") as? Number)?.toLong() ?: 0L
        val hasMatch = runCatching { fix.javaClass.getMethod("getPathId") }.isSuccess
        val onGuideRoad = (read("getOnGuideRoad") as? Number)?.toInt() == 1 ||
            read("isOnAllGuideRoad") as? Boolean == true
        val rawPathId = (read("getPathId") as? Number)?.toLong() ?: 0L
        val match = if (hasMatch) LocationMatchInfo(
            pathId = if (onGuideRoad) activeRoute?.pathId ?: rawPathId else rawPathId,
            segIndex = (read("getSegmCur") as? Number)?.toInt() ?: -1,
            linkIndex = (read("getLinkCur") as? Number)?.toInt() ?: -1,
            pointIndex = (read("getPosCur") as? Number)?.toInt() ?: -1,
            onGuideRoad = onGuideRoad,
            formWay = (read("getFormWay") as? Number)?.toInt() ?: -1,
            linkType = (read("getLinkType") as? Number)?.toInt() ?: -1,
            roadClass = (read("getRoadClass") as? Number)?.toInt() ?: -1,
            linkId = (read("getLinkId") as? Number)?.toLong() ?: 0L,
            linkScore = (read("getLinkScore") as? Number)?.toInt() ?: -1,
            roadCourse = (read("getRoadCourse") as? Number)?.toFloat() ?: -1f,
            matchRouteType = (read("getCourseType") as? Number)?.toInt() ?: -1,
            requestRouteInfo = read("getRequestRouteInfo") as? String ?: "",
            locInfoChange = read("isLocInfoChange") as? Boolean == true,
        ) else null
        Fix(
            lon = lon,
            lat = lat,
            altitude = (read("getAltitude") as? Number)?.toDouble() ?: 0.0,
            speedMetresPerSecond = if (kmh) speed / 3.6f else speed,
            course = (read("getBearing") as? Number)?.toFloat() ?: 0f,
            accuracy = accuracy.coerceAtLeast(0f),
            verticalAccuracy = ((read("getVerticalAccuracyMeters") as? Number)?.toFloat() ?: 0f).coerceAtLeast(0f),
            sourceType = (read("getType") as? Number)?.toInt() ?: 0,
            utcMillis = if (utc > 0) utc else System.currentTimeMillis(),
            match = match,
        )
    }.onFailure {
        if (!locationLogged) Log.w(kTag, "读取高德定位失败", it)
    }.getOrNull()

    private fun message(payload: ByteArray): DDSData_Msg = DDSData_Msg().apply {
        timestamp = System.currentTimeMillis().toDouble()
        setPayload(IntArray(payload.size) { payload[it].toInt() and 0xff })
    }

    private inline fun publish(block: () -> Any?): Boolean = runCatching {
        block() != null
    }.getOrElse {
        lastError = errorName(it)
        false
    }

    private fun errorName(e: Throwable): String =
        (if (e is IllegalStateException) e.message else e.javaClass.simpleName)
            ?.take(48)?.replace(' ', '_') ?: "error"

    fun diagnostics(): String {
        val error = lastError?.let { " lastError=$it" } ?: ""
        return "publisher=$state routeSends=$routeSends progressSends=$progressSends remainSends=$remainSends " +
            "locationSends=$locationSends stopSends=$stopSends roadLevelSends=$roadLevelSends status=$statusValue " +
            "speedLinks=$speedLinks requests=status:$statusQueries,end:$endPointQueries,pos:$positionQueries,map2:$map2Queries$error"
    }
}
