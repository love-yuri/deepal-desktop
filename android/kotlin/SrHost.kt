package dev.deepal.desktop

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.HardwareBuffer
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.IInterface
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicReference

private const val kLogTag = "SrHost" // 日志标签
private const val kFactoryDescriptor = "com.cocos.aidl.ICocosBinderFactory" // 渲染实例工厂接口
private const val kRenderDescriptor = "com.cocos.aidl.ICocosRemoteRender" // 渲染实例接口
private const val kCallbackDescriptor = "com.cocos.aidl.ICocosRemoteRenderCallback" // 帧回调接口

/** 向原厂渲染服务的接口发起一次双向事务，读走回复里的异常后返回结果。 */
private inline fun <T> transact(remote: IBinder, descriptor: String, code: Int, write: (Parcel) -> Unit, read: (Parcel) -> T): T {
    val data = Parcel.obtain()
    val reply = Parcel.obtain()
    try {
        data.writeInterfaceToken(descriptor)
        write(data)
        if (!remote.transact(code, data, reply, 0)) throw RemoteException("渲染服务未接受事务 $code")
        reply.readException()
        return read(reply)
    } finally {
        reply.recycle()
        data.recycle()
    }
}

/** com.cocos.aidl.ICocosBinderFactory 的客户端桩，事务号与原厂生成的 Stub 一致。 */
private class RenderFactory(private val remote: IBinder) {
    /** 原厂客户端以画面视图收帧时传 false。 */
    fun setClientOffscreenMode(offscreen: Boolean) =
        transact(remote, kFactoryDescriptor, 3, { it.writeInt(if (offscreen) 1 else 0) }, {})

    /** 发送脚本消息；原厂 NID 卡片在首帧后发送 SceneControl.AdasCamera="1" 激活相机。 */
    fun sendToScript(name: String, value: String) = transact(remote, kFactoryDescriptor, 4, {
        it.writeString(name)
        it.writeString(value)
        it.writeByteArray(null)
        it.writeLong(0)
    }, {})

    /** 为本应用创建一个渲染实例，服务没有这份配置时返回空。 */
    fun create(service: String, config: String, uuid: String): RemoteRender? {
        val binder = transact(remote, kFactoryDescriptor, 6, {
            it.writeString(service)
            it.writeString(config)
            it.writeString(uuid)
        }) { it.readStrongBinder() }
        return binder?.let(::RemoteRender)
    }

    /** 释放本应用创建的实例。 */
    fun destroy(instance: RemoteRender) =
        transact(remote, kFactoryDescriptor, 7, { it.writeStrongBinder(instance.remote) }, {})
}

/** com.cocos.aidl.ICocosRemoteRender 的客户端桩，只作用于本应用创建的那一个实例。 */
private class RemoteRender(val remote: IBinder) {
    /** 登记帧回调。 */
    fun setCallback(callback: IBinder) = transact(remote, kRenderDescriptor, 1, { it.writeStrongBinder(callback) }, {})

    /** 开始向回调送帧。 */
    fun start() = transact(remote, kRenderDescriptor, 2, {}, {})

    /** 结束本实例。 */
    fun stop() = transact(remote, kRenderDescriptor, 3, {}, {})

    /** 暂停本实例的渲染。 */
    fun pause() = transact(remote, kRenderDescriptor, 4, {}, {})

    /** 恢复本实例的渲染。 */
    fun resume() = transact(remote, kRenderDescriptor, 5, {}, {})

    /** 告知画面区域的物理尺寸，引擎据此取景。 */
    fun updateClientWindowSize(width: Int, height: Int) =
        transact(remote, kRenderDescriptor, 7, { it.writeInt(width); it.writeInt(height) }, {})

    /** 登记本实例的客户端编号，原厂客户端在 start 之前发送。 */
    fun setRealClientId(id: Int) = transact(remote, kRenderDescriptor, 9, { it.writeInt(id) }, {})
}

