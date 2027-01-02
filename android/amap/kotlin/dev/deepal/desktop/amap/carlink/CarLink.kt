package dev.deepal.desktop.amap.carlink

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import dev.deepal.desktop.core.Worker
import dev.deepal.desktop.core.Workers
import java.lang.ref.WeakReference

private const val kLogTag = "CarLink" // 日志标签
private const val kHostedActivity = "dev.deepal.desktop.shell.HostedNaviActivity" // 接收路线的托管界面（高德主界面的子类）
private const val kPrefs = "car_link" // 主进程的偏好文件名
private const val kRestore = "restore_account" // 上次成功查询的登录状态，不保存用户资料
private const val kIdleDelayMillis = 30_000L // 关闭扫码页后给已发起的登录确认留出时间
private const val kFirstPromptDelayMillis = 8000L // 首次自动弹出扫码面板前的等待

/** 引擎进程崩溃或断开后重新绑定的间隔，用完后不再重试。 */
private val kRebindDelays = longArrayOf(5_000L, 15_000L, 60_000L)

/**
 * 手机推送路线在主进程这一侧：已登录或显示互联面板时绑定引擎服务（CarLinkService，独立进程），
 * 接收账号和二维码，将推送的地点或手机选中的路线交给托管的高德规划页。
 * 引擎本身不在这个进程里，它崩溃不会影响桌面与高德。
 */
internal object CarLink {
    const val ACTION_SHOW = "dev.deepal.desktop.action.CAR_LINK" // 打开手机互联面板的动作

    private val main = Handler(Looper.getMainLooper()) // 界面线程
    private var hosted = WeakReference<Activity>(null) // 当前托管的高德主界面
    private val ui = CarLinkUi() // 面板
    private var prefs: SharedPreferences? = null // 主进程的偏好
    private var engine: Messenger? = null // 已连接的引擎服务
    private var bindingContext: Context? = null // 已绑定的 Application，不持有 Activity
    private val firstPrompt = Runnable {
        if (hosted.get() != null && !panelOpen && !loggedIn && prefs?.getBoolean("prompted", false) == false) show()
    }
    private val releaseIdle = Runnable {
        if (!panelOpen && !loggedIn && prefs?.getBoolean(kRestore, true) == false) unbind()
    }
    private val reconnect = Runnable {
        if (engine == null && (panelOpen || prefs?.getBoolean(kRestore, true) == true)) {
            unbind()
            bind()
        }
    }
    private var rebinds = 0 // 已重试的重新绑定次数
    private var loggedIn = false // 引擎已登录账号
    private var uid = "" // 已登录的高德账号
    private var nickname = "" // 账号昵称
    private var username = "" // 账号用户名
    private var mobile = "" // 绑定手机号
    private var receiving = false // 引擎已在接收推送
    private var panelOpen = false // 面板应保持打开（托管界面重建后也恢复）

    private var qrRevision = 0L // 仅主线程读写，刷新或关闭面板后丢弃晚到的解码结果
    private val seen = LinkedHashSet<String>() // 最近处理过的推送消息编号
    private var planAt = 0L
    private var planStatus = "none"

    /** 主进程上一次收件的处理结果。不能据时间相近认定与当前引导是同一路线。 */
    fun planDiagnostics(): String {
        if (planAt == 0L) return "phone=none"
        return "phone=$planStatus phoneAgeMs=${SystemClock.elapsedRealtime() - planAt}"
    }

