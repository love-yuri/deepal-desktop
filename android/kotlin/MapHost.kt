package dev.deepal.desktop

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager

private const val kLogTag = "MapHost" // 日志标签

/**
 * 只承载系统合成的导航画面，不绘制控件。
 * 附属窗口与 NativeActivity 被原生接管的主 Surface、输入队列分离：落在地图区域的触摸先到附属窗口，其余仍交给原生桌面。
 * 由车机系统判断能否在副屏启动目标应用；拒绝时保留 C++ 的独立启动入口。
 */
class MapHost(private val activity: DesktopActivity) : TextureView.SurfaceTextureListener {
    private companion object {
        const val kMaxLaunches = 3        // 单次进程内最多拉起内嵌导航的次数
        const val kStartTimeout = 10000L  // 等待导航出画的总时限，毫秒
        const val kStartPeriod = 500L     // 出画前的画面采样间隔，毫秒
        const val kLivePeriod = 1000L     // 出画后的画面采样间隔，毫秒
        const val kBlackLimit = 3         // 连续黑帧判定导航已离开虚拟显示器
        const val kRetreatPeriod = 15000L // 外部启动或导航离开后暂停重新内嵌的时长，毫秒
        const val kProbeSize = 8          // 黑帧采样缩略图的边长
        const val kDesignWidth = 2560f    // 桌面设计宽度，像素
        const val kPanelRadius = 42f      // 地图面板圆角，设计像素
        const val kGhostAlpha = 0.01f     // 未出画时的窗口不透明度，保持参与合成但不影响观感
    }

    private val windows = activity.windowManager // 附属窗口服务
    private val displays = activity.getSystemService(DisplayManager::class.java) // 虚拟显示器服务
    private val packages = listOf("com.autonavi.amapauto", "com.autonavi.minimap", "com.tinnove.wecarnavi") // 导航应用候选
    private val pixels = IntArray(kProbeSize * kProbeSize) // 黑帧采样的像素缓冲
    private val probe = Runnable { sample() } // 黑帧采样任务
    private var area: Rect? = null // C++ 最近请求展示的物理区域
    private var layout: WindowManager.LayoutParams? = null // 附属窗口参数
    private var panel: TextureView? = null // 附属窗口内的导航画面
    private var target: VirtualDisplay? = null // 导航所在的虚拟显示器
    private var surface: Surface? = null // 虚拟显示器的输出表面
    private var touch: DisplayTouch? = null // 已获授权时的触摸转发
    private var radius = 0f // 地图面板圆角，像素
    private var started = 0L // 本次拉起的时刻
    private var holdUntil = 0L // 允许重新内嵌的时刻
    private var launches = 0 // 已拉起次数
    private var blacks = 0 // 连续黑帧次数
    private var active = false // 宿主是否已进入前台
    private var shown = false // 附属窗口是否正在拦截触摸
    private var live = false // 虚拟显示器是否已有真实画面
    private var exhausted = false // 本进程是否已放弃内嵌

    /** 仅选择已安装并具有启动入口的导航应用，可在任意线程调用。 */
    private fun intent(): Intent? = packages.firstNotNullOfOrNull {
        activity.packageManager.getLaunchIntentForPackage(it)
    }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** 接收 C++ 提交的物理像素区域；拖动和弹层期间仅隐藏附属窗口，不重启导航。 */
    fun place(left: Int, top: Int, width: Int, height: Int, visible: Boolean) {
        area = if (visible && width > 0 && height > 0) Rect(left, top, left + width, top + height) else null
        arrange()
    }