/**
 * 只承载原厂渲染服务送来的车辆 SR 画面，不绘制控件，也不转发触摸。
 * 原厂桌面把 3D 场景交给 com.tinnove.renderserver 进程渲染，客户端经 AIDL 取得 HardwareBuffer 帧，
 * 这里按同一协议创建本应用自己的实例，画面落在附属窗口里，由系统合成在原生桌面之上。
 * 能否绑定由车机系统裁决：没有服务或被拒绝时向 C++ 报告，面板显示占位提示，退避重试几次后停止。
 */
class SrHost(private val activity: DesktopActivity) {
    private companion object {
        const val kServerPackage = "com.tinnove.renderserver" // 原厂渲染服务所在包
        const val kServerClass = "com.tinnove.renderserver.service.CocosRemoteRenderService" // 原厂渲染服务组件
        const val kConfig = "config_nid" // 原厂 NID 卡片使用的场景配置
        const val kClientUuid = "" // 创建实例时登记的客户端标识，原厂客户端不填
        const val kClientId = 1 // 本进程的实例编号
        const val kCameraEvent = "SceneControl.AdasCamera" // 原厂首帧后激活的相机事件
        const val kEngineLaunched = "com.cocos.remoterender.ENGINE_LAUNCHED" // 引擎就绪广播
        const val kEngineShutdown = "com.cocos.remoterender.ENGINE_SHUTDOWN" // 引擎关闭广播
        const val kEngineService = "service_name" // 引擎广播里携带的服务组件名
        val kRetryDelays = longArrayOf(5_000L, 15_000L, 30_000L, 60_000L, 120_000L) // 失败后的重试间隔，毫秒
        const val kBindTimeout = 10_000L // 等待服务连上的时限，毫秒
        const val kFrameTimeout = 15_000L // 等待首帧的时限，毫秒
        const val kFenceTimeout = 64 // 等待单帧写入完成的时限，毫秒
        const val kFallbackDelay = 24L // 缓冲更新后仍未等到围栏时直接重绘的等待，毫秒
        const val kIdlePause = 3_000L // 隐藏多久后暂停本实例的渲染，毫秒
        const val kFadeMs = 220L // 画面淡入时长，毫秒
        const val kDesignWidth = 2560f // 桌面设计宽度，像素
        const val kPanelRadius = 42f // 面板圆角，设计像素
        const val kGhostAlpha = 0.01f // 未出画时的窗口不透明度，保持参与合成但不影响观感
        const val kMissing = 0 // 车机上没有渲染服务，与 SrState 的编号一致
        const val kConnecting = 1 // 已请求连接或等待首帧
        const val kLive = 2 // 画面正在更新
        const val kFailed = 3 // 服务拒绝或异常
    }

    private class Session(val source: RenderFactory, val render: RemoteRender)

