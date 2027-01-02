package dev.deepal.desktop.shell

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.deepal.desktop.core.Appearance
import dev.deepal.desktop.vehicle.VehicleService

private const val kNaviTag = "HostedNavi" // 日志标签
private const val kPollMillis = 1500L // 导航状态轮询间隔
private const val kStartAttempts = 8 // 起导航的最大重试次数（首页要几秒才建好，太早调会被丢掉）
private const val kAutoReturnMillis = 10_000L // 拖动/缩放/全览后回到跟随视角的等待
private const val kCarNaviPage = "AjxRouteCarNaviPage" // 高德驾车导航页（CarNaviPage.page.js 的宿主页）
private const val kAmapPageUtil = "com.autonavi.map.fragmentcontainer.page.utils.AMapPageUtil"
private const val kNaviModeKey = "NaviModeSet" // 高德 17.06 的 DriveAjxSpUtils 与驾车 AJX 页面共用
private const val kNaviDay = 17 // 16 是按日出日落自动切换
private const val kNaviNight = 18
private const val kLegacyMusicMixKey = "TTSMixedMusicMode" // 旧版布尔开关
private const val kMusicMixKey = "TTSMixedMusicModeNew"
private const val kKeepMusicPlaying = 2 // 高德 17.06 播报时不申请音频焦点，保留歌曲音量

/**
 * 托管高德导航页的直通控制：导航画面完全用高德自己的 CarNaviPage（转向面板、底部栏、回车位、
 * 车道级、Lottie 都是它自己画），桌面负责同步外观、程序化起导航、处理弹窗和跟踪导航状态。
 *
 * 起导航走原版 `DriveManager.d(activity, bundle, null, end, isSimulate=false, false, null, 0)`：
 * 原版 `IDriveNaviService.startNavi` 最后也是调它，但会先查设备 GPS、起点用调用方传的 POI；
 * 这里起点传空让高德用它自己定位服务里的最新位置（宿主定位与高德内部定位会差几百米，
 * 用宿主的起点会出现"请回到规划路线上"，偏离路线时车道级也不会进）。
 * 首次进入导航高德会弹"驾车导航使用提示"（AJX 自绘，窗口里没有 TextView 可点），
 * 栈顶是权限提示页时按按钮在弹窗里的固定位置注入一次点击。
 */