    /** 桌面明确请求在独立任务中打开导航；内嵌中的任务先迁回主显示器。可在任意线程调用。 */
    fun launch(): Boolean {
        val intent = intent() ?: return false
        activity.runOnUiThread {
            if (activity.isDestroyed) return@runOnUiThread
            runCatching {
                holdUntil = SystemClock.uptimeMillis() + kRetreatPeriod
                withdraw()
                activity.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle())
            }.onFailure { Log.w(kLogTag, "无法启动导航", it) }
        }
        return true
    }

    /** 回到前台后按最近一次请求恢复展示。 */
    fun resume() {
        active = true
        arrange()
    }

    /** 离开屏幕时立即停止拦截触摸，虚拟显示器与导航任务保持原状。 */
    fun pause() {
        active = false
        conceal()
    }

    /** 释放附属窗口和当前 Activity 拥有的显示设备。 */
    fun close() {
        active = false
        withdraw()
        panel?.let { view ->
            view.surfaceTextureListener = null
            if (view.isAttachedToWindow) runCatching { windows.removeView(view) }
        }
        panel = null
        layout = null
    }

    /** 把最近一次请求落到附属窗口，只在主线程执行。 */
    private fun arrange() {
        val bounds = if (active && !exhausted) area else null
        if (bounds == null) {
            conceal()
            return
        }
        val content = activity.findViewById<View>(android.R.id.content)
        if (content.width <= 0 || content.height <= 0) return
        val corner = kPanelRadius * content.width / kDesignWidth
        val view = panel ?: create(bounds) ?: return
        val params = layout ?: return
        val left = bounds.left
        val top = bounds.top
        if (params.x != left || params.y != top || params.width != bounds.width() || params.height != bounds.height()) {
            params.x = left
            params.y = top
            params.width = bounds.width()
            params.height = bounds.height()
            try {
                windows.updateViewLayout(view, params)
            } catch (error: Exception) {
                giveUp("附属窗口尺寸更新失败", error)
                return
            }
        }
        if (radius != corner) {
            radius = corner
            view.invalidateOutline()
        }
        if (target != null) {
            if (live) reveal()
            return
        }
        view.visibility = View.VISIBLE
        view.surfaceTexture?.let { start(it, view.width, view.height) }
    }

    /** 创建只含导航画面的附属窗口；返回空表示已放弃或在等待主窗口。 */
    private fun create(bounds: Rect): TextureView? {
        if (intent() == null) return giveUp("没有可用的导航应用")
        val host = activity.window.decorView.windowToken
        if (host == null) {
            activity.window.decorView.post { arrange() }
            return null
        }
        val params = WindowManager.LayoutParams(
            bounds.width(), bounds.height(), WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_SPLIT_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            token = host
            x = bounds.left
            y = bounds.top
            setTitle("DeepalMapHost")
        }
        val view = TextureView(activity).apply {
            isOpaque = false
            alpha = kGhostAlpha
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(source: View, outline: Outline) {
                    outline.setRoundRect(0, 0, source.width, source.height, radius)
                }
            }
            surfaceTextureListener = this@MapHost
            setOnTouchListener { _, event -> touched(event) }
        }
        try {
            windows.addView(view, params)
        } catch (error: Exception) {
            return giveUp("系统拒绝附属窗口", error)
        }
        panel = view
        layout = params
        return view
    }

    /** 在已就绪的输出表面上创建虚拟显示器并拉起导航，随后由黑帧采样确认是否真正出画。 */
    private fun start(texture: SurfaceTexture, width: Int, height: Int) {
        if (target != null || exhausted || !active || area == null || width <= 0 || height <= 0) return
        if (launches >= kMaxLaunches) {
            giveUp("内嵌导航多次启动后仍无法保持")
            return
        }
        val wait = holdUntil - SystemClock.uptimeMillis()
        if (wait > 0) {
            panel?.postDelayed({ arrange() }, wait)
            return
        }
        val intent = intent()
        if (intent == null) {
            giveUp("没有可用的导航应用")
            return
        }
        val output = Surface(texture)
        val created = runCatching {
            displays?.createVirtualDisplay(
                "DeepalNavigation", width, height, activity.resources.displayMetrics.densityDpi, output,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
            )
        }.getOrElse {
            output.release()
            giveUp("无法创建虚拟显示器", it)
            return
        }
        target = created
        surface = output
        val screen = created?.display
        if (screen == null) {
            giveUp("虚拟显示器未就绪")
            return
        }
        val manager = activity.getSystemService(ActivityManager::class.java)
        if (!runCatching { manager?.isActivityStartAllowedOnDisplay(activity, screen.displayId, intent) == true }.getOrDefault(false)) {
            giveUp("系统不允许在中屏启动导航")
            return
        }
        touch = DisplayTouch.authorized(activity)
        launches++
        started = SystemClock.uptimeMillis()
        blacks = 0
        try {
            activity.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(screen.displayId).toBundle())
        } catch (error: Exception) {
            giveUp("导航启动失败", error)
            return
        }
        Log.i(kLogTag, "已请求在显示器 #${screen.displayId} 启动 ${intent.component?.packageName}")
        panel?.postDelayed(probe, kStartPeriod)
    }

    /** 采样缩略图确认导航确实出画；连续黑帧说明任务已离开，超时则放弃内嵌。 */
    private fun sample() {
        val view = panel ?: return
        val now = SystemClock.uptimeMillis()
        val thumbnail = runCatching { view.getBitmap(kProbeSize, kProbeSize) }.getOrNull()
        var inking = false
        if (thumbnail != null) {
            thumbnail.getPixels(pixels, 0, thumbnail.width, 0, 0, thumbnail.width, thumbnail.height)
            inking = pixels.any { (it and 0x00ffffff) != 0 }
            thumbnail.recycle()
        }
        if (inking) {
            blacks = 0
            if (!live) {
                live = true
                Log.i(kLogTag, if (touch == null) "导航已出画，当前安装包只能查看" else "导航已出画，触摸已转发")
                if (active && area != null) reveal()
                return
            }
            if (shown) view.postDelayed(probe, kLivePeriod)
        } else if (live) {
            if (++blacks >= kBlackLimit) {
                Log.w(kLogTag, "导航已离开虚拟显示器，恢复外部启动入口")
                holdUntil = now + kRetreatPeriod
                withdraw()
            } else if (shown) {
                view.postDelayed(probe, kLivePeriod)
            }
        } else if (now - started >= kStartTimeout) {
            giveUp("等待导航出画超时")
        } else {
            view.postDelayed(probe, kStartPeriod)
        }
    }

    /** 导航出画后才让附属窗口可见并可触摸。 */
    private fun reveal() {
        val view = panel ?: return
        val params = layout ?: return
        shown = true
        if ((params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) {
            params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            runCatching { windows.updateViewLayout(view, params) }
        }
        view.visibility = View.VISIBLE
        view.alpha = 1f
        view.removeCallbacks(probe)
        view.postDelayed(probe, kLivePeriod)
        activity.setMapEmbedded(true)
    }

    /** 隐藏导航画面并把触摸交还主窗口；内嵌会话保持不变，出画前继续采样以完成启动。 */
    private fun conceal() {
        shown = false
        val view = panel ?: return
        val params = layout ?: return
        if (live) {
            view.removeCallbacks(probe)
            view.visibility = View.INVISIBLE
        }
        view.alpha = kGhostAlpha
        if ((params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) == 0) {
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            runCatching { windows.updateViewLayout(view, params) }
        }
    }

    /** 结束当前内嵌会话；导航任务若仍在虚拟显示器上，由系统迁回主显示器。 */
    private fun withdraw() {
        panel?.removeCallbacks(probe)
        conceal()
        if (live) activity.setMapEmbedded(false)
        live = false
        touch = null
        target?.release()
        target = null
        surface?.release()
        surface = null
        blacks = 0
    }

    /** 记录放弃内嵌的原因并本进程内把地图区域完整交还 C++ 的显式启动入口；返回空供调用处直接返回。 */
    private fun giveUp(reason: String, error: Throwable? = null): Nothing? {
        Log.w(kLogTag, "$reason，改用外部启动入口", error)
        exhausted = true
        close()
        return null
    }

    /** 附属窗口只接收真实触摸：已授权则原样转给虚拟显示器，否则手势结束时请求独立窗口。 */
    private fun touched(event: MotionEvent): Boolean {
        val display = target?.display?.displayId ?: 0
        val forward = touch
        if (!shown || !live || display <= 0) return true
        if (forward != null && forward.forward(event, display)) return true
        if (forward != null && !forward.usable) touch = null
        if (event.actionMasked == MotionEvent.ACTION_UP) launch()
        return true
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        start(texture, width, height)
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        runCatching { target?.resize(width, height, activity.resources.displayMetrics.densityDpi) }
    }

    /** 出画与否由黑帧采样判定，纹理更新回调本身不作为依据。 */
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        withdraw()
        return true
    }
}

