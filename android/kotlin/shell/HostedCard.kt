package dev.deepal.desktop.shell

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.Choreographer
import android.view.KeyEvent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import dev.deepal.desktop.DesktopActivity
import dev.deepal.desktop.Native
import dev.deepal.desktop.core.CardKey
import dev.deepal.desktop.core.Channel
import dev.deepal.desktop.core.HiddenApi
import dev.deepal.desktop.core.SettingsKey
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLong

private const val kLogTag = "HostedCard" // 日志标签
private const val kStartTimeout = 10000L  // 等待托管界面出画的时限
private const val kStride = 5             // 触摸包每个指针的字段数
private const val kImeRetryDelay = 80L   // 仅当输入法或编辑器尚未就绪时补试一次
private const val kBoundsWatchMillis = 600L // 布局变化后按帧观察窗口实际矩形的时间
private const val kResizeWatchMillis = 1800L // 防止地图引擎暂停时一直挡住已提交的窗口
private const val kStartGap = 800L          // 两次拉起托管界面的最小间隔
private const val kAmapReadyDelay = 150L    // 等高德启动任务注册应用监控服务时的重试间隔
private const val kAmapReadyWaits = 80      // 超时后撤下托管状态，按启动失败退避

/** 只有合并包主进程需要在桌面首帧之后启动地图模块。 */
internal interface HostedMapStartup {
    fun startMap()
    fun pinNavigation()
    fun observeNavigation(): AutoCloseable
    fun navigationDiagnostics(): String
    fun navigateToPoint(request: Int, desktop: DesktopActivity): Boolean
}

/**
 * 输入法锚点：住在承接焦点的透明主窗口里，把输入连接转给托管界面中真正获得焦点的编辑框。
 * 托管界面的内容在另一个不可聚焦的下层子窗口里，输入法只认有窗口焦点的视图。
 */
private class ImeAnchor(context: Context) : EditText(context) {
    /** 当前获得焦点的编辑框；父类构造期间就会回调 onCheckIsTextEditor，所以构造后再赋值。 */
    var resolve: (() -> View?)? = null
    var whenFocused: Runnable? = null

    /** 系统弹窗可能比输入法重试时间更长，窗口重新获得焦点时只补发仍有效的请求。 */
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) return
        val request = whenFocused ?: return
        whenFocused = null
        postOnAnimation(request)
    }

    init {
        layoutParams = FrameLayout.LayoutParams(1, 1)
        background = null
        setTextColor(0)
        isCursorVisible = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onCheckIsTextEditor(): Boolean = resolve?.invoke()?.onCheckIsTextEditor() == true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val served = resolve?.invoke()
        if (served == null || !served.onCheckIsTextEditor()) {
            return null
        }
        return served.onCreateInputConnection(outAttrs)
    }

    /** 硬件按键同样转给托管界面的编辑框，锚点自己的文本永远为空。 */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = forward(event) { super.onKeyDown(keyCode, event) }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = forward(event) { super.onKeyUp(keyCode, event) }

    private fun forward(event: KeyEvent, fallback: () -> Boolean): Boolean {
        val served = resolve?.invoke()
        return if (served != null) served.dispatchKeyEvent(event) else fallback()
    }
}

/**
 * 承接焦点的透明主窗口的根视图。返回键先交给桌面关闭弹层；桌面没有弹层时再转给托管界面的返回逻辑，
 * 避免桌面在失焦期间收不到返回键。
 */
private class ShadeRoot(context: Context, private val back: () -> Boolean) : FrameLayout(context) {
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (!back()) {
                    (context as? Activity)?.onBackPressed()
                }
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}

/**
 * 同进程托管界面：Activity 交给系统按正常生命周期管理，界面窗口却作为桌面主窗口的下层子窗口合成。
 * 做法是在 onCreate 结束时抢在系统之前，用桌面的 WindowManager 把 DecorView 作为下层子窗口加入，
 * 并把 Activity 标记为"窗口已添加"，系统在 resume 时便不再添加自己的全屏主窗口。
 * 画面由 SurfaceFlinger 直接合成在桌面 GL 之下，触摸在同进程直接分发，不经过虚拟屏或注入。
 */
