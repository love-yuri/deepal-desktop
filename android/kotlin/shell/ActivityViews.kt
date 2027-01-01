package dev.deepal.desktop.shell

import dev.deepal.desktop.DesktopActivity
import dev.deepal.desktop.Native
import dev.deepal.desktop.core.CardKey
import dev.deepal.desktop.core.Worker
import dev.deepal.desktop.core.Channel
import dev.deepal.desktop.core.ShellKey
import dev.deepal.desktop.core.Workers
import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong
import android.util.Log
import android.view.Display
import android.view.InputEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager

private const val kLogTag = "ActivityViews" // 日志标签

/** resize 返回后先等生产者送帧，再等 GL 确认该帧不是黑屏。 */
private enum class ResizeStage { Idle, AwaitFrame, AwaitSample }

/** 每个槽位独占一个虚拟屏。Android 生产帧，原生事件线程在自己的 EGL 上下文消费。 */
class ActivityViews(private val activity: DesktopActivity) {
    companion object {
        const val NAVIGATION = 0
        const val APPLICATION = 1
        private val navigationPackages = listOf("com.autonavi.amapauto", "com.autonavi.minimap", "com.tinnove.wecarnavi")
        private const val kStartTimeout = 10000L
        private val sequence = AtomicLong()
    }

    private val main = Handler(Looper.getMainLooper())
    private val displays by lazy { activity.getSystemService(DisplayManager::class.java) }
    private val slots = mutableMapOf(NAVIGATION to Slot(NAVIGATION))
    /** 包内自带托管界面时导航卡片走同进程窗口托管，不再创建虚拟屏。 */
    private val hostedComponent by lazy { HostedCard.component(activity) }
    private val hosted by lazy { hostedComponent?.let { HostedCard(activity, it) } }
    val hostedActive: Boolean get() = hostedComponent != null

    /** 先呈现桌面再允许创建地图窗口，卡片的目标矩形可能已经由布局送到。 */
    fun onDesktopPresented() {
        hosted?.start()
    }
    @Volatile private var application: ComponentName? = null
    private val memory = CardMemory(activity) { Workers.run(Worker.Io, it) }
    private var active = false
    private var desktopOnTop = false
    private var overlay = false

    fun onDesktopTopChanged(onTop: Boolean) {
        desktopOnTop = onTop
        syncFocus()
    }

    fun onOverlayChanged(visible: Boolean) {
        if (overlay == visible) return
        overlay = visible
        syncFocus()
    }

    /** 托管界面出画或撤下后重新核对焦点策略。 */
    fun onHostedLiveChanged() {
        syncFocus()
    }

    /** 合并包的高德窗口使用桌面当前的外观。 */
    fun onDesktopAppearanceChanged() {
        hosted?.syncAppearance()
    }

    /** 桌面一侧等待中的运行时权限申请已结束，放行被延迟的托管界面启动。 */
    fun hostedPermissionsSettled() {
        hosted?.onPermissionsSettled()
    }

    /** 转发触摸时主窗只接收指针，避免每次按下都夺走应用焦点并取消其按压状态。 */
    private fun syncFocus() {
        val flag = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        // 弹层仍由同一个 NativeActivity 接收触摸。不要在副屏应用前台时清除
        // FLAG_NOT_FOCUSABLE，否则系统可能把桌面留在失焦状态，后续触摸要等到
        // Activity 重新 resume 才会恢复。卡片区域在 native 侧已按弹层状态清空，
        // 继续保持不可聚焦不会让弹层下方的卡片收到输入。
        val cardNeedsRelay = slots.values.any { it.live }
        val relay = active && !desktopOnTop && cardNeedsRelay
        if (relay != (activity.window.attributes.flags and flag != 0)) {
            activity.window.setFlags(if (relay) flag else 0, flag)
        }
    }