internal class HostedNavi(private val activity: Activity, private val decor: View) {
    companion object {
        /**
         * 托管界面启动前补齐合并包可能缺失的记录，并在首次播报前配置导航混音：
         * 1. 原版隐私门 `PermissionManager.b()` 还读 SharedPreferences 里的 `versionName`（要求 ≥ 10.73.0），
         *    合并包早先用桌面的 1.0 装过会把它写成 1.0，这里纠正成当前包的版本；
         * 2. 权限通过后 `StorageUtil.f()==-1` 会去申请存储权限并弹引导页，先按 `StorageUtil.g(true)` 登记。
         */
        fun prepare(context: Context) {
            ensurePrivacyVersion(context)
            ensureStorageReady()
            suppressShortcutPrompt()
            configureVoiceMix()
            // 首页先于 onResume 读取外观偏好。让首个地图样式和页面一起跟随系统。
            prefs("sp_appearance_config") { prefs ->
                if (prefs.getInt("darkModeSwitch", 0) != 1 || prefs.getInt("defaultMode_local", -1) != 2) {
                    prefs.edit().putInt("darkModeSwitch", 1).putInt("defaultMode_local", 2).apply()
                }
            }
        }

        /** 驾车页创建时会先迁移旧开关，必须同时清掉旧值，避免把“不干预音乐”覆盖成暂停或压低音量。 */
        private fun configureVoiceMix() {
            prefs { prefs ->
                if (prefs.getInt(kMusicMixKey, -1) == kKeepMusicPlaying && !prefs.contains(kLegacyMusicMixKey)) {
                    return@prefs
                }
                prefs.edit().remove(kLegacyMusicMixKey).putInt(kMusicMixKey, kKeepMusicPlaying).apply()
            }
        }

        private fun prefs(name: String = "SharedPreferences", builder: (android.content.SharedPreferences) -> Unit) {
            runCatching {
                val prefType = Class.forName("com.amap.bundle.mapstorage.MapSharePreference")
                val pref = prefType.getConstructor(String::class.java).newInstance(name)
                val prefs = prefType.getMethod("sharedPrefs").invoke(pref) as android.content.SharedPreferences
                builder(prefs)
            }.onFailure { Log.w(kNaviTag, "读写高德 SharedPreferences 失败", it) }
        }

        /** 普通地图页走高德的页面主题，驾车页另读独立的日夜设置。 */
        fun syncAppearance(config: Configuration, notifyPage: Boolean) {
            val dark = Appearance.isDark(config)
            syncDayNight(dark, notifyPage)
            runCatching {
                // 17.06 的 PageFrameworkSettings.a 为进程内 UI_MODE，0 浅色、1 深色、2 跟随系统。
                val type = Class.forName("com.autonavi.bundle.pageframework.ui.PageFrameworkSettings")
                val settings = type.getMethod("a").invoke(null)
                val field = type.getField("a")
                val mode = if (dark) 1 else 0
                if (field.getInt(settings) == mode) return
                field.setInt(settings, mode)
                if (notifyPage) {
                    val page = visibleTopPage() ?: return
                    page.javaClass.getMethod("refreshThemeAndMode", Configuration::class.java).invoke(page, config)
                }
            }.onFailure { Log.w(kNaviTag, "同步高德页面主题失败", it) }
        }

        private val ajx by lazy { Class.forName("com.autonavi.minimap.ajx3.Ajx") }
        private val ajxInstance by lazy { ajx.getMethod("l") }
        private val ajxBroadcast by lazy { ajx.getMethod("d", String::class.java, Array<Any>::class.java) }

        /** 进程内通知托管页面，不经过系统广播。 */
        private fun notifyAjx(event: String, vararg values: Any) {
            runCatching {
                ajxBroadcast.invoke(ajxInstance.invoke(null), event, values)
            }.onFailure { Log.w(kNaviTag, "通知高德页面失败 $event", it) }
        }

        /** 首次开页从偏好读取，已在引导时通知高德立即重读并联动底图和面板。 */
        private fun syncDayNight(dark: Boolean, notifyPage: Boolean) {
            val mode = if (dark) kNaviNight else kNaviDay
            prefs { prefs ->
                if (prefs.getInt(kNaviModeKey, 0) == mode) return@prefs
                prefs.edit().putInt(kNaviModeKey, mode).apply()
                if (notifyPage) notifyAjx("deepal.desktop.appearance")
            }
        }

        private fun ensurePrivacyVersion(context: Context) {
            prefs { prefs ->
                val current = prefs.getString("versionName", null)
                val appVersion = runCatching {
                    context.packageManager.getPackageInfo(context.packageName, 0).versionName
                }.getOrNull() ?: return@prefs
                if (current != appVersion) {
                    prefs.edit().putString("versionName", appVersion).commit()
                    Log.i(kNaviTag, "已记录隐私同意版本 $current -> $appVersion")
                }
            }
        }

        /**
         * 高德首次进入首页会在后台请求固定桌面快捷方式，系统会让原厂桌面弹出确认页
         * （无内容、只剩左上角 BACK 的粉色页），正好盖住同时弹出的位置权限页。
         * 车机桌面不需要这个快捷方式，提前标记为已展示，高德就不会再请求。
         */
        private fun suppressShortcutPrompt() {
            prefs { prefs ->
                if (!prefs.getBoolean("shortCutHasShown", false)) {
                    prefs.edit().putBoolean("shortCutHasShown", true).commit()
                    Log.i(kNaviTag, "已跳过添加桌面快捷方式")
                }
            }
        }

        private fun ensureStorageReady() {
            runCatching {
                val storage = Class.forName("com.amap.bundle.blutils.StorageUtil")
                if (storage.getMethod("f").invoke(null) as? Int == -1) {
                    storage.getMethod("g", Boolean::class.javaPrimitiveType).invoke(null, true)
                    Log.i(kNaviTag, "已登记存储状态")
                }
            }.onFailure { Log.w(kNaviTag, "登记存储状态失败", it) }
        }

        private val pageUtil by lazy {
            runCatching { Class.forName(kAmapPageUtil) }.getOrNull()
        }

        private val visibleTopPageMethod by lazy {
            runCatching { pageUtil?.getMethod("getVisibleTopPage") }.getOrNull()
        }

        /** 取得当前可见页面，供托管层同步外观和页面安全区。 */
        fun visibleTopPage(): Any? = runCatching { visibleTopPageMethod?.invoke(null) }.getOrNull()

        private val mvpContextMethod by lazy {
            pageUtil?.getMethod("getMVPActivityContext")
        }

        private val topPageClassMethod by lazy {
            pageUtil?.getMethod("getTopPageClass")
        }

        /** 高德页面栈顶的页面类名；拿不到时返回空串。 */
        fun topPageClass(): String = try {
            val result = topPageClassMethod?.invoke(null)
            (result as? Class<*>)?.name ?: result?.javaClass?.name ?: ""
        } catch (_: Throwable) {
            ""
        }

        /** 高德自己的导航状态（`IDriveNaviService.isInNavigation`）。 */
        fun isInNavigation(): Boolean = runCatching {
            val manager = Class.forName("com.autonavi.wing.BundleServiceManager").getMethod("getInstance").invoke(null)
            val service = manager.javaClass.getMethod("getBundleService", Class::class.java)
                .invoke(manager, Class.forName("com.amap.bundle.drive.api.IDriveNaviService")) ?: return false
            service.javaClass.getMethod("isInNavigation").invoke(service) as? Boolean == true
        }.getOrDefault(false)
    }