    /** 引擎服务的消息。 */
    private val incoming = Handler(Looper.getMainLooper()) { message ->
        val data = message.data
        when (message.what) {
            CarLinkProtocol.STATE -> onState(
                data.getBoolean(CarLinkProtocol.KEY_LOGGED_IN),
                data.getString(CarLinkProtocol.KEY_UID) ?: "",
                data.getString(CarLinkProtocol.KEY_NICKNAME) ?: "",
                data.getString(CarLinkProtocol.KEY_USERNAME) ?: "",
                data.getString(CarLinkProtocol.KEY_MOBILE) ?: "",
                data.getBoolean(CarLinkProtocol.KEY_RECEIVING),
                data.getString(CarLinkProtocol.KEY_ISSUE) ?: "",
            )
            CarLinkProtocol.QR -> if (panelOpen && !loggedIn) {
                val raw = data.getByteArray(CarLinkProtocol.KEY_CONTENT) ?: ByteArray(0)
                val request = ++qrRevision
                Workers.run(Worker.Art) {
                    val bitmap = runCatching { QrCodec.resolve(raw) }.getOrNull()
                    main.post {
                        if (request != qrRevision || !panelOpen || loggedIn) return@post
                        if (bitmap == null) ui.showQr(null, "二维码解析失败，请重试。", "刷新二维码")
                        else ui.showQr(bitmap, "未登录。请用手机高德地图扫码，并在手机上确认登录。", "刷新二维码")
                    }
                }
            }
            CarLinkProtocol.QR_FAILED -> if (panelOpen && !loggedIn) {
                qrRevision++
                ui.showQr(null, data.getString(CarLinkProtocol.KEY_MESSAGE) ?: "", "刷新二维码")
            }
            CarLinkProtocol.PLAN -> onPlan(CarLinkPlan.fromBundle(data))
        }
        true
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (bindingContext == null) return
            main.removeCallbacks(reconnect)
            engine = Messenger(service)
            rebinds = 0
            send(CarLinkProtocol.START)
            sendAdiu()
            if (panelOpen) send(CarLinkProtocol.REQUEST_QR)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            // 引擎进程崩溃或被杀：桌面与高德不受影响，稍后重新绑定让引擎重启。
            engine = null
            loggedIn = false
            receiving = false
            Log.w(kLogTag, "引擎服务已断开")
            if (rebinds < kRebindDelays.size) {
                main.removeCallbacks(reconnect)
                main.postDelayed(reconnect, kRebindDelays[rebinds++])
            }
        }

