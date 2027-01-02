package dev.deepal.desktop.shell

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.PointF
import android.location.LocationManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.ImageView
import dev.deepal.desktop.Native
import dev.deepal.desktop.core.CardKey
import dev.deepal.desktop.core.Channel
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.WeakHashMap

private const val kLogTag = "HostedAmap" // 日志标签
private const val kHomePage = "com.autonavi.bundle.amaphome.page.MapHomePage"
private const val kNaviAgreement = "path://amap_bundle_drive/src/car/navi_agreement/TripNaviAgreementPage.page.js"
private const val kHomeContent = "com.autonavi.bundle.amaphome.ui.MapHomePageContentView" // 高德地图首页内容
private const val kQuickService = "com.autonavi.bundle.amaphome.lite.NewQuickServiceView" // 首页底部服务面板
private const val kSearchBar = "com.autonavi.bundle.amaphome.components.SearchBarV2" // 首页搜索栏
private const val kTabBar = "com.autonavi.bundle.uitemplate.tab.LiteTabBar" // 底部导航栏
private const val kWidgetContainer = "com.autonavi.bundle.uitemplate.mapwidget.MapWidgetContainer" // 地图上的活动浮窗（扫街榜、语言等）
private const val kPanelState = "com.autonavi.bundle.uitemplate.container.internal.SlidableLayout\$PanelState" // 服务面板状态枚举
private const val kPanelCollapsed = "COLLAPSED" // 服务面板收起：显示地图
private const val kPanelRetryMillis = 120L // 收起面板失败后的重试间隔
private const val kFollowTickMillis = 250L // 首页定位跟随的刷新间隔
private const val kFirstFixTimeout = 4_000L // 无定位信号时仍要允许浏览已出画的地图
private const val kFollowResumeMillis = 10_000L // 触摸地图后恢复跟随的等待
private const val kGpsNormal = 2 // 高德 17.06 自由浏览模式，更新车标但不自动移动地图
private const val kHomeZoom = 15f // 高德 17.06 首页首次定位的缩放级别
private const val kLocateMillis = 650 // 定位按钮平移、缩放和回正共用一段地图动画
private const val kFollowPixels = 4f // 车标偏离目标屏幕位置的阈值（像素）
private const val kStationaryDriftPixels = 16f // 静止时忽略车标范围内的定位漂移
private const val kOverlayButtonSize = 88 // 地图悬浮按钮边长（2560 设计像素）
private const val kOverlayButtonMargin = 16 // 地图悬浮按钮到卡片边缘的边距
private const val kHandleHeight = 88 // 桌面导航卡片顶部三点拖柄的完整触控高度
// 与 deepal.constants.layout 一致。全屏只给操作控件留出两栏，底图仍占整个窗口。
private const val kStatusHeight = 94
private const val kDockHeight = 162

/** 高德底图与导航共用的坐标，双零是高德尚未定位时的空值。 */
internal data class MapPosition(val lon: Double, val lat: Double) {
    val valid: Boolean get() = lon in -180.0..180.0 && lat in -90.0..90.0 && (lon != 0.0 || lat != 0.0)
}

/** 与 deepal.services.map_host 的 MapSetting 编号一致，仅处理这些设置操作。 */
internal enum class MapSetting(val id: Int, val title: String, val uiMode: Int? = null) {
    PHONE_ACCOUNT(1, "手机高德地图登录"),
    CAR_ACCOUNT(2, "车机高德登录"),
    PLATE(3, "车牌设置"),
    SKIN(4, "皮肤设置"),
    VOICE(5, "语音设置"),
    LAYERS(6, "地图设置"),
    PHONE_LOGOUT(7, "退出登录"),
    DAY(8, "日间模式", 0),
    NIGHT(9, "夜间模式", 1),
    SYSTEM(10, "跟随系统", 2),
}