    private val main = Handler(Looper.getMainLooper())
    private val laneCamera = HostedLaneCamera(activity)
    private var navigationObserver: AutoCloseable? = null
    private var attached = false // 已接管托管 Activity
    private var navigating = false // 栈顶是高德导航页
    private var pending: Triple<Double, Double, String>? = null // 等待发起的导航（终点经纬度与名称）
    private var attempts = 0 // 剩余重试次数
    private var consentTaps = 0 // 已注入的同意点击次数，避免误点别的提示页
    private var lastTouchAt = 0L // 最近一次触摸时刻，拖动地图期间不自动回正
    private var detachedSince = 0L // 进入自由浏览/全览视角的时刻，0 表示处于跟随视角
    private val viewIds = HashMap<String, Int>() // 资源表不随导航页面切换，成功的名称查找只做一次
    private val views = HashMap<String, View>() // 高德导航页控件缓存
    private val missingUntil = HashMap<String, Long>() // 控件尚未创建时的重找时刻
    private val poll = object : Runnable {
        override fun run() {
            if (!attached) return
            tick()
            main.postDelayed(this, kPollMillis)
        }
    }

    /** 开始接管托管 Activity。 */
    fun attach() {
        attached = true
        laneCamera.attach()
        (activity.application as? HostedMapStartup)?.pinNavigation()
        if (navigationObserver == null) {
            navigationObserver = runCatching { (activity.application as? HostedMapStartup)?.observeNavigation() }
                .onFailure { Log.w(kNaviTag, "高德导航监听不可用", it) }.getOrNull()
        }
        main.removeCallbacks(poll)
        main.postDelayed(poll, kPollMillis)
    }

    /** 托管 Activity 销毁：撤下轮询。 */
    fun detach() {
        attached = false
        laneCamera.detach()
        navigationObserver?.close()
        navigationObserver = null
        main.removeCallbacksAndMessages(null)
        pending = null
        navigating = false
        views.clear()
        missingUntil.clear()
    }