        override fun onBindingDied(name: ComponentName) {
            unbind()
            onServiceDisconnected(name)
        }
    }

    /** 恢复登录账号的监听。首次进入时保留一次扫码提示，直到真正显示才算提示过。 */
    fun attach(activity: Activity) {
        val application = activity.application
        if (prefs == null) {
            prefs = application.getSharedPreferences(kPrefs, Context.MODE_PRIVATE)
        }
        hosted = WeakReference(activity)
        // 老版本没有登录提示位，需要查一次真实账号。已确认未登录时不常驻 3D 引擎和推送服务。
        val state = checkNotNull(prefs)
        if (state.getBoolean(kRestore, state.contains("prompted"))) bind()
        main.post {
            if (hosted.get() !== activity) {
                return@post
            }
            ui.attach(activity)
            when {
                panelOpen -> show()
                !loggedIn && prefs?.getBoolean("prompted", false) == false -> {
                    // 延后几秒，等高德自己的启动界面和隐私弹层过去。
                    main.removeCallbacks(firstPrompt)
                    main.postDelayed(firstPrompt, kFirstPromptDelayMillis)
                }
            }
        }
    }

    /** 托管的高德主界面已销毁：面板随之撤下；引擎与推送监听继续在它自己的进程里运行。 */
    fun detach() {
        qrRevision++
        main.removeCallbacks(firstPrompt)
        hosted = WeakReference(null)
        ui.detach()
    }

    /** 打开手机互联面板：未登录时申请二维码，已登录时显示账号状态。 */
    fun show() {
        qrRevision++
        panelOpen = true
        if (hosted.get() == null) return
        main.removeCallbacks(releaseIdle)
        main.removeCallbacks(firstPrompt)
        if (prefs?.getBoolean("prompted", false) == false) prefs?.edit()?.putBoolean("prompted", true)?.apply()
        when {
            loggedIn -> ui.showAccount(uid, nickname, username, mobile, receiving)
            engine == null -> {
                bind()
                ui.showQr(null, "互联引擎正在启动，请稍候。", "重试")
            }
            else -> {
                ui.showQr(null, "正在获取二维码…", "")
                sendAdiu()
                send(CarLinkProtocol.REQUEST_QR)
            }
        }
    }

    /** 供宿主处理返回键和地图首页入口显隐。 */
    fun isShowing(): Boolean = ui.isShowing()

    /** 关闭面板：之后托管界面重建时不再自动恢复。 */
    fun dismissPanel() {
        qrRevision++
        panelOpen = false
        ui.dismiss()
        scheduleIdleRelease()
    }

    private fun scheduleIdleRelease() {
        main.removeCallbacks(releaseIdle)
        if (!loggedIn && !panelOpen && bindingContext != null) {
            main.postDelayed(releaseIdle, kIdleDelayMillis)
        }
    }

    /** 退出互联账号。 */
    fun logout() {
        send(CarLinkProtocol.LOGOUT)
    }

    private fun onState(
        loggedIn: Boolean,
        uid: String,
        nickname: String,
        username: String,
        mobile: String,
        receiving: Boolean,
        issue: String,
    ) {
        val wasReceiving = this.receiving
        this.loggedIn = loggedIn
        this.uid = uid
        this.nickname = nickname
        this.username = username
        this.mobile = mobile
        this.receiving = receiving
        // 引擎暂时失败不能当作注销，否则下次启动会漏掉有账号的推送。
        val state = prefs
        if (state != null && (loggedIn || issue.isEmpty()) && state.getBoolean(kRestore, !loggedIn) != loggedIn) {
            state.edit().putBoolean(kRestore, loggedIn).apply()
        }
        scheduleIdleRelease()
        if (loggedIn && receiving && !wasReceiving) {
            ui.banner("手机互联已就绪，正在接收手机发送的地点和路线")
        }
        if (ui.isShowing()) {
            if (loggedIn || issue.isNotEmpty()) qrRevision++
            when {
                loggedIn -> ui.showAccount(uid, nickname, username, mobile, receiving)
                issue.isNotEmpty() -> ui.showQr(null, issue, "重试")
            }
        }
    }

    private fun onPlan(plan: CarLinkPlan) {
        planAt = SystemClock.elapsedRealtime()
        planStatus = "no_host"
        val activity = hosted.get() ?: return
        val scheme = plan.scheme
        if (scheme == null) {
            planStatus = "incomplete"
            ui.banner("手机路线数据不完整，无法还原，请重新发送")
            return
        }
        if (plan.dedup.isNotEmpty() && plan.dedup in seen) {
            planStatus = "duplicate"
            return
        }
        // 高德重写了 Activity.startActivity。用应用上下文把新 Intent 交给现有的托管实例。
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(scheme))
            .setClassName(activity, kHostedActivity)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        runCatching { activity.applicationContext.startActivity(intent) }
            .onSuccess {
                planStatus = if (plan.restore) "route_requested" else "place_requested"
                if (plan.dedup.isNotEmpty()) {
                    seen.add(plan.dedup)
                    if (seen.size > 64) seen.remove(seen.first())
                }
                ui.banner(if (plan.restore) "正在还原手机路线：${plan.name}" else "手机发送的地点：${plan.name}")
                Log.i(kLogTag, "已交给高德规划页，路线还原=${plan.restore}")
            }.onFailure {
                planStatus = "open_failed"
                Log.w(kLogTag, "无法打开高德规划页 ${it.javaClass.simpleName}")
                ui.banner("无法打开手机发送的路线，请重新发送")
            }
    }

    private fun bind() {
        if (bindingContext != null) return
        val application = hosted.get()?.application ?: return
        val intent = Intent(application, CarLinkService::class.java)
        if (application.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
            bindingContext = application
        } else {
            Log.w(kLogTag, "无法绑定引擎服务")
        }
    }

    private fun unbind() {
        main.removeCallbacks(reconnect)
        bindingContext?.unbindService(connection)
        bindingContext = null
        engine = null
    }

    private fun send(what: Int) {
        val target = engine ?: return
        try {
            target.send(Message.obtain(null, what).apply { replyTo = Messenger(incoming) })
        } catch (error: RemoteException) {
            Log.w(kLogTag, "引擎服务不可达", error)
        }
    }

    /** 高德宿主的 adiu 由本进程读取后转交引擎；申请二维码前刷新一次。 */
    private fun sendAdiu() {
        val value = runCatching {
            Class.forName("com.amap.bundle.network.request.param.NetworkParam").getMethod("getAdiu").invoke(null) as? String
        }.getOrNull()
        if (value.isNullOrEmpty() || value == "0") {
            return
        }
        val target = engine ?: return
        try {
            target.send(Message.obtain(null, CarLinkProtocol.SET_ADIU).apply {
                replyTo = Messenger(incoming)
                data = android.os.Bundle().apply { putString(CarLinkProtocol.KEY_ADIU, value) }
            })
        } catch (error: RemoteException) {
            Log.w(kLogTag, "引擎服务不可达", error)
        }
    }
}