/** 仅供已持有 INJECT_EVENTS 的平台签名系统桌面转发触摸，永不向主显示器注入。 */
private class DisplayTouch(context: Context) {
    private val input = context.getSystemService(InputManager::class.java)
    private val setDisplay = InputEvent::class.java.getMethod("setDisplayId", Integer.TYPE)
    private val dispatch = InputManager::class.java.getMethod("injectInputEvent", InputEvent::class.java, Integer.TYPE)

    /** 隐藏接口因签名或系统策略不可用时变为 false，此后只提供查看。 */
    var usable = true
        private set

    /** 把附属窗口内的真实触摸原样转给导航所在的虚拟显示器。 */
    fun forward(event: MotionEvent, display: Int): Boolean {
        val copy = MotionEvent.obtain(event)
        return try {
            copy.source = InputDevice.SOURCE_TOUCHSCREEN
            setDisplay.invoke(copy, display)
            dispatch.invoke(input, copy, 0) == true
        } catch (error: ReflectiveOperationException) {
            Log.w(kLogTag, "系统未开放触摸转发接口", error)
            usable = false
            false
        } finally {
            copy.recycle()
        }
    }

    companion object {
        /** 只有系统已授予 INJECT_EVENTS 且隐藏接口可反射时才返回实例。 */
        fun authorized(context: Context): DisplayTouch? {
            if (context.checkSelfPermission("android.permission.INJECT_EVENTS") != PackageManager.PERMISSION_GRANTED) return null
            return runCatching { DisplayTouch(context) }.getOrNull()
        }
    }
}