/** 托管高德首页只保留搜索和定位，右上角设置由桌面绘制，二级页面由高德接管。 */
internal class HostedAmapChrome(
    private val activity: Activity,
    private var dark: Boolean,
    private val onPageChanged: () -> Unit,
) {
    private enum class LocateTransition { ANIMATED, IMMEDIATE }

    private var decor: View? = null               // 托管 Activity 的根视图
    private var home: View? = null                // 高德首页内容视图，用于判断首页是否在前台
    private var panel: View? = null               // 首页底部服务面板，负责提供搜索入口
    private var searchBar: View? = null           // 首页搜索栏，兜底直接调用它的打开搜索
    private var searchBg: View? = null            // 搜索栏的可点击底片，点击即打开高德搜索页
    private var tabBar: View? = null              // 底部导航栏
    private var widgets: View? = null             // 地图活动浮窗容器
    private var buttons: List<ImageView> = emptyList() // 搜索、回到当前位置按钮
    private var topInset = 0
    private var bottomInset = 0
    private val pageMargins = WeakHashMap<View, Pair<Int, Int>>() // 恢复分屏时用页面自身的原始边距
    private var homeOnTop = false                 // 图层等页面可能覆盖仍处于可见状态的首页
    private var carLinkVisible = false            // 车机扫码面板独立于高德页面栈
    private var toolsVisible = false              // 已向桌面同步的首页工具状态
    private var panelTriedAt = 0L                 // 上次尝试收起服务面板的时刻
    private var panelCollapsed = false            // 服务面板已切到收起状态
    private var readyLogged = false               // 已记录过首页精简完成
    private var pendingLocation: LocateTransition? = null // 地图接受视角变更后才消费请求
    private var verifyViewUntil = 0L              // 高德可能在首次定位后再次写入缓存视角
    private var mapTouching = false               // 手指正按在地图上
    private val gesture = if (android.os.Build.MODEL == "C518") HostedMapGesture() else null
    private var lastMapTouchAt = 0L               // 最近一次触摸地图的时刻
    private var followLoggedAt = 0L               // 上次记录跟随的时刻
    private var followRevision = 0L               // 视角修正也需等待底图重新出帧
    private var foreground = true
    private var accountPending = true            // 首次首页与从独立账号窗口返回时才主动查询
    private var nextLookup = 0L // 页面转场时可能有许多次绘制，缺失控件不应每次全树查找
    private val buttonPosition = IntArray(2)
    private val quickServiceId by lazy { id("quickservice") }
    private val searchId by lazy { id("maphome_searchbar_bg") }
    private var navi: HostedNavi? = null          // 导航页跟随控制
    private val main = Handler(Looper.getMainLooper())
    private val phoneAccount = HostedPhoneAccount(main)

    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        sync()
        true
    }

    private var lastPage = WeakReference<Any>(null) // 每次进入页面只识别一次，不延长出栈页面的生命周期
    private val pageLayout = ViewTreeObserver.OnGlobalLayoutListener {
        val page = HostedNavi.visibleTopPage()
        carLinkVisible = CarLinkHook.isShowing()
        if (page != null && page !== lastPage.get()) {
            runCatching { insetPage(page) }.onFailure { Log.w(kLogTag, "无法调整地图页面安全区", it) }
        }
    }

    /** 仅移动悬浮按钮和页面内容层，不给共享的地图 SurfaceView 设置内边距。 */
    fun setFullscreen(full: Boolean) {
        val top = if (full) kStatusHeight else 0
        if (topInset == top) return
        topInset = top
        bottomInset = if (full) kDockHeight else 0
        lastPage.clear()
        for (button in buttons) {
            val params = button.layoutParams as FrameLayout.LayoutParams
            if ((params.gravity and Gravity.VERTICAL_GRAVITY_MASK) == Gravity.TOP) {
                params.topMargin = kOverlayButtonMargin + topInset
            } else {
                params.bottomMargin = kOverlayButtonMargin + bottomInset
            }
            button.layoutParams = params
        }
    }

    /** 给高德二级页留出桌面栏位与拖柄。已有拖柄安全区的驾车指引只扣两栏。 */
    private fun insetPage(page: Any) {
        val content = page.javaClass.getMethod("getContentView").invoke(page) as? View ?: return
        // 高德的全局栈顶也可能指向独立的账号窗口，拖柄安全区只属于地图卡片。
        if (!content.isAttachedToWindow || !content.isLaidOut || content.rootView !== decor) return
        val root = content.parent as? FrameLayout ?: return
        if (root.javaClass.name != "com.autonavi.map.fragmentcontainer.page.RootLayout") return
        lastPage = WeakReference(page)
        nextLookup = 0L
        onPageChanged()
        val identifier = page.javaClass.getMethod("getPageIdentifier").invoke(page) as? String ?: return
        // getVisibleTopPage 返回的可能是页面上下文代理，不能用代理类名判断首页。
        val pageName = identifier.substringBefore('?')
        val enteringHome = pageName == kHomePage
        val topClass = if (enteringHome) "" else HostedNavi.topPageClass()
        val agreement = pageName == kNaviAgreement || topClass.endsWith(".AjxNaviAgreemomentPage")
        val permission = pageName == "com.autonavi.map.permission.PermissionPage" ||
            pageName == "com.autonavi.map.permission.PrivacyPermissionPage"
        // 用户可能在下一次轮询前取消，协议页一出现就停止重发导航请求。
        if (agreement || permission) navi?.cancelPendingStart()
        if (enteringHome != homeOnTop) {
            homeOnTop = enteringHome
            // 首页按钮尚未显示时请求先挂起，关闭互联面板不触发页面切换。
            if (enteringHome) returnToCurrentLocation(animate = readyLogged) else cancelLocation()
        }
        val params = root.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val margin = when (pageName) {
            "com.autonavi.bundle.amaphome.page.SearchContainerPage" -> {
                // 搜索输入面板已为系统状态栏预留透明区域，其高度随设备变化。
                val existing = content.javaClass.getMethod("getTransparentHeight").invoke(content) as Int
                kHandleHeight - existing
            }
            "com.autonavi.map.search.fragment.SearchCQDetailPage" -> kHandleHeight
            else -> {
                val handle = when {
                    agreement || permission -> kHandleHeight
                    topClass.contains("AjxRouteCarNaviPage") -> 0
                    else -> ajxHandleInset(pageName) ?: return
                }
                if (!permission && root !in pageMargins) {
                    // 只缩小外层会裁掉仍按整窗高度排版的行程条。让正文跟随内层实测高度。
                    val ajx = findView(content, "com.autonavi.minimap.ajx3.views.AmapAjxView")
                    if (ajx == null) {
                        lastPage.clear() // 页面可能先于 AJX 视图挂载，下一次布局再绑定。
                        return
                    }
                    constrainPageHeight(page, ajx)
                }
                handle
            }
        }
        // 搜索和选点在进场时会重设 content 的布局参数。只调整本页外层，保留共享地图的完整尺寸。
        val original = pageMargins.getOrPut(root) { params.topMargin to params.bottomMargin }
        val top = maxOf(original.first, margin) + topInset
        val bottom = original.second + bottomInset
        if (params.topMargin == top && params.bottomMargin == bottom) return
        params.topMargin = top
        params.bottomMargin = bottom
        root.layoutParams = params
    }

    /** 驾车页已在转向卡上方留出拖柄高度，其他托管 AJX 页由外层预留。 */
    private fun ajxHandleInset(name: String): Int? =
        when (name) {
            "path://amap_bundle_account/src/pages/DefaultLogin.page.js",
            "path://amap_bundle_carowner/src/car_owner/CarAddViewController.page.js",
            "path://amap_bundle_carowner/src/car_owner/CarEditViewController.page.js",
            "path://amap_bundle_carowner/src/car_owner/select_page/CarSelectViewController.page.js",
            "path://amap_bundle_ipSquare/src/pages/ThemeSquaresNew/ThemeSquaresPageNew.page.js",
            "path://amap_bundle_setting_portal/src/pages/MapSetting.page.js",
            "path://amap_bundle_search/src/loading/SearchLoadingPage.page.js",
            "path://amap_bundle_search/src/next2/pages/SearchResultPageNext2.page.js",
            "path://amap_bundle_poi/src/poi.jsx.js",
            "path://amap_bundle_imobility/src/plan_page/PlanPage.page.js" -> kHandleHeight
            else -> null
        }

    /** 高德按整个窗口计算正文高度。保留它的分栏宽度和地图区域，只把正文限制到本页实测高度。 */
    private fun constrainPageHeight(page: Any, ajx: View) {
        val delegate = Class.forName("com.autonavi.minimap.ajx3.widget.AjxView\$DisplayInfoDelegate")
        require(delegate.isInstance(page))
        val info = Class.forName("com.autonavi.minimap.ajx3.core.DisplayInfo")
        val viewHeight = info.getField("b") // 高德 17.06 的 ajxViewHeight，与 bodyHeight 单位相同
        val bodyHeight = info.getField("g") // bodyHeight 可能未扣除桌面常驻栏和拖柄
        val adapter = Proxy.newProxyInstance(delegate.classLoader, arrayOf(delegate)) { _, method, args ->
            val result = method.invoke(page, *(args ?: emptyArray()))
            if (method.name == "getDisplayInfo" && result != null) {
                val height = viewHeight.getFloat(result)
                if (height > 0 && bodyHeight.getFloat(result) > height) bodyHeight.setFloat(result, height)
            }
            result
        }
        ajx.javaClass.getMethod("setDisplayInfoDelegate", delegate).invoke(ajx, adapter)
    }

    /** 每 250 ms 核对首页车标。手指按住地图及松手后的 10 秒内保留用户选择的视野。 */
    private val followTick = object : Runnable {
        override fun run() {
            if (!foreground || !toolsVisible || decor == null) return
            val now = SystemClock.uptimeMillis()
            if (readyLogged && !mapTouching && now - lastMapTouchAt >= kFollowResumeMillis) {
                if (startupViewChanged(now)) returnToCurrentLocation() else followLatest()
            }
            main.postDelayed(this, kFollowTickMillis)
        }
    }

    private val onHomeReady = Runnable {
        if (foreground && toolsVisible) {
            if (accountPending) accountPending = phoneAccount.refresh() == null
            if (readyLogged && pendingLocation != null && !mapTouching) followLatest()
        }
    }

    /** 子页面和后台都由高德自己控制相机，不再唤醒首页跟随或干预车道级视角。 */
    fun setForeground(value: Boolean) {
        if (foreground == value) return
        foreground = value
        updateHomeTasks()
    }

    /** 开始接管：挂上按帧同步的监听，并加入搜索与定位按钮。 */
    fun attach() {
        val root = activity.window?.decorView as? ViewGroup ?: return
        decor = root
        // 桌面按 2560 设计宽度 1:1 渲染，悬浮按钮直接用相同的设计像素，和桌面自己的 88 触控区一致。
        val size = kOverlayButtonSize
        val margin = kOverlayButtonMargin
        val added = ArrayList<ImageView>(2)
        val search = iconButton(MapGlyph.SEARCH, "搜索地点") { openSearch() }
        root.addView(search, FrameLayout.LayoutParams(size, size).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            leftMargin = margin
            topMargin = margin
        })
        added.add(search)
        val locateView = iconButton(MapGlyph.LOCATE, "回到当前位置") { returnToCurrentLocation() }
        root.addView(locateView, FrameLayout.LayoutParams(size, size).apply {
            gravity = Gravity.BOTTOM or Gravity.RIGHT
            rightMargin = margin
            bottomMargin = margin
        })
        added.add(locateView)
        for (view in added) {
            view.visibility = View.GONE
        }
        buttons = added
        navi = HostedNavi(activity, root).also { it.attach() }
        root.viewTreeObserver.addOnGlobalLayoutListener(pageLayout)
        root.viewTreeObserver.addOnPreDrawListener(preDraw)
        sync()
    }

    /** 托管界面销毁：撤下按钮与监听。 */
    fun detach() {
        phoneAccount.detach()
        setToolsVisible(false)
        homeOnTop = false
        decor?.viewTreeObserver?.removeOnGlobalLayoutListener(pageLayout)
        lastPage.clear()
        pageMargins.clear()
        decor?.viewTreeObserver?.removeOnPreDrawListener(preDraw)
        for (view in buttons) {
            runCatching { (view.parent as? ViewGroup)?.removeView(view) }
        }
        buttons = emptyList()
        decor = null
        home = null
        panel = null
        searchBar = null
        searchBg = null
        tabBar = null
        widgets = null
        panelCollapsed = false
        readyLogged = false
        cancelLocation()
        mapTouching = false
        lastMapTouchAt = 0L
        main.removeCallbacksAndMessages(null)
        navi?.detach()
        navi = null
    }

    private fun updateGesture(active: Boolean) {
        val guard = gesture ?: return
        if (!active && !guard.active) return
        runCatching {
            val map = mapTool.getMethod("getMapView").invoke(null)
            if (active) map?.let(guard::begin) else guard.restore(map)
        }.onFailure { Log.w(kLogTag, "无法更新车机首页地图渲染设置", it) }
    }

    /** 托管界面收到一次触摸：记录是否正在拖动/缩放地图，供首页跟随与导航自动回正判断。 */
    fun notifyTouch(action: Int, points: FloatArray) {
        val masked = action and android.view.MotionEvent.ACTION_MASK
        val count = points.size / 5
        if (count > 0 && toolsVisible) {
            val now = SystemClock.uptimeMillis()
            when (masked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    val width = decor?.width ?: 0
                    val height = decor?.height ?: 0
                    val x = points[1] * width
                    val y = points[2] * height
                    mapTouching = !hitsButton(x, y)
                    if (mapTouching) {
                        if (foreground && homeOnTop && navi?.isNavigating != true) updateGesture(true)
                        cancelLocation()
                        lastMapTouchAt = now
                    }
                }
                android.view.MotionEvent.ACTION_POINTER_DOWN -> {
                    mapTouching = true
                    cancelLocation()
                    lastMapTouchAt = now
                }
                android.view.MotionEvent.ACTION_MOVE -> if (mapTouching) {
                    lastMapTouchAt = now
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    if (mapTouching) {
                        lastMapTouchAt = now
                    }
                    mapTouching = false
                }
            }
        }
        navi?.onTouch(action)
    }

    /** 触摸点是否落在高德页面上叠加的桌面按钮内（点按钮不打断地图跟随）。 */
    private fun hitsButton(x: Float, y: Float): Boolean {
        val location = buttonPosition
        for (view in buttons) {
            if (view.visibility != View.VISIBLE) continue
            view.getLocationInWindow(location)
            if (x >= location[0] && x <= location[0] + view.width &&
                y >= location[1] && y <= location[1] + view.height) {
                return true
            }
        }
        return false
    }

    /** 在托管的高德里直接起驾车导航（终点经纬度与名称），导航页由高德自己画。 */
    fun startNavigation(lon: Double, lat: Double, name: String): Boolean = navi?.start(lon, lat, name) ?: false

    /** 结束导航。 */
    fun stopNavigation(): Boolean = navi?.stop() ?: false

    /** 普通地图与导航引擎分别维护底图样式，仅在首页可见时更新普通地图。 */
    fun onAppearanceChanged(value: Boolean) {
        if (dark == value) return
        dark = value
        if (readyLogged && toolsVisible) {
            runCatching { mapTool.getMethod("getMapView").invoke(null) }.getOrNull()?.let(::syncMapTime)
        }
    }

    private val mapTool by lazy { Class.forName("com.autonavi.map.fragmentcontainer.page.DoNotUseTool") }

    // 高德会先按缓存位置出图，收到首次定位后再为原生底部面板上移地图。
    // 只等首页这一次自动调整。切换布局不重置期限，定位不可用时直接显示底图。
    private val firstFixDeadline by lazy {
        val permitted = activity.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (permitted && activity.getSystemService(LocationManager::class.java)?.isLocationEnabled == true) {
            SystemClock.uptimeMillis() + kFirstFixTimeout
        } else 0L
    }

    private var nextFixCheck = 0L

    private fun awaitingFirstFix(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now >= firstFixDeadline) return false
        if (now < nextFixCheck) return true
        val pending = runCatching {
            val manager = mapTool.getMethod("getSuspendManager").invoke(null)
            val gps = manager.javaClass.getMethod("getGpsManager").invoke(manager)
            gps.javaClass.getMethod("getAnimateToGpsLocation").invoke(gps) == true
        }.getOrDefault(false)
        if (pending) nextFixCheck = now + 80L
        return pending
    }

    /** 布局切换和窗口缩放分别跟踪底图。SurfaceView 的 GL 帧与上层按钮的窗口帧独立提交。 */
    inner class ResizeProbe(
        private val resized: Boolean,
        private var locatePending: Boolean,
        private val startup: Boolean,
    ) {
        private var firstFrame = -1L
        private var requestedFrame = -1L
        private var revision = followRevision
        private var checkStartupView = false

        /** 新尺寸生效后，等地图解除动画并跨过在途的旧缓冲，再显示底图。 */
        fun ready(width: Int, height: Int): Boolean = runCatching {
            // 启动时窗口先于底图创建，不能把缺失的 Surface 当成已出画。
            // 登录、授权等独立页面没有底图，也必须可操作。
            val pageOnly = !startup || carLinkVisible || (!homeOnTop && lastPage.get() != null)
            val map = mapTool.getMethod("getMapView").invoke(null) ?: return pageOnly
            val surface = map.javaClass.getMethod("getMapSurface").invoke(map) as? SurfaceView ?: return pageOnly
            if (!surface.isShown || surface.rootView !== decor) return pageOnly
            val frame = surface.holder.surfaceFrame
            if (!surface.holder.surface.isValid || frame.width() != width || frame.height() != height) return false
            // 等宽换位没有新投影。窗口到位后直接定位，不等待一次不会发生的地图缩放。
            if (!startup && !resized && !toolsVisible) return true
            // 高德会先恢复缓存样式。目标样式与实际出图都跟上桌面后，再累计可揭开遮罩的新帧。
            if (startup && toolsVisible && !syncMapTime(map, waitForRender = true)) {
                firstFrame = -1L
                requestFrame(map, map.javaClass.getMethod("getTotalRenderFrames").invoke(map) as Long)
                return false
            }
            if (startup && !pageOnly && (!toolsVisible || awaitingFirstFix())) {
                firstFrame = -1L
                return false
            }
            if ((startup || !locatePending) && toolsVisible && map.javaClass.getMethod("isInMapAnimation").invoke(map) == true) {
                firstFrame = -1L
                return false
            }
            val count = map.javaClass.getMethod("getTotalRenderFrames").invoke(map) as Long
            // 窗口先于地图投影更新。等新尺寸的帧跨过旧缓冲后再核对车标，
            // 否则下一轮定时跟随可能在遮罩淡出后才把底图拉回中心。
            val drawn = firstFrame >= 0L && count - firstFrame >= 2L && revision == followRevision
            if (locatePending && (!resized || drawn)) {
                locatePending = false
                // 启动与布局变化均在遮罩下直接应用定位按钮的最终视角。
                if (toolsVisible) {
                    returnToCurrentLocation(animate = false)
                    checkStartupView = startup
                }
            } else if (drawn && toolsVisible && !mapTouching && SystemClock.uptimeMillis() - lastMapTouchAt >= kFollowResumeMillis) {
                // 首次定位后核对实际出图的视角。遮罩下最多补一次，不因读数异常延长启动。
                if (checkStartupView && pendingLocation == null && lastMapTouchAt == 0L && viewChanged(map)) {
                    returnToCurrentLocation(animate = false)
                } else {
                    followLatest()
                }
                checkStartupView = false
            }
            if (drawn && revision == followRevision) {
                if (startup && toolsVisible && !mapTouching && lastMapTouchAt == 0L) {
                    verifyViewUntil = SystemClock.uptimeMillis() + kFirstFixTimeout
                }
                return true
            }
            if (firstFrame < 0L || count < firstFrame || revision != followRevision) {
                revision = followRevision
                firstFrame = count
                requestedFrame = -1L
            }
            requestFrame(map, count)
            false
        }.getOrElse {
            Log.w(kLogTag, "无法读取底图渲染帧，按托管窗口提交状态恢复显示", it)
            true
        }

        /** 静止的地图按需绘制，每收到一帧再请求下一帧。 */
        private fun requestFrame(map: Any, count: Long) {
            if (requestedFrame == count) return
            requestedFrame = count
            map.javaClass.getMethod("requestMapRender").invoke(map)
        }
    }

    private fun syncMapTime(map: Any, waitForRender: Boolean = false): Boolean =
        runCatching {
            val time = if (dark) 1 else 0
            // false 读取目标样式，true 读取当前样式。保留地图类型和图层状态，仅替换 MAPVIEW_TIME。
            fun style(name: String, now: Boolean = false) =
                map.javaClass.getMethod(name, Boolean::class.javaPrimitiveType).invoke(map, now) as Int
            if (style("getMapTime") != time) {
                val int = Int::class.javaPrimitiveType
                map.javaClass.getMethod("setMapModeAndStyle", int, int, int)
                    .invoke(map, style("getMapMode"), time, style("getMapModeState"))
                return false
            }
            !waitForRender || style("getMapTime", now = true) == time
        }.getOrElse {
            Log.w(kLogTag, "同步高德底图日夜模式失败", it)
            true // 旧版引擎不支持样式查询时，仍可按原来的帧数放行。
        }

    /** 搜索、设置和定位同步显隐，仅在状态发生变化时跨过 JNI。 */
    private fun setToolsVisible(visible: Boolean) {
        if (toolsVisible == visible) return
        toolsVisible = visible
        updateHomeTasks()
        for (view in buttons) view.visibility = if (visible) View.VISIBLE else View.GONE
        Native.publishInt(Channel.CARD, CardKey.MAP_HOME, if (visible) 1 else 0)
    }

    private fun updateHomeTasks() {
        main.removeCallbacks(followTick)
        main.removeCallbacks(onHomeReady)
        if (toolsVisible && foreground) {
            // 从搜索返回时先提交首页第一帧，再校正地图。普通弹层关闭无需重新定位。
            if (accountPending || pendingLocation != null) main.post(onHomeReady)
            main.postDelayed(followTick, kFollowTickMillis)
        } else {
            updateGesture(false)
            mapTouching = false
        }
    }

    /** 独立账号窗口可能在二级页发起，回到首页再核对。其余变化由账号监听器通知。 */
    fun refreshPhoneAccount() {
        accountPending = true
        if (foreground && toolsVisible && !main.hasCallbacks(onHomeReady)) main.post(onHomeReady)
    }

    private val retryLookup = Runnable {
        nextLookup = 0L
        sync()
    }

    /** 仅在首页查控件。已找到的控件直接复用，未挂载时限频重试，进入搜索或导航时不遍历页面。 */
    private fun findHomeViews(root: View, now: Long) {
        nextLookup = now + kPanelRetryMillis
        if (home?.isAttachedToWindow != true) {
            home = findView(root, kHomeContent)
            panel = null
            searchBar = null
            searchBg = null
            panelCollapsed = false
        }
        val content = home ?: return
        if (panel?.isAttachedToWindow != true) {
            panel = content.findViewById(quickServiceId) ?: findView(content, kQuickService)
            panelCollapsed = false
        }
        if (searchBg?.isAttachedToWindow != true) searchBg = content.findViewById(searchId)
        if (searchBg == null && searchBar?.isAttachedToWindow != true) searchBar = findView(content, kSearchBar)
        if (tabBar?.isAttachedToWindow != true) tabBar = findView(root, kTabBar)
        if (widgets?.isAttachedToWindow != true) widgets = findView(root, kWidgetContainer)
    }

    private fun sync() {
        val root = decor ?: return
        if (buttons.isEmpty()) return
        if (!homeOnTop && (lastPage.get() != null || navi?.isNavigating == true)) {
            setToolsVisible(false)
            if (home?.isAttachedToWindow == false) {
                home = null
                panel = null
                searchBg = null
                searchBar = null
                tabBar = null
                widgets = null
            }
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now >= nextLookup) {
            findHomeViews(root, now)
        } else if (homeOnTop && (home?.isAttachedToWindow != true || !readyLogged) && !main.hasCallbacks(retryLookup)) {
            // 进场布局可能只触发一次绘制。若本次限频跳过，补查一次，避免静止时找不到搜索入口。
            main.postAtTime(retryLookup, nextLookup)
        }
        val content = home
        if (content == null || !content.isAttachedToWindow) {
            setToolsVisible(false)
            return
        }
        // 仅检查引用，避免高德主动把首页面板重新显示。
        panel?.let {
            if (it.visibility != View.GONE) {
                it.visibility = View.GONE
                panelCollapsed = false
            }
        }
        tabBar?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
        widgets?.let { if (it.visibility != View.GONE) it.visibility = View.GONE }
        collapsePanel()
        setToolsVisible(homeOnTop && !carLinkVisible && content.isShown)
        if (!readyLogged && tabBar != null && widgets != null && panelCollapsed) {
            readyLogged = true
            if (toolsVisible && !main.hasCallbacks(onHomeReady)) main.post(onHomeReady)
            Log.i(kLogTag, "首页已精简：地图全屏，保留搜索、设置与定位按钮")
        }
    }

    /**
     * 地图首页回到当前位置的统一入口。新功能直接调用此方法，视角与右下角定位按钮一致。
     * @param animate 启动和布局遮罩下传 false，直接应用相同的最终视角。
     */
    fun returnToCurrentLocation(animate: Boolean = true) {
        if (!homeOnTop || mapTouching) return
        verifyViewUntil = 0L
        pendingLocation = if (animate) LocateTransition.ANIMATED else LocateTransition.IMMEDIATE
        lastMapTouchAt = 0L
        if (toolsVisible) followLatest()
    }

    private fun cancelLocation() {
        pendingLocation = null
        verifyViewUntil = 0L
    }

    /** 导航状态可能晚于首页切换，定位点也可能尚不可用。保留请求交给下次首页跟随，拖图时取消。 */
    private fun followLatest() {
        val root = decor ?: return
        if (!foreground || !toolsVisible || !homeOnTop || root.width <= 0 || root.height <= 0 ||
            home?.isShown != true || navi?.isNavigating == true) return
        val transition = pendingLocation
        runCatching {
            val map = mapTool.getMethod("getMapView").invoke(null) ?: return
            // 冷启动和退回首页时高德会异步恢复旧样式。复用首页跟随检查，在定位不可用时也能校正。
            syncMapTime(map)
            if (transition == null && map.javaClass.getMethod("isInMapAnimation").invoke(map) == true) return
            val point = latestPoint() ?: return
            val x = point.javaClass.getField("x").getInt(point)
            val y = point.javaClass.getField("y").getInt(point)
            if (x == 0 && y == 0) return

            // 首页原生定位跟随会把车标拉到隐藏的底部面板上方。沿用手动拖图后的
            // 自由浏览模式，让高德继续画实时车标，只有桌面负责移动地图。
            val manager = mapTool.getMethod("getMapManager").invoke(null) ?: return
            val overlays = manager.javaClass.getMethod("getOverlayManager").invoke(manager) ?: return
            val layer = overlays.javaClass.getMethod("getGpsLayer").invoke(overlays) ?: return
            val integer = Int::class.javaPrimitiveType!!
            if (layer.javaClass.getMethod("getShowMode").invoke(layer) != kGpsNormal) {
                layer.javaClass.getMethod("setShowMode", integer).invoke(layer, kGpsNormal)
            }

            // 高德的投影已经包含留白、缩放和旋转，读写都用卡片内的屏幕坐标。
            val targetX = root.width / 2
            val targetY = topInset + (root.height - topInset - bottomInset) * 2 / 3
            if (transition == null) {
                val screen = map.javaClass.getMethod("getP20ToScreenPoint", integer, integer)
                    .invoke(map, x, y) as? PointF ?: return
                if (!screen.x.isFinite() || !screen.y.isFinite()) return
                val dx = screen.x - targetX
                val dy = screen.y - targetY
                if (kotlin.math.abs(dx) <= kFollowPixels && kotlin.math.abs(dy) <= kFollowPixels) return
                // 回中数秒后网络定位可能稍有修正。始终对照屏幕锚点，实际位移仍可累积。
                if (dx * dx + dy * dy <= kStationaryDriftPixels * kStationaryDriftPixels && !isLocationMoving()) return
                map.javaClass.getMethod("setMapCenterScreen", integer, integer, integer, integer)
                    .invoke(map, x, y, targetX, targetY)
            } else {
                map.javaClass.getMethod("clearAllAnimation").invoke(map)
                val animate = transition == LocateTransition.ANIMATED && ValueAnimator.areAnimatorsEnabled()
                restoreView(map, x, y, targetX, targetY, animate)
                pendingLocation = null
            }
            followRevision++
            val now = SystemClock.uptimeMillis()
            if (transition != null || now - followLoggedAt >= 2000L) {
                followLoggedAt = now
                Log.i(kLogTag, "首页跟随定位 目标 $targetX,$targetY ${transition ?: "TRACK"}")
            }
        }.onFailure { Log.w(kLogTag, "无法跟随首页定位", it) }
    }

    /** 首次定位也可能晚于遮罩。车标已经在锚点时，仍要恢复被覆盖的缩放和角度。 */
    private fun startupViewChanged(now: Long): Boolean {
        if (now >= verifyViewUntil || pendingLocation != null || !homeOnTop || navi?.isNavigating == true) return false
        return runCatching {
            val map = mapTool.getMethod("getMapView").invoke(null) ?: return false
            map.javaClass.getMethod("isInMapAnimation").invoke(map) != true && viewChanged(map)
        }.getOrDefault(false)
    }

    private fun viewChanged(map: Any): Boolean = runCatching {
        fun read(name: String) = map.javaClass.getMethod(name).invoke(map) as Float
        val zoom = read("getPreciseLevel")
        val angle = read("getMapAngle")
        val pitch = read("getCameraDegree")
        val changed = kotlin.math.abs(zoom - kHomeZoom) > 0.01f ||
            kotlin.math.abs(Math.IEEEremainder(angle.toDouble(), 360.0)) > 0.1 || kotlin.math.abs(pitch) > 0.1f
        if (changed) Log.i(kLogTag, "定位视角被覆盖 缩放=$zoom 朝向=$angle 俯角=$pitch")
        changed
    }.getOrElse {
        verifyViewUntil = 0L
        Log.w(kLogTag, "无法核对首页定位视角", it)
        false
    }

    /** 定位动画和直接回位使用同一地图中心、缩放、朝向和俯角。 */
    private fun restoreView(map: Any, x: Int, y: Int, targetX: Int, targetY: Int, animate: Boolean) {
        val int = Int::class.javaPrimitiveType
        val float = Float::class.javaPrimitiveType
        val center = runCatching { locateCenter(map, x, y, targetX, targetY) }
            .onFailure { Log.w(kLogTag, "无法反算定位中心，改用屏幕坐标定位", it) }.getOrNull()
        if (animate && center != null) {
            runCatching {
                map.javaClass.getMethod("addMapAnimation", int, float, int, int, int, int)
                    .invoke(map, kLocateMillis, kHomeZoom, 0, 0, center.x, center.y)
                return
            }.onFailure { Log.w(kLogTag, "定位动画不可用，直接恢复默认视角", it) }
        }
        map.javaClass.getMethod("setMapStatus", int, int, float, float, float)
            .invoke(map, center?.x ?: x, center?.y ?: y, kHomeZoom, 0f, 0f)
        if (center == null) {
            map.javaClass.getMethod("setMapCenterScreen", int, int, int, int).invoke(map, x, y, targetX, targetY)
        }
    }

    /** 在独立地图状态中按最终视角反算中心，避免在上一个缩放级别的投影中计算偏移。 */
    private fun locateCenter(map: Any, x: Int, y: Int, targetX: Int, targetY: Int): Point {
        val int = Int::class.javaPrimitiveType
        val float = Float::class.javaPrimitiveType
        val engine = map.javaClass.getMethod("getGLMapEngine").invoke(map)
        val id = map.javaClass.getMethod("getEngineID").invoke(map)
        val state = checkNotNull(engine.javaClass.getMethod("getNewMapState", int).invoke(engine, id))
        val anchor = Point()
        try {
            val type = state.javaClass
            type.getMethod("setMapZoomer", float).invoke(state, kHomeZoom)
            type.getMethod("setMapAngle", float).invoke(state, 0f)
            type.getMethod("setCameraDegree", float).invoke(state, 0f)
            type.getMethod("setMapGeoCenter", int, int).invoke(state, x, y)
            type.getMethod("recalculate").invoke(state)
            type.getMethod("screenToP20Point", float, float, Point::class.java)
                .invoke(state, targetX.toFloat(), targetY.toFloat(), anchor)
        } finally {
            state.javaClass.getMethod("recycle").invoke(state)
        }
        // 与高德 setMapCenterScreen 相同，中心反向平移锚点相对定位点的偏差。
        return Point(x + (x - anchor.x), y + (y - anchor.y))
    }

    /** 无定位时高德的地图工具会退回地图中心，计算距离必须直接读取定位服务。 */
    fun currentMapLocation(): MapPosition? {
        if (activity.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED ||
            activity.getSystemService(LocationManager::class.java)?.isLocationEnabled != true) return null
        val service = Class.forName("com.amap.AppInterfaces").getMethod("getLocationService").invoke(null)
        val fix = service.javaClass.getMethod("getLatestLocation", Int::class.javaPrimitiveType)
            .invoke(service, 0) ?: return null
        val lon = fix.javaClass.getMethod("getLongitude").invoke(fix) as Double
        val lat = fix.javaClass.getMethod("getLatitude").invoke(fix) as Double
        return MapPosition(lon, lat).takeIf { it.valid }
    }

    private fun latestPoint(): Any? = runCatching {
        val manager = Class.forName("com.autonavi.wing.BundleServiceManager").getMethod("getInstance").invoke(null)
        val toolClass = Class.forName("com.amap.bundle.maptool.IMapToolService")
        val tool = manager.javaClass.getMethod("getBundleService", Class::class.java).invoke(manager, toolClass)
        tool.javaClass.getMethod("getMapPointFromLatestLocation").invoke(tool)
    }.getOrNull()

    /** 仅在小幅偏移时检查定位速度，行驶时沿用原来的跟随阈值。 */
    private fun isLocationMoving(): Boolean = runCatching {
        val service = Class.forName("com.amap.AppInterfaces").getMethod("getLocationService").invoke(null)
        val fix = service.javaClass.getMethod("getLatestLocation").invoke(service) ?: return false
        val speed = fix.javaClass.getMethod("getSpeed").invoke(fix) as Float
        val kmh = fix.javaClass.getMethod("isSpeedKmh").invoke(fix) == true
        speed.isFinite() && (if (kmh) speed / 3.6f else speed) >= 0.5f
    }.getOrDefault(false)

    /** 把首页服务面板切到收起状态，让高德按"地图在前台"刷新控件位置与搜索栏状态。 */
    private fun collapsePanel() {
        val target = panel ?: return
        if (panelCollapsed) {
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now - panelTriedAt < kPanelRetryMillis) {
            return
        }
        panelTriedAt = now
        runCatching {
            val stateClass = Class.forName(kPanelState)
            val collapsed = stateClass.getDeclaredField(kPanelCollapsed).get(null)
            val current = target.javaClass.getMethod("getPanelState").invoke(target)
            if (current == collapsed) {
                panelCollapsed = true
                return
            }
            val changed = target.javaClass.getMethod("setPanelState", stateClass, Boolean::class.javaPrimitiveType)
                .invoke(target, collapsed, true) as? Boolean
            if (changed != false) {
                panelCollapsed = true
            }
        }.onFailure { Log.w(kLogTag, "无法收起首页服务面板", it) }
    }

    /** 通过高德自己的搜索栏打开搜索主页，保留它的历史、热词和结果页。 */
    private fun openSearch() {
        if (searchBg?.isAttachedToWindow != true) {
            decor?.let { findHomeViews(it, SystemClock.uptimeMillis()) }
        }
        val bg = searchBg
        if (bg != null && bg.performClick()) {
            return
        }
        val bar = searchBar?.takeIf { it.isAttachedToWindow }
            ?: home?.let { findView(it, kSearchBar) }?.also { searchBar = it } ?: return
        runCatching {
            // startSearchHomePage 声明在父类 BaseSearchBar 上。
            val method = bar.javaClass.getMethod("startSearchHomePage")
            method.invoke(bar)
        }.onFailure { Log.w(kLogTag, "无法打开高德搜索", it) }
    }

    /** 地图偏好在卡片内打开，账号验证由高德的独立窗口处理。 */
    fun openSetting(setting: MapSetting): Boolean {
        if (!toolsVisible || home?.isShown != true || CarLinkHook.isShowing()) return false
        return runCatching {
            when (setting) {
                MapSetting.PHONE_ACCOUNT -> phoneAccount.open(activity)
                MapSetting.PHONE_LOGOUT -> phoneAccount.logout()
                MapSetting.CAR_ACCOUNT -> check(CarLinkHook.show())
                // 17.06 的 carlist 已下线。车辆选择页在没有车牌时自行转入添加车辆。
                MapSetting.PLATE -> openScheme("ajx?path=path://amap_bundle_carowner/src/car_owner/select_page/CarSelectViewController.page.js")
                MapSetting.SKIN -> openScheme("dialect/home?tab=skin")
                MapSetting.VOICE -> openScheme("dialect/home?tab=ip")
                MapSetting.LAYERS -> openScheme("setting/layer?isDialogPage=true")
                MapSetting.DAY, MapSetting.NIGHT, MapSetting.SYSTEM -> {
                    HostedNavi.setAppearance(setting)
                    onAppearanceChanged(HostedNavi.syncAppearance(activity.resources.configuration, notifyPage = true))
                }
            }
        }.onFailure { Log.w(kLogTag, "${setting.title}不可用 ${it.javaClass.simpleName}") }.isSuccess
    }

    private fun openScheme(path: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("amapuri://$path"))
        mapTool.getMethod("startScheme", Intent::class.java).invoke(null, intent)
    }

    /**
     * 地图悬浮图标按钮：透明底、高德原生样式图标，只保留按下时的透明度与缩放反馈。
     * @param glyph 图标类型
     * @param description 无障碍说明
     * @param click 点击动作
     */
    private fun iconButton(glyph: MapGlyph, description: String, click: () -> Unit): ImageView {
        val view = MapIconButton(activity, glyph)
        view.contentDescription = description
        view.setOnClickListener { click() }
        return view
    }

    /** 透明底图标按钮：按 24 栅格绘制白色图标与淡阴影，中心图标约 55px，按下时略微缩小并变淡。 */
    private class MapIconButton(context: Context, private val glyph: MapGlyph) : ImageView(context) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#66000000")
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        init {
            background = null
            scaleType = ScaleType.FIT_CENTER
            isClickable = true
            isFocusable = true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val side = width.coerceAtMost(height).toFloat()
            val icon = side * 0.625f
            canvas.save()
            canvas.translate((width - icon) / 2f, (height - icon) / 2f)
            canvas.scale(icon / 24f, icon / 24f)
            drawGlyph(canvas, halo, true)
            drawGlyph(canvas, ink, false)
            canvas.restore()
        }

        private fun drawGlyph(canvas: Canvas, paint: Paint, outline: Boolean) {
            paint.strokeWidth = if (outline) 4.0f else 2.05f
            when (glyph) {
                MapGlyph.SEARCH -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawCircle(9.6f, 9.6f, 6.3f, paint)
                    canvas.drawLine(14.1f, 14.1f, 20.8f, 20.8f, paint)
                }
                MapGlyph.LOCATE -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawCircle(12f, 12f, 5.8f, paint)
                    canvas.drawLine(12f, 1.9f, 12f, 4.6f, paint)
                    canvas.drawLine(12f, 19.4f, 12f, 22.1f, paint)
                    canvas.drawLine(1.9f, 12f, 4.6f, 12f, paint)
                    canvas.drawLine(19.4f, 12f, 22.1f, 12f, paint)
                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(12f, 12f, if (outline) 3.1f else 2.1f, paint)
                }
            }
        }

        override fun setPressed(pressed: Boolean) {
            super.setPressed(pressed)
            alpha = if (pressed) 0.55f else 1f
            val scale = if (pressed) 0.9f else 1f
            scaleX = scale
            scaleY = scale
        }
    }

    /** 地图操作图标。 */
    private enum class MapGlyph { SEARCH, LOCATE }

    /** 取高德资源里的视图 id（合并包的资源表就是高德的，按名字查）。 */
    private fun id(name: String): Int = activity.resources.getIdentifier(name, "id", activity.packageName)

    /** 按类名在视图树里找一个视图。 */
    private fun findView(root: View, className: String): View? {
        if (root.javaClass.name == className) {
            return root
        }
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) {
                findView(root.getChildAt(index), className)?.let { return it }
            }
        }
        return null
    }

}