    fun select(component: ComponentName?) {
        slots.remove(APPLICATION)?.close()
        application = component
        if (component != null) slots[APPLICATION] = Slot(APPLICATION)
    }

    fun place(slot: Int, width: Int, height: Int, interactive: Boolean) {
        slots[slot]?.place(width, height, interactive)
        syncFocus()
    }

    /** 原生同步托管窗口在桌面内容区内的像素矩形。 */
    fun hostedPlace(slot: Int, left: Int, top: Int, width: Int, height: Int, interactive: Boolean, layoutId: Long) {
        if (slot == NAVIGATION) hosted?.place(left, top, width, height, interactive, layoutId)
    }

    /** 托管界面持有焦点时的返回键：桌面有弹层就交给桌面关闭并返回 true，否则留给托管界面。 */
    fun onHostedBack(): Boolean {
        if (!activity.backIntercepting) return CarLinkHook.dismissIfShowing()
        Native.publishInt(Channel.SHELL, ShellKey.BACK, 0)
        return true
    }

    /** 仅托管高德支持在卡片内打开设置。 */
    fun openMapSetting(id: Int): Boolean = hosted?.openMapSetting(id) ?: false

    /** 在托管的高德里直接起驾车导航；没有托管界面（独立桌面包或未出画）时返回 false。 */
    fun hostedStartNavi(lon: Double, lat: Double, name: String): Boolean = hosted?.startNavigation(lon, lat, name) ?: false

    /** 结束托管高德里的导航。 */
    fun hostedStopNavi(): Boolean = hosted?.stopNavigation() ?: false

    /** 托管界面承接焦点时，系统栏策略要套到它的透明主窗口上。 */
    fun hostedSystemBars() {
        hosted?.syncSystemBars()
    }

    fun sample(token: Long, status: Int) {
        slots.values.firstOrNull { it.token == token }?.sample(status)
    }

    fun touch(token: Long, action: Int, down: Long, time: Long, points: FloatArray) {
        val card = hosted
        if (card != null && card.owns(token)) {
            // 托管界面与系统输入使用同一主循环。异步消息可越过界面遍历屏障，避免 MOVE 排队追赶。
            card.enqueueTouch(token, action, down, time, points)
            return
        }
        activity.runOnUiThread {
            if (!activity.isDestroyed) slots.values.firstOrNull { it.token == token }?.touch(action, down, time, points)
        }
    }