    /** 托管界面收到触摸：记录时刻，拖动/缩放地图期间不强制回到跟随视角。 */
    fun onTouch(action: Int) {
        when (action and MotionEvent.ACTION_MASK) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_MOVE,
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> lastTouchAt = SystemClock.uptimeMillis()
        }
    }

    /** 是否正在高德导航页。 */
    val isNavigating: Boolean get() = navigating

    /**
     * 在托管的高德里发起驾车导航。首页还没建好时高德会丢弃请求，所以轮询重试直到导航页出现。
     * @param lon 终点经度
     * @param lat 终点纬度
     * @param name 终点名称
     */
    fun start(lon: Double, lat: Double, name: String): Boolean {
        if (!attached) return false
        pending = Triple(lon, lat, name)
        attempts = kStartAttempts
        consentTaps = 0
        detachedSince = 0L
        dismissQuickLogin()
        startNavi(lon, lat, name)
        return true
    }

    /** 结束导航：调高德自己的 finishNavi，导航页退出后回到首页。 */
    fun stop(): Boolean {
        pending = null
        return runCatching {
            val manager = Class.forName("com.autonavi.wing.BundleServiceManager").getMethod("getInstance").invoke(null)
            val service = manager.javaClass.getMethod("getBundleService", Class::class.java)
                .invoke(manager, Class.forName("com.amap.bundle.drive.api.IDriveNaviService")) ?: return false
            service.javaClass.getMethod("finishNavi").invoke(service)
            true
        }.getOrDefault(false)
    }

    private fun tick() {
        val top = topPageClass()
        val inNavi = top.contains(kCarNaviPage)
        if (inNavi != navigating) {
            navigating = inNavi
            if (inNavi) (activity.application as? HostedMapStartup)?.pinNavigation()
            // 导航控件会间接持有整个页面和车道级图层；退出就释放，下一次从新页面查找。
            views.clear()
            missingUntil.clear()
            detachedSince = 0L
            Log.i(kNaviTag, if (inNavi) "进入高德导航页" else "离开高德导航页")
        }
        if (inNavi) {
            syncFollow()
            // 行程条会随全览和布局重建，沿用导航轮询补发最新快照。页面只在读数变化时重绘。
            val energy = VehicleService.navigationEnergy
            notifyAjx("deepal.desktop.energy", energy?.soc ?: -1, energy?.percentPerKm ?: -1.0)
        }
        val request = pending ?: return
        if (inNavi || isInNavigation()) {
            pending = null
            return
        }
        if (attempts <= 0) {
            pending = null
            Log.w(kNaviTag, "起导航失败：导航页未出现")
            return
        }
        attempts--
        clickConsentButton()
        tapConsentIfPending(top)
        dismissQuickLogin()
        startNavi(request.first, request.second, request.third)
    }

    /**
     * 高德在拖动/缩放地图或全览后会停在自由浏览视角，车标随位置移动而地图不再翻页；
     * 一段时间没有触摸后点回“继续导航/退出全览”，恢复车随图动的跟随视角。
     */
    private fun syncFollow() {
        val continueView = pageView("car_projection_continue_navi")?.takeIf { it.isShown }
        val detached = continueView ?: pageView("car_projection_exit_preview")?.takeIf { it.isShown }
        val now = SystemClock.uptimeMillis()
        if (detached == null) {
            detachedSince = 0L
            return
        }
        if (detachedSince == 0L) {
            detachedSince = now
            return
        }
        if (now - maxOf(lastTouchAt, detachedSince) < kAutoReturnMillis) return
        if (continueView == null) tapPage(detached) else detached.performClick()
        detachedSince = 0L
        Log.i(kNaviTag, "已自动回到跟随视角")
    }

    /** 按资源名取高德导航页控件并缓存；控件脱离窗口后重找。 */
    private fun pageView(name: String): View? {
        views[name]?.let {
            if (it.isAttachedToWindow) return it
            views.remove(name)
        }
        val now = SystemClock.uptimeMillis()
        if (now < (missingUntil[name] ?: 0L)) return null
        val id = viewIds[name] ?: activity.resources.getIdentifier(name, "id", activity.packageName)
            .also { if (it != 0) viewIds[name] = it }
        if (id == 0) {
            missingUntil[name] = now + 5000L
            return null
        }
        val view = decor.findViewById<View>(id)
        if (view == null) {
            missingUntil[name] = now + 1000L
        } else {
            missingUntil.remove(name)
            views[name] = view
        }
        return view
    }

    /** “退出全览”只认真实触摸：按控件中心向页面根视图派发一次点击。 */
    private fun tapPage(view: View): Boolean {
        val location = IntArray(2).also { view.getLocationInWindow(it) }
        val origin = IntArray(2).also { decor.getLocationInWindow(it) }
        val x = (location[0] - origin[0] + view.width / 2).toFloat()
        val y = (location[1] - origin[1] + view.height / 2).toFloat()
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(now, now + 60L, MotionEvent.ACTION_UP, x, y, 0)
        return try {
            decor.dispatchTouchEvent(down)
            decor.dispatchTouchEvent(up)
            true
        } catch (error: Throwable) {
            Log.w(kNaviTag, "点击全览退出按钮失败", error)
            false
        } finally {
            down.recycle()
            up.recycle()
        }
    }

    /** 调原版 DriveManager.d 起真实导航；PageBundle 的键名与原版 startNavi 一致。 */
    private fun startNavi(lon: Double, lat: Double, name: String) {
        runCatching {
            val poiFactory = Class.forName("com.amap.bundle.datamodel.poi.POIFactory")
            val geoPoint = Class.forName("com.autonavi.common.model.GeoPoint").getConstructor(
                Double::class.javaPrimitiveType, Double::class.javaPrimitiveType).newInstance(lon, lat)
            val poiClass = Class.forName("com.autonavi.common.model.POI")
            val end = poiFactory.getMethod("createPOI", String::class.java, geoPoint.javaClass).invoke(poiFactory, name, geoPoint)
            val bundle = Class.forName("com.autonavi.common.PageBundle").getDeclaredConstructor().newInstance()
            val drive = Class.forName("com.amap.bundle.drive.entrance.DriveManager")
            // a(bundle, IsSimNavi, NaviFlags, NaviMethod, Route, 起点, 途经, 终点, isOfflinePlan, tipNaviFlag)
            drive.getMethod("a", bundle.javaClass, Boolean::class.javaPrimitiveType, Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Class.forName("com.autonavi.jni.ae.route.route.Route"), poiClass, List::class.java,
                poiClass, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                .invoke(null, bundle, false, 0, 0, null, null, null, end, false, false)
            // d(activity, bundle, 途经, 终点, isSimulate, tipNaviFlag, listener, 附加位)
            val ok = drive.getMethod("d", Activity::class.java, bundle.javaClass, List::class.java, poiClass,
                Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
                Class.forName("com.amap.bundle.drive.api.IDriveNaviService\$NaviStateListener"), Int::class.javaPrimitiveType)
                .invoke(null, activity, bundle, null, end, false, false, null, 0)
            Log.i(kNaviTag, "起导航 -> $ok")
        }.onFailure { Log.w(kNaviTag, "起导航失败", it) }
    }

    /** 栈顶的页面上下文；拿不到返回 null。 */
    private fun topPageContext(): Any? = runCatching {
        val mvp = mvpContextMethod?.invoke(null) ?: return null
        mvp.javaClass.getMethod("getPageFromTop", Int::class.javaPrimitiveType).invoke(mvp, 0)
    }.getOrNull()

    /** 首页未登录时高德会弹"快速登录"对话框页盖在栈顶，起导航前关掉它（只认这一个对话框）。 */
    private fun dismissQuickLogin() {
        runCatching {
            if (!topPageClass().contains("Ajx3DialogPage")) return
            val page = topPageContext() ?: return
            val url = runCatching { page.javaClass.getMethod("getAjx3Url").invoke(page) as? String }.getOrNull() ?: ""
            if (!url.contains("QuickLoginDialogPage")) return
            page.javaClass.getMethod("finish").invoke(page)
            Log.i(kNaviTag, "已关闭快速登录对话框")
        }.onFailure { Log.w(kNaviTag, "关闭快速登录对话框失败", it) }
    }

    /** 原生弹窗里的"同意"按钮（TextView）能点到就点，每次起导航最多点两次。 */
    private fun clickConsentButton() {
        if (consentTaps >= 2) return
        val roots = runCatching {
            @Suppress("UNCHECKED_CAST")
            Class.forName("android.view.inspector.WindowInspector").getMethod("getGlobalWindowViews").invoke(null) as? List<View>
        }.getOrNull() ?: return
        for (root in roots) {
            if (findAndClick(root)) {
                consentTaps++
                Log.i(kNaviTag, "已点击同意")
                return
            }
        }
    }

    private fun findAndClick(view: View): Boolean {
        if (!view.isShown) return false
        if (view is TextView && view.text?.toString()?.trim() == "同意" && view.isEnabled) {
            var target: View = view
            while (!target.isClickable && target.parent is View) {
                target = target.parent as View
            }
            return target.performClick()
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                if (findAndClick(view.getChildAt(i))) return true
            }
        }
        return false
    }

    /** AJX 自绘的"驾车导航使用提示"没有 TextView，栈顶是权限提示页时按固定位置（右下角"同意"）注入一次点击。 */
    private fun tapConsentIfPending(top: String) {
        if (consentTaps >= 2 || top.contains(kCarNaviPage)) return
        if (!(top.contains("Permission") || top.contains("Guide") || top.contains("Tip"))) return
        val w = decor.width
        val h = decor.height
        if (w <= 0 || h <= 0) return
        val x = w * 0.77f
        val y = h * 0.89f
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(now, now + 80, MotionEvent.ACTION_UP, x, y, 0)
        activity.dispatchTouchEvent(down)
        activity.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
        consentTaps++
        Log.i(kNaviTag, "已在 $top 的同意位置注入点击")
    }
}