    private val windows = activity.windowManager // 附属窗口服务
    private val main = Handler(Looper.getMainLooper()) // 附属窗口和会话状态只在这个线程更新
    private val calls = Executors.newSingleThreadExecutor { task ->
        Thread(task, "DeepalSrSession").apply { isDaemon = true }
    } // 发往渲染服务的调用，服务卡住时不拖住主线程
    private val frames = Executors.newSingleThreadExecutor { task ->
        Thread(task, "DeepalSrFrame").apply { isDaemon = true }
    } // 等待围栏的线程
    private val fences = AtomicReference<ParcelFileDescriptor?>() // 尚未处理的最新围栏
    private val frameCallback = FrameCallback() // 渲染实例的帧回调
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service != null) connected(service) else fail("渲染服务连接为空", null)
        }

        override fun onServiceDisconnected(name: ComponentName?) = fail("渲染服务进程退出", null)

        override fun onBindingDied(name: ComponentName?) = fail("渲染服务绑定失效", null)

        override fun onNullBinding(name: ComponentName?) = fail("渲染服务未就绪，返回空绑定", null)
    }
    private val connectTimeout = Runnable { fail("连接渲染服务超时", null) }
    private val frameTimeout = Runnable { fail("等待 SR 首帧超时", null) }
    private val engine = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent) {
            val name = intent.getStringExtra(kEngineService)
            if (name != null && name != kServerClass) return
            val launched = when (intent.action) {
                kEngineLaunched -> true
                kEngineShutdown -> false
                else -> return
            }
            main.post { engineChanged(launched) }
        }
    }
    private val retry = Runnable {
        waiting = false
        if (active && wanted && area != null) connect()
    }
    private val fallback = Runnable { if (SystemClock.uptimeMillis() - fenceArrived >= kFallbackDelay) redraw() } // 迟迟没有围栏时的重绘
    private val idlePause = Runnable { pauseRender() }
    private var area: Rect? = null // C++ 最近请求展示的物理区域
    private var sized: Rect? = null // 已告知或正在告知引擎的画面区域
    private var layout: WindowManager.LayoutParams? = null // 附属窗口参数
    private var panel: SrView? = null // 附属窗口内的 SR 画面
    private var factory: RenderFactory? = null // 当前会话的实例工厂
    private var instance: RemoteRender? = null // 本应用创建的渲染实例
    private var buffer: HardwareBuffer? = null // 服务送来的输出缓冲
    private var image: Bitmap? = null // 输出缓冲的位图封装
    private var active = false // 宿主是否已进入前台
    private var wanted = false // C++ 是否请求展示
    private var bound = false // 是否持有服务绑定
    private var engaged = false // 是否正在建立或已持有会话
    private var shown = false // 附属窗口是否正在显示画面
    private var live = false // 是否已出画
    private var paused = false // 渲染实例是否已暂停
    private var attempts = 0 // 已安排的重试次数
    private var exhausted = false // 回到前台前是否不再重试
    private var waiting = false // 是否正在等待退避后的重试
    private var reported = -1 // 最近一次报告给 C++ 的状态
    private var closed = false // 是否已随 Activity 释放
    private var listening = false // 是否已登记引擎启停广播
    private var unwrappable = false // 本次会话是否已提示过缓冲无法显示
    private var signer: String? = null // 渲染服务的签名摘要，每个进程只记录一次
    @Volatile private var fenceArrived = 0L // 最近一张围栏到达的时刻

    /** 接收 C++ 提交的物理像素区域；暂时隐藏只收起附属窗口，不结束会话。只在主线程调用。 */
    fun place(left: Int, top: Int, width: Int, height: Int, visible: Boolean) {
        area = if (visible && width > 0 && height > 0) Rect(left, top, left + width, top + height) else null
        wanted = visible
        arrange()
    }

    /** 回到前台后按最近一次请求恢复，并重新给予重试预算。 */
    fun resume() {
        active = true
        attempts = 0
        exhausted = false
        main.removeCallbacks(retry)
        waiting = false
        listen()
        arrange()
    }

    /** 离开屏幕时立即收起画面并暂停本实例的渲染。 */
    fun pause() {
        active = false
        conceal()
        main.removeCallbacks(idlePause)
        pauseRender()
    }

    /** 结束会话并释放附属窗口。 */
    fun close() {
        if (closed) return
        release()
        closed = true
        main.removeCallbacks(retry)
        if (listening) {
            runCatching { activity.unregisterReceiver(engine) }
            listening = false
        }
        calls.shutdown()
        frames.shutdown()
        panel?.let { view ->
            if (view.isAttachedToWindow) runCatching { windows.removeView(view) }
        }
        panel = null
        layout = null
    }

    /** 与原厂客户端一样监听引擎启停广播，开机时引擎晚于桌面就绪也能及时连上。 */
    private fun listen() {
        if (listening) return
        val filter = IntentFilter().apply {
            addAction(kEngineLaunched)
            addAction(kEngineShutdown)
        }
        listening = runCatching {
            activity.registerReceiver(engine, filter, Context.RECEIVER_EXPORTED)
            true
        }.getOrDefault(false)
    }

    /** 引擎就绪时立刻连接，不必等退避；引擎关闭时结束当前会话。 */
    private fun engineChanged(launched: Boolean) {
        if (closed) return
        if (launched) {
            if (engaged || bound || exhausted || !active || !wanted || area == null) return
            main.removeCallbacks(retry)
            waiting = false
            connect()
        } else if (engaged && shown) {
            fail("渲染引擎已关闭", null)
        } else if (engaged) {
            // 画面收起期间不反复拉起引擎，下次展示时再连。
            Log.i(kLogTag, "渲染引擎已关闭，画面当前隐藏，下次展示时重新连接")
            release()
            report(kFailed)
        }
    }

    /** 把最近一次请求落到附属窗口；需要画面而没有会话时发起连接。 */
    private fun arrange() {
        val bounds = area
        if (closed || !active || !wanted || bounds == null) {
            conceal()
            return
        }
        if (!engaged) connect()
        // 连不上服务（例如平板上没有该应用）时不创建附属窗口。
        if (!engaged) {
            conceal()
            return
        }
        val view = panel ?: create(bounds) ?: return
        val params = layout ?: return
        // 主窗口宽度在首次布局后才知道，圆角随之换算成物理像素。
        val corner = kPanelRadius * activity.findViewById<View>(android.R.id.content).width / kDesignWidth
        if (view.corner != corner) {
            view.corner = corner
            view.invalidateOutline()
        }
        if (params.x != bounds.left || params.y != bounds.top || params.width != bounds.width() || params.height != bounds.height()) {
            params.x = bounds.left
            params.y = bounds.top
            params.width = bounds.width()
            params.height = bounds.height()
            try {
                windows.updateViewLayout(view, params)
            } catch (error: Exception) {
                fail("附属窗口尺寸更新失败", error)
                return
            }
        }
        // 让引擎按新区域取景；实例尚未建好时建立会话的那一步已经带了当时的区域。
        val render = instance
        if (render != null && sized != bounds) {
            sized = bounds
            dispatch { loose { render.updateClientWindowSize(bounds.width(), bounds.height()) } }
        }
        main.removeCallbacks(idlePause)
        resumeRender()
        if (live) reveal() else connect()
    }

    /** 创建只含 SR 画面的附属窗口；返回空表示主窗口尚未就绪或系统拒绝。 */
    private fun create(bounds: Rect): SrView? {
        val host = activity.window.decorView.windowToken
        if (host == null) {
            activity.window.decorView.post { arrange() }
            return null
        }
        val content = activity.findViewById<View>(android.R.id.content)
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
            setTitle("DeepalSrHost")
        }
        val view = SrView(activity).apply {
            corner = kPanelRadius * content.width / kDesignWidth
            alpha = kGhostAlpha
        }
        try {
            windows.addView(view, params)
        } catch (error: Exception) {
            giveUp("系统拒绝附属窗口", error)
            return null
        }
        panel = view
        layout = params
        return view
    }

    /** 绑定原厂渲染服务；没有可用的系统服务时直接报告，不做任何尝试。 */
    private fun connect() {
        if (closed || exhausted || waiting || bound || engaged) return
        if (!trusted()) return
        report(kConnecting)
        val intent = Intent().setComponent(ComponentName(kServerPackage, kServerClass))
        val accepted = try {
            activity.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        } catch (error: SecurityException) {
            giveUp("系统不允许本应用绑定渲染服务", error)
            return
        } catch (error: Exception) {
            fail("绑定渲染服务失败", error)
            return
        }
        if (!accepted) {
            fail("系统未接受渲染服务绑定", null)
            return
        }
        bound = true
        main.postDelayed(connectTimeout, kBindTimeout)
    }

    /**
     * 只连车机自带的渲染服务：没有安装、或者不是系统应用时按没有服务处理，不去绕过任何限制。
     * 签名证书的摘要只写进日志供实车核对，因为服务端的证书不在手上。
     * @return 是否可以发起绑定
     */
    private fun trusted(): Boolean {
        val info = runCatching {
            activity.packageManager.getPackageInfo(
                kServerPackage, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        }.getOrNull()
        if (info == null) {
            Log.i(kLogTag, "没有 $kServerPackage，SR 不可用")
            report(kMissing)
            return false
        }
        val system = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        if ((info.applicationInfo?.flags ?: 0) and system == 0) {
            Log.w(kLogTag, "$kServerPackage 不是系统应用，按没有服务处理")
            report(kMissing)
            return false
        }
        if (signer == null) {
            signer = info.signingInfo?.apkContentsSigners?.joinToString { fingerprint(it) }
            Log.i(kLogTag, "渲染服务 ${info.versionName} 是系统应用，签名 SHA-256 $signer")
        }
        return true
    }

    /** 计算签名证书的 SHA-256，写成冒号分隔的大写十六进制。 */
    private fun fingerprint(signature: Signature): String =
        MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString(":") { "%02X".format(it) }

    /** 服务连上后在独立线程按原厂客户端的顺序建立本应用的实例。 */
    private fun connected(service: IBinder) {
        main.removeCallbacks(connectTimeout)
        if (!bound) return
        val bounds = area
        engaged = true
        sized = bounds
        // 建立实例和等待首帧共用一个时限，渲染服务没有响应时不会一直停在连接中。
        main.postDelayed(frameTimeout, kFrameTimeout)
        arrange()
        dispatch {
            val outcome = runCatching {
                val source = RenderFactory(service)
                source.setClientOffscreenMode(false)
                val render = source.create(kServerClass, kConfig, kClientUuid) ?: return@runCatching null
                render.setCallback(frameCallback)
                render.setRealClientId(kClientId)
                render.start()
                if (bounds != null) render.updateClientWindowSize(bounds.width(), bounds.height())
                Session(source, render)
            }
            main.post { attached(outcome) }
        }
    }

    /** 实例建好后登记会话；建立期间已经收到的画面直接当作首帧。 */
    private fun attached(outcome: Result<Session?>) {
        if (!engaged) {
            // 等待期间已经释放，只收拾刚刚建好的这一个实例。
            outcome.getOrNull()?.let { dispose(it) }
            return
        }
        val session = outcome.getOrElse {
            fail("渲染服务连接中断", it as? Exception)
            return
        }
        if (session == null) {
            fail("渲染服务没有 $kConfig 实例", null)
            return
        }
        factory = session.source
        instance = session.render
        paused = false
        report(kConnecting)
        main.removeCallbacks(frameTimeout)
        main.postDelayed(frameTimeout, kFrameTimeout)
        val bounds = area
        if (bounds != null && bounds != sized) {
            sized = bounds
            dispatch { loose { session.render.updateClientWindowSize(bounds.width(), bounds.height()) } }
        }
        if (image != null) firstFrame()
    }

    /** 收到首帧：之后画面才开始叠加，并与原厂 NID 卡片一样在此时激活相机。 */
    private fun firstFrame() {
        main.removeCallbacks(frameTimeout)
        live = true
        report(kLive)
        factory?.let { source -> dispatch { loose { source.sendToScript(kCameraEvent, "1") } } }
        // 走到这里时附属窗口已建好但仍是近乎透明，首帧必须在这里淡入；shown 也从此为真。
        if (active && wanted && area != null) reveal()
    }

    /** 换用服务指定的输出缓冲；只在主线程执行。 */
    private fun takeFrame(next: HardwareBuffer?) {
        if (closed || !engaged) {
            next?.close()
            return
        }
        dropFrame()
        buffer = next
        if (next == null) return
        image = runCatching { Bitmap.wrapHardwareBuffer(next, null) }.getOrNull()
        if (image == null) {
            // 每帧都会送来新缓冲，同一次会话只提示一次。
            if (unwrappable) return
            unwrappable = true
            Log.w(kLogTag, "输出缓冲无法显示：${next.width}×${next.height}，格式 ${next.format}，用法 ${next.usage}")
            return
        }
        // 原厂每帧都会随缓冲再送一张围栏；万一没有围栏，等一小会儿后也把画面画出来。
        main.removeCallbacks(fallback)
        main.postDelayed(fallback, kFallbackDelay)
    }

    /** 丢弃当前画面并归还缓冲引用；只在主线程执行。 */
    private fun dropFrame() {
        image?.let { previous ->
            image = null
            previous.recycle()
        }
        buffer?.close()
        buffer = null
    }

    /** 一帧就绪后重绘附属窗口；没有会话或没有画面时不画。 */
    private fun redraw() {
        val current = image ?: return
        if (closed || !engaged || current.isRecycled) return
        if (!live && instance != null) firstFrame() else if (shown) panel?.invalidate()
    }

    /** 收到服务报告的错误；出画前的错误视为启动失败。 */
    private fun error(message: String?) {
        if (live) Log.w(kLogTag, "渲染服务报告：$message") else fail("渲染服务报告：$message", null)
    }

    /** 淡入画面；窗口始终不接收触摸，桌面自己的手势不受影响。 */
    private fun reveal() {
        val view = panel ?: return
        shown = true
        view.visibility = View.VISIBLE
        view.animate().setDuration(kFadeMs).alpha(1f)
        view.invalidate()
    }

    /** 立即收起画面，触摸仍留在原生窗口；会话保留，长时间隐藏才暂停渲染。 */
    private fun conceal() {
        shown = false
        main.removeCallbacks(idlePause)
        if (engaged) main.postDelayed(idlePause, kIdlePause)
        val view = panel ?: return
        view.animate().cancel()
        view.alpha = kGhostAlpha
    }

    /** 恢复本实例的渲染。 */
    private fun resumeRender() {
        if (!paused) return
        paused = false
        instance?.let { render -> dispatch { loose { render.resume() } } }
    }

    /** 暂停本实例的渲染。 */
    private fun pauseRender() {
        paused = true
        instance?.let { render -> dispatch { loose { render.pause() } } }
    }

    /** 记录失败原因，释放会话并退避重试；预算用尽后等回到前台再试。 */
    private fun fail(reason: String, error: Exception?) {
        if (closed) return
        Log.w(kLogTag, "$reason，第 ${attempts + 1} 次失败", error)
        release()
        report(kFailed)
        val index = attempts++
        if (index >= kRetryDelays.size) {
            exhausted = true
            return
        }
        waiting = true
        main.postDelayed(retry, kRetryDelays[index])
    }

    /** 确定性失败（权限被拒、窗口被拒）：本进程内不再尝试。 */
    private fun giveUp(reason: String, error: Exception?) {
        attempts = kRetryDelays.size
        fail(reason, error)
    }

    /** 只结束本应用的实例和绑定，不触碰其他客户端。 */
    private fun release() {
        val source = factory
        val render = instance
        instance = null
        factory = null
        engaged = false
        paused = false
        sized = null
        unwrappable = false
        main.removeCallbacks(connectTimeout)
        main.removeCallbacks(frameTimeout)
        conceal()
        if (source != null && render != null) dispose(Session(source, render))
        if (bound) {
            runCatching { activity.unbindService(connection) }
            bound = false
        }
        runCatching { fences.getAndSet(null)?.close() }
        main.removeCallbacks(fallback)
        dropFrame()
        live = false
    }

    /** 结束一个不再使用的实例；先 stop 再 destroy，与原厂客户端一致。 */
    private fun dispose(session: Session) {
        dispatch {
            loose { session.render.stop() }
            loose { session.source.destroy(session.render) }
        }
    }

    /** 把一次调用排进渲染服务线程；宿主已经释放时直接放弃。 */
    private fun dispatch(block: () -> Unit) {
        try {
            calls.execute(block)
        } catch (_: RejectedExecutionException) {
        }
    }

    /** 会话收尾和暂停恢复阶段的调用，不因远端已断开而中断。 */
    private inline fun loose(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w(kLogTag, "渲染服务调用未完成", e)
        }
    }

    /** 向 C++ 报告状态，编号与 SrState 一致。 */
    private fun report(state: Int) {
        if (reported == state) return
        reported = state
        Log.i(kLogTag, "状态 ${listOf("Missing", "Connecting", "Live", "Failed")[state]}")
        activity.setSrState(state)
    }

    /** 渲染实例的帧回调；运行在 Binder 线程，只把缓冲交给主线程、围栏交给等待线程。 */
    private inner class FrameCallback : Binder(), IInterface {
        init {
            attachInterface(this, kCallbackDescriptor)
        }

        /** AIDL 生成的 Stub 同样直接返回自身。 */
        override fun asBinder(): IBinder = this

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            when (code) {
                1 -> {
                    data.enforceInterface(kCallbackDescriptor)
                    val next = if (data.readInt() != 0) HardwareBuffer.CREATOR.createFromParcel(data) else null
                    main.post { takeFrame(next) }
                }
                2 -> {
                    data.enforceInterface(kCallbackDescriptor)
                    val fence = if (data.readInt() != 0) ParcelFileDescriptor.CREATOR.createFromParcel(data) else null
                    if (fence != null) waitFence(fence)
                }
                3 -> {
                    data.enforceInterface(kCallbackDescriptor)
                    main.post { redraw() }
                }
                4 -> data.enforceInterface(kCallbackDescriptor) // 心跳
                5 -> {
                    data.enforceInterface(kCallbackDescriptor)
                    val message = data.readString()
                    main.post { error(message) }
                }
                else -> return super.onTransact(code, data, reply, flags)
            }
            reply?.writeNoException()
            return true
        }
    }

    /**
     * 等围栏通知写入完成后重绘。只保留最新的一张围栏，跳过的立即关闭，避免文件描述符堆积。
     * @param fence 服务随帧送来的获取围栏
     */
    private fun waitFence(fence: ParcelFileDescriptor) {
        fenceArrived = SystemClock.uptimeMillis()
        runCatching { fences.getAndSet(fence)?.close() }
        try {
            frames.execute {
                try {
                    while (true) {
                        val next = fences.getAndSet(null) ?: break
                        try {
                            val request = StructPollfd().apply {
                                fd = next.fileDescriptor
                                events = OsConstants.POLLIN.toShort()
                            }
                            try {
                                Os.poll(arrayOf(request), kFenceTimeout)
                            } catch (_: ErrnoException) {
                            }
                            main.post { redraw() }
                        } finally {
                            runCatching { next.close() }
                        }
                    }
                } catch (error: Exception) {
                    // 等待线程里未捕获的异常会结束整个进程。
                    Log.w(kLogTag, "等待渲染围栏失败", error)
                }
            }
        } catch (_: RejectedExecutionException) {
            runCatching { fences.getAndSet(null)?.close() }
        }
    }

    /** 逐帧显示服务缓冲。原厂缓冲是 OpenGL 图像，第 0 行在底部，绕中心竖直翻转后等比居中。 */
    private inner class SrView(context: Context) : View(context) {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG) // 缩放时的采样方式
        private val target = RectF() // 画面在视图里的位置
        private val whole = Rect() // 整张输出缓冲

        /** 圆角半径，像素 */
        var corner = 0f

        init {
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(source: View, outline: Outline) {
                    outline.setRoundRect(0, 0, source.width, source.height, corner)
                }
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val current = image ?: return
            if (current.isRecycled || width <= 0 || height <= 0) return
            val ratio = minOf(width.toFloat() / current.width, height.toFloat() / current.height)
            val drawn = current.width * ratio
            val rise = current.height * ratio
            target.set((width - drawn) / 2f, (height - rise) / 2f, (width + drawn) / 2f, (height + rise) / 2f)
            whole.set(0, 0, current.width, current.height)
            canvas.save()
            canvas.scale(1f, -1f, width / 2f, height / 2f)
            canvas.drawBitmap(current, whole, target, paint)
            canvas.restore()
        }
    }
}