    fun launch(slot: Int): Boolean {
        val intent = launchIntent(slot) ?: return false
        activity.runOnUiThread {
            if (activity.isDestroyed) return@runOnUiThread
            slots[slot]?.giveUp("用户请求独立打开")
            runCatching {
                activity.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle())
            }.onFailure { Log.w(kLogTag, "无法独立启动应用", it) }
        }
        return true
    }

    fun cardMemory(): Array<ByteArray> = memory.snapshot()

    private fun updateMemoryTargets() {
        fun target(slot: Int) = slots[slot]?.takeIf { active && it.live }?.memoryTarget
        memory.update(target(NAVIGATION), target(APPLICATION))
    }

    fun resume() {
        active = true
        updateMemoryTargets()
        slots.values.forEach { it.arrange() }
        syncFocus()
        hosted?.onDesktopForeground()
    }

    fun pause() {
        active = false
        updateMemoryTargets()
        slots.values.forEach { it.suspendInput() }
        syncFocus()
        hosted?.onDesktopBackground()
    }

    fun close() {
        active = false
        hosted?.close()
        slots.values.forEach { it.close() }
        slots.clear()
        application = null
    }

    private fun launchIntent(slot: Int): Intent? = when (slot) {
        NAVIGATION -> navigationPackages.firstNotNullOfOrNull { activity.packageManager.getLaunchIntentForPackage(it) }
        APPLICATION -> application?.let { Intent.makeMainActivity(it) }
        else -> null
    }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** 生命周期、输入状态和任务启动都在 Android 主线程串行处理。 */
    private inner class Slot(private val slot: Int) {
        var token = 0L
            private set
        private var target: VirtualDisplay? = null
        private var remote: RemoteCardDisplay? = null
        private val displayId: Int get() = remote?.id ?: target?.display?.displayId ?: 0
        private var awaitingShell = false
        private var texture: SurfaceTexture? = null
        private var surface: Surface? = null
        private var width = 0
        private var height = 0
        private var displayedWidth = 0
        private var displayedHeight = 0
        private var resizeStage = ResizeStage.Idle
        private var factoryNavigation = false
        private val outputWidth get() = cardOutputWidth(width, height, factoryNavigation)
        private val outputHeight get() = height
        private var enabled = false
        private var inputEnabled = false
        val interactive get() = live && inputEnabled
        var memoryTarget: CardMemory.Target? = null
            private set
        var live = false
            private set(value) {
                field = value
                updateMemoryTargets()
            }
        private val recovery = CardRecovery(slot == NAVIGATION)
        private var launchToken = 0
        private var direct: DisplayTouch? = null
        private var gesture: TouchPacket? = null
        private var started = false
        private var changed = false
        private val timeout = Runnable {
            if (enabled && active && started && (!live || resizeStage != ResizeStage.Idle)) {
                giveUp("等待应用出画超时", transient = true)
            }
        }
        private val probe = object : Runnable {
            override fun run() {
                if (!active || !enabled || displayId <= 0 || !started) return
                // 静态界面无需反复读回同一帧；疑似黑屏时继续复核。
                if (changed || recovery.checkingBlack) {
                    changed = false
                    Native.postFrame(slot, token, null, 2)
                }
                if (live) main.postDelayed(this, 1000L)
            }
        }

        fun place(w: Int, h: Int, allowInput: Boolean) {
            val wasEnabled = enabled
            enabled = w > 0 && h > 0
            inputEnabled = enabled && allowInput
            if (!enabled) return suspendInput()
            val resized = width != w || height != h
            if (wasEnabled && !resized && displayedWidth == outputWidth && displayedHeight == outputHeight) {
                // 首次展开结束，只打开输入，不重启应用或重置首帧超时。
                if (!inputEnabled) suspendGesture()
                if (interactive) Log.i(kLogTag, "[$slot] 卡片触摸已就绪 #$displayId")
                return
            }
            if (resized) {
                suspendInput()
                recovery.resized(SystemClock.uptimeMillis())
                width = w
                height = h
            }
            var displayChanged = false
            if (displayId > 0 && (displayedWidth != outputWidth || displayedHeight != outputHeight)) {
                val outW = outputWidth
                val outH = outputHeight
                try {
                    texture?.setDefaultBufferSize(outW, outH)
                    val dpi = android.content.res.Resources.getSystem().displayMetrics.densityDpi
                    target?.resize(outW, outH, dpi)
                    remote?.resize(outW, outH, dpi)
                    displayedWidth = outW
                    displayedHeight = outH
                    displayChanged = true
                    if (live) resizeStage = ResizeStage.AwaitFrame else publishDisplaySize()
                    Log.i(kLogTag, "[$slot] 副屏 #$displayId ${outW}x$outH，卡片 ${width}x$height")
                } catch (error: Exception) {
                    return giveUp("虚拟屏尺寸更新失败", error, transient = true)
                }
            }
            if (resized && !displayChanged && displayId > 0 && resizeStage == ResizeStage.Idle) {
                // 输出尺寸相同，只改变了可见裁剪，不需要等待新缓冲区。
                publishDisplaySize()
            }
            arrange()
            if (live && (resized || displayChanged)) refreshSplit(false)
        }

        /** 向原生渲染器同步虚拟屏输出尺寸和实际可见的卡片尺寸；原厂导航窄卡由原生只取左侧。 */
        private fun publishDisplaySize() {
            if (width <= 0 || height <= 0) return
            Native.cardViewport(slot, outputWidth, outputHeight, width, height)
        }

        /** 原厂导航窄卡进入左侧分屏状态；其余布局和宽卡恢复正常界面。 */
        private fun refreshSplit(toggle: Boolean) {
            if (slot != NAVIGATION || !factoryNavigation || !live || displayId <= 0) return
            CardSplitSetting.apply(activity.applicationContext, width > 0 && width <= height, toggle)
        }

        fun suspendInput() {
            main.removeCallbacks(probe)
            main.removeCallbacks(timeout)
            suspendGesture()
        }

        private fun suspendGesture() {
            gesture?.let { forward(it.cancel()) }
            gesture = null
        }

        fun arrange(shellReady: Boolean = false) {
            if (!enabled || !active || recovery.failed || awaitingShell) return
            // 导航已由同进程托管界面承载，这个槽位不再创建虚拟屏。
            if (slot == NAVIGATION && hosted != null) return
            if (displayId > 0) {
                if (started) beginProbe()
                Native.postFrame(slot, token, null, 1)
                return
            }
            val intent = launchIntent(slot)
            val component = intent?.component
            if (component == null || !component.packageName.matches(Regex("[A-Za-z0-9._]+")) ||
                !component.className.matches(Regex("[A-Za-z0-9._$]+"))) {
                giveUp("没有可用的应用入口")
                return
            }
            // 入口由 shell 启动，但随后应用会以自己的 UID 打开二级页，非受信副屏会被系统拒绝。
            val platform = listOf("INTERNAL_SYSTEM_WINDOW", "ADD_TRUSTED_DISPLAY", "INJECT_EVENTS").all {
                activity.checkSelfPermission("android.permission.$it") == PackageManager.PERMISSION_GRANTED
            }
            if (!platform && !shellReady) {
                awaitingShell = true
                val request = ++launchToken
                LocalAdb.ensure(activity) { ok ->
                    if (request != launchToken) return@ensure
                    awaitingShell = false
                    if (ok) arrange(shellReady = true) else giveUp("受信显示或触摸助手不可用")
                }
                return
            }
            val request = ++launchToken
            factoryNavigation = slot == NAVIGATION && component.packageName == "com.tinnove.wecarnavi"
            if (factoryNavigation) CardSplitSetting.reset(activity.applicationContext)
            try {
                createSurface()
                val output = checkNotNull(surface)
                val dpi = android.content.res.Resources.getSystem().displayMetrics.densityDpi
                if (platform) {
                    target = createCardDisplay(checkNotNull(displays), slot, outputWidth, outputHeight, dpi, output)
                } else {
                    remote = RemoteCardDisplay(slot, outputWidth, outputHeight, dpi, output) {
                        main.post { if (request == launchToken) giveUp("受信显示助手已断开", transient = true) }
                    }
                }
                publishDisplaySize()
            } catch (error: Exception) {
                giveUp("无法创建受信虚拟显示器", error, transient = true)
                return
            }
            val id = displayId
            memoryTarget = CardMemory.Target(component.packageName, remote?.id ?: 0)
            Log.i(kLogTag, "[$slot] 受信显示器 #$id ${outputWidth}x$outputHeight")
            if (platform) {
                val manager = activity.getSystemService(ActivityManager::class.java)
                if (!runCatching { manager?.isActivityStartAllowedOnDisplay(activity, id, intent) == true }.getOrDefault(false)) {
                    giveUp("系统不允许在副屏启动应用")
                    return
                }
                direct = DisplayTouch.authorized(activity)
                if (direct == null) return giveUp("无法获得触摸转发权限")
                try {
                    activity.startActivity(intent, ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle())
                } catch (error: Exception) {
                    giveUp("应用启动失败", error, transient = true)
                    return
                }
                Log.i(kLogTag, "[$slot] 已请求在显示器 #${id} 启动 ${intent.component?.packageName}")
                beginProbe()
                return
            }
            launchViaShell(component, checkNotNull(remote), request)
        }

        /** 在后台通过创建此屏的常驻助手启动，仅接受当前会话的回调。 */
        private fun launchViaShell(component: ComponentName, display: RemoteCardDisplay, request: Int) {
            Workers.run(Worker.Io) {
                val error = runCatching { display.launch(component) }.exceptionOrNull()
                main.post {
                    if (request != launchToken || remote !== display || recovery.failed) return@post
                    if (error != null) return@post giveUp("常驻助手启动应用失败", error, transient = true)
                    Log.i(kLogTag, "[$slot] Binder 已请求在显示器 #${display.id} 启动 ${component.packageName}")
                    beginProbe()
                }
            }
        }

        /** SurfaceTexture(false) 不绑定主线程的 EGL，上下文丢失后替换输出面并保留任务。 */
        private fun createSurface() {
            val outW = outputWidth
            val outH = outputHeight
            val next = SurfaceTexture(false)
            next.setDefaultBufferSize(outW, outH)
            val output = Surface(next)
            try {
                target?.surface = output
                remote?.replace(output)
            } catch (error: Exception) {
                output.release()
                next.release()
                throw error
            }
            releaseSurface()
            surface = output
            texture = next
            token = sequence.incrementAndGet()
            displayedWidth = outW
            displayedHeight = outH
            publishDisplaySize()
            Native.postFrame(slot, token, next, 0)
            next.setOnFrameAvailableListener({ source ->
                if (source !== texture) return@setOnFrameAvailableListener
                if (resizeStage == ResizeStage.AwaitFrame) {
                    resizeStage = ResizeStage.AwaitSample
                    if (enabled && active && started) {
                        main.removeCallbacks(probe)
                        main.post(probe)
                    }
                }
                if (active) {
                    changed = true
                    Native.postFrame(slot, token, null, 1)
                    // 首帧可能是纯黑帧。新纹理到达时复核，合并尚未处理的通知。
                    if (enabled && !live && started && !main.hasCallbacks(probe)) main.post(probe)
                }
            }, main)
        }

        private fun releaseSurface() {
            resizeStage = ResizeStage.Idle
            if (token != 0L) Native.postFrame(slot, token, null, 0)
            token = 0L
            texture?.setOnFrameAvailableListener(null)
            surface?.release()
            texture?.release()
            surface = null
            texture = null
        }

        private fun beginProbe() {
            started = true
            changed = true
            main.removeCallbacks(probe)
            main.removeCallbacks(timeout)
            if (!active || !enabled) return
            if (!live || resizeStage != ResizeStage.Idle) main.postDelayed(timeout, kStartTimeout)
            // 启动请求返回前可能已有画面，先检查当前纹理。
            main.post(probe)
        }

        /** 回报取自 GL 实际采样的虚拟屏内容。命令被受理不代表启动成功。 */
        fun sample(status: Int) {
            if (status == -2) {
                suspendInput()
                recovery.resetSamples()
                live = false
                if (slot == NAVIGATION) Native.publishInt(Channel.CARD, CardKey.MAP_EMBEDDED, 0)
                syncFocus()
                try {
                    createSurface()
                    if (started) beginProbe()
                } catch (error: Exception) {
                    giveUp("无法重建虚拟屏输出", error, transient = true)
                }
                return
            }
            if (status < 0) return giveUp("无法采样外部纹理", transient = true)
            if (!started || !enabled || !active) return
            // arrange() 也会请求复查旧纹理，不能用它确认尺寸变更。
            if (resizeStage == ResizeStage.AwaitFrame) return
            if (status == 0) {
                if (live && recovery.sustainedBlack(SystemClock.uptimeMillis())) {
                    giveUp("虚拟屏持续黑帧", transient = true)
                }
                return
            }
            recovery.resetSamples()
            if (resizeStage == ResizeStage.AwaitSample) {
                resizeStage = ResizeStage.Idle
                main.removeCallbacks(timeout)
                publishDisplaySize()
            }
            if (live) return
            live = true
            main.removeCallbacks(timeout)
            main.removeCallbacks(probe)
            main.postDelayed(probe, 1000L)
            syncFocus()
            Log.i(kLogTag, "[$slot] GL 已收到非黑画面 ${outputWidth}x$outputHeight，卡片 ${width}x$height")
            if (interactive) Log.i(kLogTag, "[$slot] 卡片触摸已就绪 #$displayId")
            if (slot == APPLICATION) {
                Native.publishInt(Channel.CARD, CardKey.APP_STATE, 1)
            } else {
                publishDisplaySize()
                refreshSplit(true)
                Native.publishInt(Channel.CARD, CardKey.MAP_EMBEDDED, 1)
            }
        }

        private fun forward(packet: TouchPacket): Boolean {
            val injector = direct ?: return ShellTouchClient.forward(packet)
            val event = packet.toMotionEvent()
            return try {
                injector.forward(event, packet.displayId)
            } finally {
                event.recycle()
            }
        }

        fun touch(action: Int, down: Long, time: Long, points: FloatArray) {
            if (!active || !interactive) return
            val display = displayId
            if (display <= 0) return
            val packet = runCatching {
                TouchPacket.fromCard(display, action, down, time, points, width, height)
            }.getOrNull()
            if (packet == null || packet.maskedAction() == MotionEvent.ACTION_CANCEL) {
                gesture?.let { forward(it.cancel()) }
                gesture = null
                return
            }
            if (!packet.follows(gesture)) return
            if (!forward(packet)) {
                giveUp("触摸转发不可用", transient = true)
                return
            }
            gesture = packet.afterEvent()
        }

        fun close() {
            launchToken++
            awaitingShell = false
            recovery.resetSamples()
            changed = false
            if (slot == NAVIGATION && factoryNavigation) {
                CardSplitSetting.apply(activity.applicationContext, false)
            }
            suspendInput()
            target?.release()
            target = null
            remote?.release()
            remote = null
            releaseSurface()
            started = false
            memoryTarget = null
            live = false
            factoryNavigation = false
            displayedWidth = 0
            displayedHeight = 0
            direct = null
            syncFocus()
        }

        fun giveUp(reason: String, error: Throwable? = null, transient: Boolean = false) {
            // 首帧超时也可能是旧任务迁移失败。只重试已发出启动请求的前台会话。
            val retry = recovery.fail(transient, restart = active && enabled && started)
            Log.w(kLogTag, "[$slot] $reason，" + if (retry) "重建导航副屏" else "保留独立打开入口", error)
            close()
            if (slot == APPLICATION) Native.publishInt(Channel.CARD, CardKey.APP_STATE, 2) else Native.publishInt(Channel.CARD, CardKey.MAP_EMBEDDED, 0)
            if (retry) arrange()
        }
    }
}

/** 仅供已持有 INJECT_EVENTS 的平台签名系统桌面转发触摸，永不向主显示器注入。 */
private class DisplayTouch(context: Context) {
    private val input = context.getSystemService(InputManager::class.java)
    private val setDisplay = InputEvent::class.java.getMethod("setDisplayId", Integer.TYPE)
    private val dispatch = InputManager::class.java.getMethod("injectInputEvent", InputEvent::class.java, Integer.TYPE)

    /** 把原生输入队列中的真实触摸原样转给应用所在的虚拟显示器。 */
    fun forward(event: MotionEvent, display: Int): Boolean {
        return try {
            setDisplay.invoke(event, display)
            dispatch.invoke(input, event, 0) == true
        } catch (error: ReflectiveOperationException) {
            Log.w(kLogTag, "系统未开放触摸转发接口", error)
            false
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