internal class HostedCard(
    private val desktop: DesktopActivity,
    private val component: ComponentName,
) : Application.ActivityLifecycleCallbacks {
    companion object {
        /** 下层子窗口类型（SurfaceView 默认使用），合成顺序在父窗口之下。 */
        private const val kWindowTypeBelow = 1001
        /** 合并包里托管的是高德主界面的子类（清单由 manifest_tool 从 NewMapActivity 克隆，子类把竖屏锁按回横屏）。 */
        private const val kHostedClass = "dev.deepal.desktop.shell.HostedNaviActivity"
        /** 高德自己的主界面类：托管期间被深链、推送等入口拉起时转交给托管实例，不让它全屏盖住桌面。 */
        private const val kAmapMain = "com.autonavi.map.activity.NewMapActivity"
        /** 高德的外部 scheme 入口页：带 splash 的全屏页，同样把来意转交给托管实例。 */
        private const val kAmapScheme = "com.autonavi.map.activity.SchemeHandleActivity"
        private const val kAccountActivity = "com.autonavi.bundle.account.AccountActivity"

        /** 账号登录和服务端要求的交互验证必须走完原生窗口生命周期。 */
        private val kAccountWindows = setOf(
            kAccountActivity,
            "com.alibaba.wireless.security.open.middletier.fc.ui.ContainerActivity",
            "com.alibaba.wireless.security.open.middletier.fc.ui.ExtContainerActivity",
            "com.alibaba.wireless.security.open.middletier.fc.ui.Ext2ContainerActivity",
        )
        /** 启动 Intent 携带的托管归属，同一进程出现多个桌面实例时只接管自己拉起的界面。 */
        private const val kOwnerExtra = "dev.deepal.desktop.hosted.OWNER"
        /** 启动失败后的重试间隔，避免后台启动被系统拦截后卡片一直空着。 */
        private val kRetryDelays = longArrayOf(600L, 1_200L, 2_400L, 4_800L)
        private val sequence = AtomicLong()
        private val owners = AtomicLong()
        /** 最近一次启动或回到前台的托管卡片，接收没有归属标记的托管启动（如手机推送路线）。 */
        @Volatile private var latest: HostedCard? = null

        /** 距离沿用当前地图车标的坐标系。 */
        fun currentMapLocation(): MapPosition? = latest?.chrome?.currentMapLocation()

        /** 包内声明的托管组件；独立桌面包里没有高德，返回空。 */
        fun component(context: Context): ComponentName? {
            val candidate = ComponentName(context, kHostedClass)
            return if (runCatching {
                    context.packageManager.getActivityInfo(candidate, android.content.pm.PackageManager.ComponentInfoFlags.of(0))
                    true
                }.getOrDefault(false)) {
                candidate
            } else {
                null
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val input = Handler.createAsync(Looper.getMainLooper())
    private val touches = HostedTouchQueue({ input.post(it) }, ::touch)
    private val positions = IntArray(2)
    private val origin = IntArray(2)
    private val pointers = Array(kMaxPointers) { MotionEvent.PointerProperties().apply { toolType = MotionEvent.TOOL_TYPE_FINGER } }
    private val coordinates = Array(kMaxPointers) { MotionEvent.PointerCoords() }
    private val ownerId = owners.incrementAndGet() // 本卡片拉起托管界面的归属标记
    private var activity: Activity? = null       // 托管中的 Activity
    private var decor: View? = null              // 被接管的 DecorView
    private var manager: WindowManager? = null   // 桌面主窗口的 WindowManager，子窗口挂在它的令牌下
    private var desktopToken: android.os.IBinder? = null // 桌面 Activity 记录令牌，停窗状态按它匹配
    private var own: WindowManager? = null       // 托管 Activity 自己的 WindowManager，挂它自己的透明主窗口
    private var shade: FrameLayout? = null       // 承接焦点的透明主窗口
    private var anchor: ImeAnchor? = null        // 输入法锚点
    private var chrome: HostedAmapChrome? = null // 高德首页工具与地图设置入口
    private var density: HostedDensity? = null   // 托管窗口创建时设置、销毁时还原
    private var attached = false                 // 子窗口已由系统加入窗口管理器
    private var added = false                    // 已调用 addView，窗口在 WindowManagerGlobal 的列表里
    private var watching = false                 // 正在按帧上报窗口实际矩形
    private var watchUntil = 0L                  // 继续按帧上报到的时刻
    private val reported = IntArray(4)           // 上次上报的窗口实际矩形
    private var reportedReady = false            // 位置正确与新尺寸出画可能发生在不同帧
    private var layoutId = 0L                    // 仅在桌面提交新布局时变化，开关菜单不触发定位
    private var pendingResize: Resize? = null     // 按请求对象隔离过期的帧提交回调

    private class Resize(val probe: HostedAmapChrome.ResizeProbe?, val startup: Boolean) {
        var committed = false
        val deadline = SystemClock.uptimeMillis() + if (startup) kStartTimeout else kResizeWatchMillis
    }

    private val boundsWatcher = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            val now = SystemClock.uptimeMillis()
            reportWindowBounds()
            if (watching && (now < watchUntil || now < (pendingResize?.deadline ?: 0L))) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                watching = false
            }
        }
    }
    private var frameworkOwnsWindow = false      // 已让系统相信界面窗口是它添加的：销毁时由系统移除
    private var registered = false               // 生命周期回调已登记
    private var launching = false                // 已请求启动，等待托管界面进入前台
    private var foreground = false               // 桌面在前台；后台时不发起托管界面启动
    private var pendingLaunch = false            // 启动请求待执行或失败后等待重试
    private var retryIndex = 0                   // 启动失败重试序号
    private var readyWaits = 0                   // 等待高德启动任务注册服务的次数
    private var readyChecked = false             // 已记录过高德服务就绪检查的结果
    private var stuckKicks = 0                   // 界面未出画时请求重新布局的次数
    private var lastLaunchAt = 0L                // 上次启动请求时刻，限制重试频率
    private var permissionWaitLogged = false     // 已记录过等待系统权限申请
    private var relaunchAfter = 0L               // 销毁后等旧实例彻底结束再重新拉起
    private var closing = false                  // 桌面主动关闭，销毁后不再重启
    @Volatile private var token = 0L             // 当前会话编号，隔离旧窗口的回调
    private var live = false                     // 托管界面已出画
    private var interactive = false              // 布局稳定且无模态遮罩，可以接收触摸
    private var touchDown = 0L                   // 当前手势的按下时间
    private var touchPoints: FloatArray? = null  // 最后一次分发的触点，手势结束时清空
    private var bounds = Rect()                  // 卡片在桌面内容区内的像素矩形
    private val timeout: Runnable = object : Runnable {
        override fun run() {
            if (live || closing || !registered) {
                return
            }
            if (activity == null) {
                Log.w(kLogTag, "等待托管界面出画超时")
                giveUp()
                scheduleRetry()
                return
            }
            // Activity 已创建但一直没出画：先请求重排，多次无效后结束重建。
            Log.w(kLogTag, "托管界面未出画，请求重新布局")
            normalizeStoppedStateToken()
            decor?.let {
                apply()
                it.requestLayout()
                it.invalidate()
            }
            if (stuckKicks >= 2) {
                stuckKicks = 0
                activity?.finish()
            } else {
                stuckKicks++
                main.postDelayed(this, 2_000L)
            }
        }
    }
    private val launchTask = Runnable { launchIfReady() }
    private val drawListener = ViewTreeObserver.OnDrawListener {
        normalizeStoppedStateToken()
        if (!live) {
            live = true
            launching = false
            pendingLaunch = false
            retryIndex = 0
            stuckKicks = 0
            main.removeCallbacks(timeout)
            val session = token
            main.post {
                val view = decor ?: return@post
                if (!live || !owns(session) || closing) return@post
                // DecorView 的首次绘制只表示窗口已经建立。底图使用另一个 Surface，单独等它出帧。
                watchFrame(view, resized = true, layoutChanged = false, startup = true)
                Log.i(kLogTag, "托管界面已出画 ${bounds.width()}x${bounds.height()}")
                Native.cardHosted(ActivityViews.NAVIGATION, token, 1)
                Native.publishInt(Channel.CARD, CardKey.MAP_EMBEDDED, 1)
                // 新会话会清掉上一次上报的窗口矩形；立刻补报一次，避免擦除区域被当成未知而不擦除。
                reported.fill(0)
                reportWindowBounds()
                wakeBoundsWatcher()
                desktop.activityViews.onHostedLiveChanged()
            }
        }
    }
    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            attached = true
            adoptMainWindowToken(view)
            normalizeStoppedStateToken()
            hookRoots()
            Log.i(kLogTag, "界面窗口已挂到桌面之下 #$token ${bounds.width()}x${bounds.height()}+${bounds.left}+${bounds.top}")
        }

        override fun onViewDetachedFromWindow(view: View) {
            attached = false
        }
    }
    private val scanRoots = Runnable {
        rootsScanPosted = false
        if (attached) hookRoots()
    }

    /** 同一轮点击只安排一次补查；拖动、缩放期间不扫描全进程窗口和输入法。 */
    private fun scheduleRootsScan() {
        if (!rootsScanPosted && attached) {
            rootsScanPosted = true
            main.post(scanRoots)
        }
    }

    private var focusedEditor: View? = null      // 托管界面各窗口树里最近获得焦点的编辑框
    private var rootsScanPosted = false         // 已安排扫描新窗口树
    private val hookedRoots: MutableSet<View> = Collections.newSetFromMap(WeakHashMap()) // 已挂焦点监听的窗口根视图

    private var imeRetry = false
    private var imePending = false
    private val showIme = Runnable {
        imePending = false
        connectEditor()
    }
    private val editorAttachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {}
        override fun onViewDetachedFromWindow(view: View) {
            if (view === focusedEditor) releaseEditor()
        }
    }

    private fun cancelIme() {
        if (imePending) {
            if (imeRetry) {
                main.removeCallbacks(showIme)
            } else {
                anchor?.whenFocused = null
                anchor?.removeCallbacks(showIme)
            }
            imePending = false
        }
        imeRetry = false
    }

    /** 编辑器常在获得焦点后才设置 inputType。下一帧就绪就建立一次连接，仅失败时延后补试。 */
    private fun connectEditor() {
        val target = anchor ?: return
        val editor = focusedEditor ?: return
        if (!target.hasWindowFocus()) {
            target.whenFocused = showIme
            imePending = true
            imeRetry = false
            return
        }
        val imm = desktop.getSystemService(InputMethodManager::class.java) ?: return
        if (editor.isAttachedToWindow && editor.hasFocus() && target.onCheckIsTextEditor()) {
            // 锚点本身不变，每次换编辑框都需要让 IMM 丢弃旧连接。
            imm.restartInput(target)
            if (imm.showSoftInput(target, 0)) return
        }
        if (!imeRetry) {
            imeRetry = true
            imePending = main.postDelayed(showIme, kImeRetryDelay)
        }
    }

    /** 页面动画结束后编辑框可能直接离窗，此时也要断开引用和输入连接。 */
    private fun releaseEditor() {
        cancelIme()
        val editor = focusedEditor ?: return
        focusedEditor = null
        editor.removeOnAttachStateChangeListener(editorAttachment)
        val target = anchor ?: return
        desktop.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(target.windowToken, 0)
        target.clearFocus()
    }

    private val focusListener = ViewTreeObserver.OnGlobalFocusChangeListener { oldFocus, newFocus ->
        val target = anchor ?: return@OnGlobalFocusChangeListener
        if (newFocus is TextView && newFocus !== focusedEditor) {
            cancelIme()
            focusedEditor?.removeOnAttachStateChangeListener(editorAttachment)
            focusedEditor = newFocus
            newFocus.addOnAttachStateChangeListener(editorAttachment)
            target.requestFocus()
            imePending = true
            target.postOnAnimation(showIme)
            Log.i(kLogTag, "托管界面编辑框获得焦点 ${newFocus.javaClass.name}")
        } else if (oldFocus != null && oldFocus === focusedEditor && newFocus !== oldFocus) {
            releaseEditor()
        }
    }

    /** 窗口表是进程内长期存在的列表。只缓存表和字段，不持有已销毁的 ViewRoot。 */
    private class WindowTable {
        private val global = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
        private fun list(name: String) = global.javaClass.getDeclaredField(name)
            .apply { isAccessible = true }.get(global) as MutableList<*>
        val views = list("mViews")
        val params by lazy { list("mParams") }
        val roots by lazy { list("mRoots") }
        val attributes by lazy {
            Class.forName("android.view.ViewRootImpl").getDeclaredField("mWindowAttributes").apply { isAccessible = true }
        }
    }

    private val windows by lazy {
        runCatching { WindowTable() }.onFailure { Log.w(kLogTag, "无法读取窗口表", it) }.getOrNull()
    }

    /**
     * 给托管界面的其它窗口树挂焦点监听。高德的弹层、搜索面板都是独立的窗口树，
     * 里面的编辑框获得焦点不会经过主窗口树的监听，输入法锚点必须枚举全部根视图才能接管。
     */
    private fun hookRoots() {
        val roots = windows?.views ?: return
        val desktopDecor = desktop.window.decorView
        for (root in roots.toList()) {
            if (root !is View || root === desktopDecor || root === shade || !hookedRoots.add(root)) {
                continue
            }
            root.viewTreeObserver.addOnGlobalFocusChangeListener(focusListener)
        }
        refreshFocus()
    }

    /**
     * 补查各窗口树当前的焦点。编辑框可能在页面预先布局时就已获得焦点，点击只让它可见，
     * 没有焦点变化事件。页面切换、按下和抬起后补查，已离窗的编辑框及时释放。
     */
    private fun refreshFocus() {
        val editor = hookedRoots.firstNotNullOfOrNull { root ->
            root.findFocus()?.takeIf { it is TextView && it.isAttachedToWindow && it.isShown }
        }
        if (editor == null && focusedEditor?.isShown == false) {
            releaseEditor()
            return
        }
        if (editor != null && editor !== focusedEditor) {
            focusListener.onGlobalFocusChanged(null, editor)
            return
        }
        // 编辑框的输入类型可能是聚焦后才设置的：锚点此前没能成为输入目标，现在补一次显示请求。
        val target = anchor ?: return
        if (!imePending && editor != null && target.onCheckIsTextEditor()) {
            val imm = desktop.getSystemService(InputMethodManager::class.java)
            if (imm?.isActive(target) == true && !imm.isAcceptingText) {
                imm.showSoftInput(target, 0)
            }
        }
    }

    /** 托管界面是否已出画。 */
    val isLive: Boolean get() = live

    /** 会话编号归本卡片所有时返回 true。 */
    fun owns(value: Long): Boolean = value != 0L && value == token

    /** 登记生命周期回调并确保托管界面已启动；重复调用只补一次启动请求。 */
    fun start() {
        if (!registered) {
            registered = true
            desktop.application.registerActivityLifecycleCallbacks(this)
        }
        latest = this
        if (!HiddenApi.exempt()) {
            Log.w(kLogTag, "隐藏接口放行失败，接管窗口可能被系统拒绝")
        }
        ensureStarted()
    }

    /** 桌面回到前台：恢复被停窗的子窗口，必要时重新拉起托管界面。 */
    fun onDesktopForeground() {
        foreground = true
        chrome?.setForeground(true)
        if (!registered || closing) {
            return
        }
        latest = this
        retryIndex = 0
        if (live) {
            normalizeStoppedStateToken()
            decor?.let {
                it.requestLayout()
                it.invalidate()
            }
            return
        }
        ensureStarted()
    }

    /** 桌面离开前台：延迟的重试等回到前台再执行，避免后台启动被系统拦截。 */
    fun onDesktopBackground() {
        foreground = false
        chrome?.setForeground(false)
    }

    /** 仅在高德选择跟随系统时采用桌面的日夜配置。 */
    fun syncAppearance() {
        if (activity == null || closing) return
        // Android 切日夜或调整字号时会重新填充 DisplayMetrics。先恢复托管密度再通知 AJX 排版。
        density?.apply()
        val config = desktop.resources.configuration
        val dark = HostedNavi.syncAppearance(config, notifyPage = live)
        chrome?.onAppearanceChanged(dark)
    }

    /** 桌面一侧的运行时权限申请结束后继续启动托管界面。 */
    fun onPermissionsSettled() {
        if (!registered || closing || desktop.permissionsPending) {
            return
        }
        permissionWaitLogged = false
        ensureStarted()
    }

    /** 托管界面未出画时确保启动流程在跑。 */
    private fun ensureStarted() {
        if (closing || !registered || live) {
            return
        }
        if (!foreground) {
            pendingLaunch = true
            return
        }
        if (bounds.width() <= 0 || bounds.height() <= 0) {
            pendingLaunch = true
            return
        }
        if (activity != null) {
            normalizeStoppedStateToken()
            decor?.let {
                apply()
                it.requestLayout()
                it.invalidate()
            }
            return
        }
        // 启动前的尺寸同步可能随每个桌面帧到达。已有等待服务或失败退避时只更新尺寸。
        if (!launching && !main.hasCallbacks(launchTask)) launchIfReady()
    }

    /** 发起一次启动请求；距离上次请求过近时延后，避免布局循环里反复拉起。 */
    private fun launchIfReady() {
        if (closing || !registered || !foreground || live || launching || activity != null) {
            return
        }
        if (bounds.width() <= 0 || bounds.height() <= 0) {
            pendingLaunch = true
            return
        }
        // 桌面自己的系统权限页还在前台时不要拉起托管界面：同任务里新 Activity 会把权限页顶掉，
        // 权限页暂停/销毁后它的全屏窗口仍留在任务里接收触摸，之后的界面全部点不动。
        if (desktop.permissionsPending) {
            pendingLaunch = true
            if (!permissionWaitLogged) {
                permissionWaitLogged = true
                Log.i(kLogTag, "等待系统权限申请完成后再启动托管界面")
            }
            return
        }
        val now = SystemClock.uptimeMillis()
        if (now < relaunchAfter) {
            scheduleLaunch(relaunchAfter - now)
            return
        }
        if (lastLaunchAt != 0L && now - lastLaunchAt < kStartGap) {
            scheduleLaunch(kStartGap - (now - lastLaunchAt))
            return
        }
        (desktop.application as? HostedMapStartup)?.startMap()
        // 高德的启动任务在后台线程注册 AppInterfaces 的服务。注册完成前创建 NewMapActivity 时，
        // SafeAreaManager 会因拿不到 IAppMonitorService 空指针崩溃；没就绪就稍后再拉。
        if (!amapReady()) {
            if (readyWaits >= kAmapReadyWaits) {
                Log.w(kLogTag, "高德启动服务仍未就绪，推迟创建地图窗口")
                readyWaits = 0
                giveUp()
                scheduleRetry()
                return
            }
            if (readyWaits == 0) {
                Log.i(kLogTag, "等待高德启动服务")
            }
            readyWaits++
            scheduleLaunch(kAmapReadyDelay)
            return
        }
        readyWaits = 0
        launching = true
        live = false
        pendingLaunch = false
        lastLaunchAt = now
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, kStartTimeout)
        try {
            // 原版隐私门/存储门要求的记录在合并包里可能缺失或被旧版本号写坏，启动前补齐
            HostedNavi.prepare(desktop)
            desktop.startActivity(Intent().setComponent(component).putExtra(kOwnerExtra, ownerId))
            Log.i(kLogTag, "已请求启动 ${component.className}")
        } catch (error: Exception) {
            Log.w(kLogTag, "无法启动托管界面", error)
            giveUp()
            scheduleRetry()
        }
    }

    /** 高德的启动任务是否已注册应用监控服务；独立桌面包里没有这个类，视为就绪。 */
    private fun amapReady(): Boolean {
        val service = try {
            Class.forName("com.amap.AppInterfaces").getMethod("getAppMonitorService").invoke(null)
        } catch (error: Throwable) {
            if (!readyChecked) {
                readyChecked = true
                Log.w(kLogTag, "高德服务就绪检查失败", error)
            }
            return true
        }
        val ready = service != null
        if (ready && !readyChecked) {
            readyChecked = true
            Log.i(kLogTag, "高德服务已就绪")
        }
        return ready
    }

    private fun scheduleLaunch(delay: Long) {
        if (closing || !registered) {
            return
        }
        pendingLaunch = true
        main.removeCallbacks(launchTask)
        main.postDelayed(launchTask, delay)
    }

    /** 启动失败后按退避间隔重试；后台或已达到重试上限时等待下次回到前台或布局变化。 */
    private fun scheduleRetry() {
        if (closing || !registered) {
            return
        }
        pendingLaunch = true
        if (!foreground || retryIndex >= kRetryDelays.size) {
            return
        }
        val delay = kRetryDelays[retryIndex]
        retryIndex++
        scheduleLaunch(delay)
    }

    /** 桌面关闭导航卡片：结束托管界面，之后不再自动重启。 */
    fun close() {
        closing = true
        live = false
        launching = false
        pendingLaunch = false
        main.removeCallbacks(timeout)
        main.removeCallbacks(launchTask)
        if (registered) {
            registered = false
            desktop.application.unregisterActivityLifecycleCallbacks(this)
        }
        if (latest === this) {
            latest = null
        }
        val target = activity
        // 先让桌面显示导航入口再撤掉托管画面，避免中间一帧卡片区域失去底色透出下层桌面。
        Native.publishInt(Channel.CARD, CardKey.MAP_EMBEDDED, 0)
        Native.cardHosted(ActivityViews.NAVIGATION, token, 0)
        detach(byFramework = false)
        activity = null
        target?.finish()
    }

    /** 把桌面的系统栏策略同步到承接焦点的透明主窗口。 */
    fun syncSystemBars() {
        shade?.let { DesktopSettings.applySystemBarsTo(it) }
    }

    /** 出画超时或启动失败：撤下卡片，保留独立打开入口并等待重试。 */
    private fun giveUp() {
        launching = false
        live = false
        pendingLaunch = true
        Native.publishInt(Channel.CARD, CardKey.MAP_EMBEDDED, 0)
        Native.cardHosted(ActivityViews.NAVIGATION, token, 0)
        desktop.activityViews.onHostedLiveChanged()
    }

    /**
     * 卡片矩形变化时同步子窗口的位置和尺寸。
     * @param left 桌面内容区内的像素横坐标
     * @param top 桌面内容区内的像素纵坐标
     * @param width 像素宽度
     * @param height 像素高度
     * @param enabled 布局稳定且无模态遮罩
     * @param layoutId 桌面提交的布局编号，同尺寸换位也要等定位完成
     */
    fun place(left: Int, top: Int, width: Int, height: Int, enabled: Boolean, layoutId: Long) {
        // 长按地图可在松手之前打开地点卡。遮罩接管触摸后，原生层不会再转发这次抬起。
        if (interactive && !enabled) {
            touchPoints?.let { touch(token, MotionEvent.ACTION_CANCEL, touchDown, SystemClock.uptimeMillis(), it) }
        }
        interactive = enabled
        if (width <= 0 || height <= 0) {
            return
        }
        val resized = bounds.width() != width || bounds.height() != height
        val layoutChanged = this.layoutId != layoutId
        if (layoutChanged) {
            this.layoutId = layoutId
            reported.fill(0) // 同一矩形也必须回报新布局的出画状态
        }
        val moved = bounds.left != left || bounds.top != top
        bounds.set(left, top, left + width, top + height)
        chrome?.setFullscreen(left == 0 && top == 0)
        if (resized || moved || !live) apply()
        if (live && !resized && !moved && !layoutChanged) return
        val view = decor
        if ((resized || layoutChanged) && live && view != null && view.isAttachedToWindow) {
            watchFrame(view, resized, layoutChanged, startup = pendingResize?.startup == true)
        }
        wakeBoundsWatcher()
        ensureStarted()
    }

    /** 冷启动和重新布局都要等当前窗口提交，先前尺寸或已销毁窗口的回调不能揭开遮罩。 */
    private fun watchFrame(view: View, resized: Boolean, layoutChanged: Boolean, startup: Boolean) {
        val request = Resize(chrome?.ResizeProbe(resized, layoutChanged || startup, startup), startup)
        pendingResize = request
        if (view.isHardwareAccelerated) {
            view.viewTreeObserver.registerFrameCommitCallback {
                if (decor === view && pendingResize === request) request.committed = true
            }
        } else {
            request.committed = true
        }
        view.invalidate()
    }

    /** 把当前卡片矩形写进界面窗口的布局参数；窗口已加入时同时通知窗口管理器。 */
    private fun apply() {
        val view = decor ?: return
        val params = view.layoutParams as? WindowManager.LayoutParams ?: return
        fill(params)
        if (added) {
            try {
                manager?.updateViewLayout(view, params)
                normalizeStoppedStateToken()
            } catch (error: Exception) {
                Log.w(kLogTag, "无法更新托管窗口位置", error)
            }
        }
    }

    /** 布局变化后按帧观察窗口实际矩形，等窗口管理器生效后再上报最终位置。 */
    private fun wakeBoundsWatcher() {
        watchUntil = SystemClock.uptimeMillis() + kBoundsWatchMillis
        if (!watching) {
            watching = true
            Choreographer.getInstance().postFrameCallback(boundsWatcher)
        }
    }

    /** 把托管窗口当前实际生效的矩形上报给原生，擦除区域据此收进窗口真正覆盖的范围。 */
    private fun reportWindowBounds() {
        val view = decor ?: return
        if (!added || !view.isAttachedToWindow) {
            return
        }
        val location = positions
        view.getLocationOnScreen(location)
        desktop.window.decorView.getLocationOnScreen(origin)
        val width = view.width
        val height = view.height
        if (width <= 0 || height <= 0) {
            return
        }
        val left = location[0] - origin[0]
        val top = location[1] - origin[1]
        val pending = pendingResize
        if (pending != null) {
            val atTarget = left == bounds.left && top == bounds.top &&
                width == bounds.width() && height == bounds.height()
            if (pending.committed && atTarget && pending.probe?.ready(width, height) != false) {
                if (pending.startup) Log.i(kLogTag, "地图首帧已就绪 ${width}x$height")
                pendingResize = null
            } else if (SystemClock.uptimeMillis() >= pending.deadline) {
                Log.w(kLogTag, "等待地图新帧超时，实际窗口 ${width}x$height，目标 $bounds")
                pendingResize = null
                // 只有实际到位并已提交的窗口可以回退到窗口帧。重排失败时恢复导航入口。
                if (!atTarget || !pending.committed) {
                    giveUp()
                    return
                }
            }
        }
        // 位置信息即时更新裁剪，出画状态控制启动和拖动遮罩，两者分别去重。
        val ready = pendingResize == null
        if (ready == reportedReady && left == reported[0] && top == reported[1] &&
            width == reported[2] && height == reported[3]) {
            return
        }
        reportedReady = ready
        reported[0] = left
        reported[1] = top
        reported[2] = width
        reported[3] = height
        Native.hostedBounds(ActivityViews.NAVIGATION, token, left, top, width, height, ready, layoutId)
    }

    /**
     * WindowManagerGlobal.setStoppedState 按 mParams 里各窗口参数的令牌匹配要停的窗口，
     * 再递归到该窗口 AttachInfo 的窗口令牌。托管窗口的 AttachInfo 令牌换成了桌面主窗口令牌（高德弹出层要挂在主窗口下），
     * 如果 mParams 里对应参数的令牌也是桌面主窗口令牌，递归到主窗口令牌时会再次命中托管窗口自身而栈溢出。
     * ActivityThread 在 resume 时还会用 ViewRootImpl.mWindowAttributes 调一次 updateViewLayout，把 mParams 里的令牌换回主窗口令牌。
     * 这里把 mParams 里托管窗口那份参数换成令牌为桌面 Activity 令牌的副本，并把 ViewRootImpl 与 Window 持有的参数令牌也换掉，
     * 之后系统再怎么 updateViewLayout 也不会把主窗口令牌写回 mParams；窗口管理器看到的仍是桌面主窗口令牌。
     */
    private fun normalizeStoppedStateToken() {
        val token = desktopToken ?: return
        val view = decor ?: return
        runCatching {
            val table = windows ?: return
            val index = table.views.indexOf(view)
            if (index < 0) return
            @Suppress("UNCHECKED_CAST")
            val params = table.params as MutableList<Any?>
            val current = params.getOrNull(index) as? WindowManager.LayoutParams ?: return
            if (current.token !== token) {
                val detached = WindowManager.LayoutParams().apply {
                    copyFrom(current)
                    this.token = token
                }
                params[index] = detached
            }
            val root = table.roots.getOrNull(index) ?: return
            val attributes = table.attributes.get(root) as? WindowManager.LayoutParams
            if (attributes != null && attributes.token !== token) {
                attributes.token = token
            }
            val windowParams = activity?.window?.attributes
            if (windowParams != null && windowParams.token !== token) windowParams.token = token
        }.onFailure { Log.w(kLogTag, "调整停窗令牌失败", it) }
    }

    /** 把桌面内容区内的触摸直接交给托管界面的视图树。 */
    fun enqueueTouch(value: Long, action: Int, down: Long, time: Long, points: FloatArray) {
        touches.enqueue(value, action, down, time, points)
    }

    private fun touch(value: Long, action: Int, down: Long, time: Long, points: FloatArray) {
        val target = activity
        if (!live || !interactive || !owns(value) || target == null) {
            return
        }
        val count = points.size / kStride
        if (count !in 1..pointers.size || count * kStride != points.size) return
        val masked = action and MotionEvent.ACTION_MASK
        if (masked == MotionEvent.ACTION_DOWN) {
            touchDown = down
        } else if (touchPoints == null || touchDown != down) {
            return
        }
        touchPoints = if (masked == MotionEvent.ACTION_UP || masked == MotionEvent.ACTION_CANCEL) null else points
        for (index in 0 until count) {
            val base = index * kStride
            pointers[index].id = points[base].toInt()
            coordinates[index].apply {
                x = points[base + 1] * bounds.width()
                y = points[base + 2] * bounds.height()
                pressure = if (points[base + 3] > 0f) points[base + 3] else 1f
                size = points[base + 4]
            }
        }
        val event = MotionEvent.obtain(down, time, action, count,
            pointers, coordinates, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try {
            target.dispatchTouchEvent(event)
        } catch (error: Throwable) {
            Log.w(kLogTag, "托管界面处理触摸失败", error)
        } finally {
            event.recycle()
        }
        chrome?.notifyTouch(action, points)
        // 触摸可能弹出新的窗口树，分发完再补挂焦点监听。
        if (masked == MotionEvent.ACTION_UP || masked == MotionEvent.ACTION_DOWN) scheduleRootsScan()
    }

    /**
     * 把一组布局参数改写成"桌面之下、卡片矩形"的子窗口参数。就地修改，系统随后读到的就是这组值。
     * @param params 待改写的布局参数
     */
    private fun fill(params: WindowManager.LayoutParams) {
        val origin = contentOrigin()
        params.type = kWindowTypeBelow
        params.token = desktop.window.decorView.windowToken
        params.format = PixelFormat.TRANSLUCENT
        params.gravity = Gravity.TOP or Gravity.LEFT
        params.x = origin[0] + bounds.left
        params.y = origin[1] + bounds.top
        params.width = bounds.width()
        params.height = bounds.height()
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        // 焦点由透明主窗口承接，内容子窗口不再参与焦点竞争。
        params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        params.windowAnimations = 0
        params.alpha = 1f
        // 系统 resume 时会带"前进导航"位比较软键盘模式，不一致就用 Activity 的主窗口参数 updateViewLayout，
        // 窗口类型会被改回主窗口而失败；这里预先带上同一个位，让那次比较相等。
        params.softInputMode = params.softInputMode or WindowManager.LayoutParams.SOFT_INPUT_IS_FORWARD_NAVIGATION
    }

    /** 桌面内容区在窗口内的像素原点。 */
    private fun contentOrigin(): IntArray {
        origin.fill(0)
        desktop.findViewById<View>(android.R.id.content)?.getLocationInWindow(origin)
        return origin
    }

    /**
     * onCreate 之后、系统 resume 之前，抢先把界面窗口作为桌面的下层子窗口加入。
     * 系统在 resume 时会把窗口类型强制改回主窗口再 addView，这里同时把 Activity 标记为"窗口已添加"，
     * 系统便只回调 onWindowAttributesChanged 而不再添加。
     * @param target 托管的 Activity
     */
    private fun configure(target: Activity) {
        val view = target.window.decorView
        decor = view
        manager = desktop.windowManager
        desktopToken = runCatching {
            Activity::class.java.getDeclaredField("mToken").apply { isAccessible = true }.get(desktop) as? android.os.IBinder
        }.getOrNull()
        token = sequence.incrementAndGet()
        live = false
        launching = false
        pendingLaunch = false
        retryIndex = 0
        stuckKicks = 0
        val params = WindowManager.LayoutParams(bounds.width(), bounds.height(), kWindowTypeBelow, 0, PixelFormat.TRANSLUCENT)
        params.softInputMode = target.window.attributes.softInputMode
        fill(params)
        // Activity 自己的窗口参数保持同一组值（系统随后只把类型改回主窗口再比较软键盘模式）。
        fill(target.window.attributes)
        view.addOnAttachStateChangeListener(attachListener)
        view.viewTreeObserver.addOnDrawListener(drawListener)
        hookedRoots.add(view)
        view.viewTreeObserver.addOnGlobalFocusChangeListener(focusListener)
        try {
            val windowManager = manager ?: throw IllegalStateException("桌面窗口管理器不可用")
            windowManager.addView(view, params)
            added = true
            normalizeStoppedStateToken()
            wakeBoundsWatcher()
            markWindowAdded(target)
            frameworkOwnsWindow = true
        } catch (error: Throwable) {
            Log.w(kLogTag, "无法把界面窗口挂到桌面之下", error)
            detach(byFramework = false)
            activity = null
            target.finish()
            giveUp()
            scheduleRetry()
            return
        }
        // 系统改完类型后把 Activity 的窗口参数再改回子窗口参数，应用自己 updateViewLayout 时不会把它变回主窗口。
        view.post {
            if (decor === view) {
                fill(target.window.attributes)
                normalizeStoppedStateToken()
            }
        }
        attachShade(target)
        chrome?.detach()
        chrome = HostedAmapChrome(target, HostedNavi.isDark(desktop.resources.configuration), ::scheduleRootsScan)
            .also {
                it.attach()
                it.setFullscreen(bounds.left == 0 && bounds.top == 0)
            }
        // 手机推送路线按登录与面板状态绑定服务，面板叠在高德主界面之上。
        if (target.componentName.className == component.className) {
            CarLinkHook.attach(target)
        }
    }

    /**
     * 让内容子窗口里的视图把桌面主窗口当作"所在窗口"。视图默认拿到的窗口令牌是子窗口自己的，
     * 而 PopupWindow 等子窗口只能挂在主窗口令牌下，否则系统拒绝添加；换成桌面主窗口后，
     * 应用内的弹出层直接显示在桌面之上并由系统分发触摸。
     * @param view 已挂到窗口树的内容根视图
     */
    private fun adoptMainWindowToken(view: View) {
        try {
            val info = View::class.java.getDeclaredField("mAttachInfo").apply { isAccessible = true }.get(view)
            info.javaClass.getDeclaredField("mWindowToken").apply {
                isAccessible = true
                set(info, desktop.window.decorView.windowToken)
            }
        } catch (error: Throwable) {
            Log.w(kLogTag, "无法替换内容窗口的窗口令牌，弹出层可能被系统拒绝", error)
        }
    }

    /**
     * 让系统相信界面窗口已经添加：resume 时不再自己 addView 全屏主窗口，也不会把类型改回主窗口。
     * ActivityThread 的启动记录里已有窗口时整段添加逻辑都会跳过，DecorView 和可见性状态由这里补齐。
     * @param target 托管的 Activity
     */
    private fun markWindowAdded(target: Activity) {
        val tokenField = Activity::class.java.getDeclaredField("mToken")
        tokenField.isAccessible = true
        val token = tokenField.get(target)
        val thread = Class.forName("android.app.ActivityThread").getMethod("currentActivityThread").invoke(null)
        val activities = thread.javaClass.getDeclaredField("mActivities").apply { isAccessible = true }.get(thread)
        val record = (activities as Map<*, *>)[token]
            ?: throw IllegalStateException("找不到 Activity 的启动记录")
        record.javaClass.getDeclaredField("window").apply { isAccessible = true }.set(record, target.window)
        Activity::class.java.getDeclaredField("mDecor").apply {
            isAccessible = true
            set(target, target.window.decorView)
        }
        Activity::class.java.getDeclaredField("mWindowAdded").apply {
            isAccessible = true
            setBoolean(target, true)
        }
    }

    /**
     * 给托管 Activity 挂一个全透明、不可触摸的主窗口。栈顶 Activity 没有自己的窗口时系统不会把焦点
     * 交给任何窗口，键盘事件和输入法都会失效；这个窗口只负责承接焦点、按键和输入法目标。
     * @param target 托管的 Activity
     */
    private fun attachShade(target: Activity) {
        val tokenField = Activity::class.java.getDeclaredField("mToken")
        tokenField.isAccessible = true
        val root = ShadeRoot(target) { desktop.activityViews.onHostedBack() }
        val anchor = ImeAnchor(target)
        anchor.resolve = { focusedEditor?.takeIf { it.isAttachedToWindow && it.onCheckIsTextEditor() } }
        root.addView(anchor)
        // 宿主 Activity 的主窗口不交给系统添加（DecorView 挂在桌面之下的子窗口里），
        // 但窗口管理器仍会按主窗口（TYPE_BASE_APPLICATION）计算切换动画的布局参数、输入法与可见性：
        // 没有主窗口时 AppTransitionController.getAnimLp 取到空参数，WMS 在 AppTransition.loadAnimation 抛空指针，
        // 后续窗口（本窗口、权限弹窗、输入法）无法完成布局显示。透明主窗口正好充当这个主窗口。
        // 透明窗只需容纳 1px 输入锚点。保持全高让系统按屏幕底部计算键盘 inset，
        // 避免再为一整屏透明像素分配多缓冲并做全屏混合。
        val params = WindowManager.LayoutParams(1, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_BASE_APPLICATION,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR,
            PixelFormat.TRANSLUCENT).apply {
            token = tokenField.get(target) as android.os.IBinder
            gravity = Gravity.START or Gravity.TOP
            windowAnimations = 0
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            setTitle("HostedShade")
        }
        shade = root
        this.anchor = anchor
        root.setOnApplyWindowInsetsListener { _, insets ->
            // 输入法和系统栏的 insets 落在这个窗口上，转交给真正显示内容的下层子窗口。
            decor?.let { it.dispatchApplyWindowInsets(insets) }
            insets
        }
        own?.addView(root, params)
        DesktopSettings.applySystemBarsTo(root)
        Log.i(kLogTag, "透明主窗口已加入，用于承接焦点")
    }

    /**
     * 拆掉界面窗口与透明主窗口。
     * @param byFramework Activity 正在被系统销毁：系统看到"窗口已添加"标记后会自己移除界面窗口，这里不能再移
     */
    private fun detach(byFramework: Boolean) {
        val view = decor
        val target = activity
        input.removeCallbacksAndMessages(null)
        touches.clear()
        touchPoints = null
        main.removeCallbacks(scanRoots)
        rootsScanPosted = false
        releaseEditor()
        CarLinkHook.detach()
        if (watching) Choreographer.getInstance().removeFrameCallback(boundsWatcher)
        for (root in hookedRoots) {
            if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnGlobalFocusChangeListener(focusListener)
        }
        hookedRoots.clear()
        decor = null
        if (view != null) {
            view.removeOnAttachStateChangeListener(attachListener)
            view.viewTreeObserver.removeOnDrawListener(drawListener)
            if (attached || added) {
                attached = false
                if (byFramework && frameworkOwnsWindow) {
                    // 交给系统的 handleDestroyActivity 移除，否则它会因视图已不在而抛异常。
                } else {
                    if (frameworkOwnsWindow) {
                        // 我们先于系统移除：撤掉标记，系统销毁 Activity 时才不会重复移除。
                        runCatching {
                            Activity::class.java.getDeclaredField("mWindowAdded").apply {
                                isAccessible = true
                                setBoolean(target, false)
                            }
                        }
                    }
                    try {
                        manager?.removeViewImmediate(view)
                    } catch (error: Exception) {
                        Log.w(kLogTag, "移除托管窗口失败", error)
                    }
                }
            }
        }
        frameworkOwnsWindow = false
        added = false
        attached = false
        watching = false
        pendingResize = null
        reported.fill(0)
        shade?.let { root ->
            try {
                own?.removeViewImmediate(root)
            } catch (error: Exception) {
                Log.w(kLogTag, "移除透明主窗口失败", error)
            }
        }
        shade = null
        anchor = null
        chrome?.detach()
        chrome = null
        density?.restore()
        density = null
        manager = null
        own = null
        token = 0L
    }

    /** 在 Activity 创建之前记下它自己的 WindowManager：Dialog、Popup 等仍通过它挂到栈顶 Activity 上。 */
    private fun hijack(target: Activity) {
        activity = target
        own = target.windowManager
        syncAppearance()
        // 高德在 onCreate 里缓存图文尺寸，之后换位只改窗口几何。
        density?.restore()
        density = HostedDensity(target).also { it.apply() }
        Log.i(kLogTag, "已接管 ${target.javaClass.name} 的界面窗口")
    }

    override fun onActivityPreCreated(target: Activity, savedInstanceState: Bundle?) {
        if (target.componentName.className == kAccountActivity && !closing && activity != null) {
            // 手动登录和地点页的登录请求都会经过这里，在高德创建登录页面之前准备好业务服务。
            prepareAccountService()
            return
        }
        if (target.componentName != component) {
            return
        }
        // 托管组件只由本进程的桌面卡片使用：不管 Intent 带没带旧归属标记都接管，
        // 否则系统会按普通 Activity 给它加上全屏主窗口，高德界面就整屏盖住桌面。
        if (closing) {
            return
        }
        disarmSafeMode(target)
        hijack(target)
    }

    /** 17.06 的 isLogin 只初始化账号核心。通过高德自己的惰性入口获取 BizService，初始化由 SDK 同步。 */
    private fun prepareAccountService() {
        runCatching {
            HostedPhoneAccount.businessService()
            Log.i(kLogTag, "高德账号业务服务已就绪")
        }.onFailure {
            // 高德更新后即使接口变化，也要保留原生登录入口。不打印可能包含账号参数的异常内容。
            Log.w(kLogTag, "高德账号业务服务初始化失败 ${it.javaClass.simpleName}")
        }
    }

    /**
     * 托管的桌面进程在调试或强行停止时会被反复杀掉，高德把这种非正常退出计数到 2 次后
     * 会把 NewMapActivity 换成 SafeModeActivity 全屏页（而且会反复重启、无法退出）。
     * 在 NewMapActivity 检查安全模式标志之前清掉静态标志与计数文件，让托管界面照常启动。
     */
    private fun disarmSafeMode(target: Activity) {
        runCatching {
            val helper = Class.forName("com.autonavi.minimap.app.safemode.SafeModeHelper")
            val armed = runCatching { helper.getDeclaredField("f").apply { isAccessible = true }.getBoolean(null) }
                .getOrDefault(false)
            if (!armed) return
            for (name in arrayOf("f", "g")) {
                val field = runCatching { helper.getDeclaredField(name) }.getOrNull() ?: continue
                field.isAccessible = true
                field.setBoolean(null, false)
            }
            val versionDir = runCatching { helper.getMethod("c").invoke(null) as? String }.getOrNull()
            if (versionDir != null) java.io.File(versionDir, "crashCounter").delete()
            java.io.File(target.filesDir, "crash.tag").delete()
            Log.i(kLogTag, "已清除高德安全模式状态")
        }.onFailure { Log.w(kLogTag, "清除高德安全模式状态失败", it) }
    }

    override fun onActivityPostCreated(target: Activity, savedInstanceState: Bundle?) {
        if (target === activity && target.componentName == component) {
            configure(target)
            return
        }
        if (target is DesktopActivity || target.packageName != desktop.packageName) {
            return
        }
        // 搜索和地点详情也可能要求登录。此处 finish 会在窗口显示前取消高德等待的验证。
        if (target.componentName.className in kAccountWindows) {
            if (target.componentName.className == kAccountActivity) {
                configureAccountDialog(target)
            }
            Log.i(kLogTag, "高德账号验证窗口已创建 ${target.componentName.shortClassName}")
            return
        }
        // 高德自己的主界面 / 外部 scheme 入口被深链、推送等入口拉起：它们是全屏窗口，
        // 托管期间把来意转交给托管实例（singleTask，走 onNewIntent）。
        // 不能从 Activity 调 startActivity（高德重写了它转给自己的 presenter），和手机推送路线一样从应用上下文发。
        if (target.componentName.className == kAmapMain || target.componentName.className == kAmapScheme) {
            val hosted = activity
            if (hosted != null && !closing && target.intent != null) {
                Log.i(kLogTag, "高德主界面被其它入口拉起，转交给托管实例")
                val forward = Intent(target.intent).setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                desktop.applicationContext.startActivity(forward)
            }
            target.finish()
            return
        }
        // 其余本包全屏页仍维持原有处理，避免未被接管的托管组件等盖住桌面。
        Log.i(kLogTag, "已拦截高德独立页面 ${target.componentName.className}")
        target.finish()
    }

    /** 只向发起操作的托管会话投递，避免窗口重建后把账号页打开在另一张卡片里。 */
    fun openMapSetting(id: Int): Boolean {
        val setting = MapSetting.entries.firstOrNull { it.id == id } ?: return false
        val session = token
        return main.post {
            if (session != token || !live || closing || chrome?.openSetting(setting) != true) {
                Native.publishText(Channel.SETTINGS, SettingsKey.MESSAGE, "${setting.title}暂不可用")
            }
        }
    }

    /** 在托管的高德里直接起驾车导航（终点经纬度与名称）；托管界面还没建好时返回 false。 */
    fun startNavigation(lon: Double, lat: Double, name: String): Boolean {
        if (activity == null) {
            return false
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { chrome?.startNavigation(lon, lat, name) }
            return true
        }
        return chrome?.startNavigation(lon, lat, name) ?: false
    }

    /** 结束导航。 */
    fun stopNavigation(): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { chrome?.stopNavigation() }
            return activity != null
        }
        return chrome?.stopNavigation() ?: false
    }

    override fun onActivityResumed(target: Activity) {
        if (target !== activity) {
            return
        }
        chrome?.refreshPhoneAccount()
        syncAppearance()
        launching = false
        pendingLaunch = false
        retryIndex = 0
        stuckKicks = 0
        hookRoots()
        normalizeStoppedStateToken()
        decor?.let {
            apply()
            it.requestLayout()
            it.invalidate()
        }
        main.removeCallbacks(timeout)
        if (!live) {
            main.postDelayed(timeout, kStartTimeout)
        }
        Log.i(kLogTag, "托管界面已进入前台")
    }

    override fun onActivityDestroyed(target: Activity) {
        if (target !== activity) {
            return
        }
        Log.i(kLogTag, "托管界面已销毁 closing=$closing")
        val oldToken = token
        val wasLive = live
        detach(byFramework = true)
        activity = null
        live = false
        launching = false
        stuckKicks = 0
        main.removeCallbacks(timeout)
        // 返回已有桌面可能销毁栈顶的地图 Activity。正常重建期间保持图标，不闪独立打开入口。
        val restarting = !closing && registered
        Native.cardHosted(ActivityViews.NAVIGATION, oldToken, if (restarting && wasLive) 2 else 0)
        Native.publishInt(Channel.CARD, CardKey.MAP_EMBEDDED, 0)
        if (wasLive) {
            desktop.activityViews.onHostedLiveChanged()
        }
        if (restarting) {
            retryIndex = 0
            relaunchAfter = SystemClock.uptimeMillis() + 500L
            scheduleLaunch(500L)
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {
        if (activity === desktop || activity === this.activity) {
            normalizeStoppedStateToken()
        }
    }
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
}
