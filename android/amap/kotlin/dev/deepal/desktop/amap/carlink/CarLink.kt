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
import android.util.Log
import java.lang.ref.WeakReference

private const val kLogTag = "CarLink" // 日志标签
private const val kHostedActivity = "dev.deepal.desktop.shell.HostedNaviActivity" // 接收路线的托管界面（高德主界面的子类）
private const val kPrefs = "car_link" // 主进程的偏好文件名
private const val kFirstPromptDelayMillis = 8000L // 首次自动弹出扫码面板前的等待

/** 引擎进程崩溃或断开后重新绑定的间隔，用完后不再重试。 */
private val kRebindDelays = longArrayOf(5_000L, 15_000L, 60_000L)

/**
 * 手机推送路线在主进程这一侧：托管的高德界面创建后绑定引擎服务（CarLinkService，独立进程），
 * 把引擎的账号、二维码、推送地点呈现到叠在高德界面上的面板，并把地点交给高德规划路线。
 * 引擎本身不在这个进程里，它崩溃不会影响桌面与高德。
 */
internal object CarLink {
    const val ACTION_SHOW = "dev.deepal.desktop.action.CAR_LINK" // 打开手机互联面板的动作

    private val main = Handler(Looper.getMainLooper()) // 界面线程
    private var hosted = WeakReference<Activity>(null) // 当前托管的高德主界面
    private val ui = CarLinkUi() // 面板
    private var prefs: SharedPreferences? = null // 主进程的偏好
    private var engine: Messenger? = null // 已连接的引擎服务
    private var bound = false // 已调用 bindService
    private var rebinds = 0 // 已重试的重新绑定次数
    private var loggedIn = false // 引擎已登录账号
    private var uid = "" // 已登录的高德账号
    private var nickname = "" // 账号昵称
    private var username = "" // 账号用户名
    private var mobile = "" // 绑定手机号
    private var receiving = false // 引擎已在接收推送
    private var panelOpen = false // 面板应保持打开（托管界面重建后也恢复）

    private val seen = LinkedHashSet<String>() // 最近处理过的推送消息编号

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
                val bitmap = QrCodec.resolve(raw)
                if (bitmap == null) ui.showQr(null, "二维码解析失败，请重试。", "刷新二维码")
                else ui.showQr(bitmap, "未登录。请用手机高德地图扫码，并在手机上确认登录。", "刷新二维码")
            }
            CarLinkProtocol.QR_FAILED -> if (panelOpen && !loggedIn) {
                ui.showQr(null, data.getString(CarLinkProtocol.KEY_MESSAGE) ?: "", "刷新二维码")
            }
            CarLinkProtocol.PLACE -> Place.fromBundle(data)?.let { onPlace(it) }
        }
        true
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            engine = Messenger(service)
            rebinds = 0
            send(CarLinkProtocol.START)
            sendAdiu()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            // 引擎进程崩溃或被杀：桌面与高德不受影响，稍后重新绑定让引擎重启。
            engine = null
            loggedIn = false
            receiving = false
            Log.w(kLogTag, "引擎服务已断开")
            if (rebinds < kRebindDelays.size) {
                main.postDelayed({ bind() }, kRebindDelays[rebinds++])
            }
        }

        override fun onBindingDied(name: ComponentName) {
            unbind()
            onServiceDisconnected(name)
        }
    }

    /** 托管的高德主界面已创建：绑定引擎服务，首次没有账号时自动弹一次扫码面板。 */
    fun attach(activity: Activity) {
        val application = activity.application
        if (prefs == null) {
            prefs = application.getSharedPreferences(kPrefs, Context.MODE_PRIVATE)
        }
        hosted = WeakReference(activity)
        bind()
        main.post {
            if (hosted.get() !== activity) {
                return@post
            }
            ui.attach(activity)
            when {
                panelOpen -> show()
                !loggedIn && prefs?.getBoolean("prompted", false) == false -> {
                    // 延后几秒，等高德自己的启动界面和隐私弹层过去。
                    prefs?.edit()?.putBoolean("prompted", true)?.apply()
                    main.postDelayed({ if (hosted.get() === activity && !loggedIn) show() }, kFirstPromptDelayMillis)
                }
            }
        }
    }

    /** 托管的高德主界面已销毁：面板随之撤下；引擎与推送监听继续在它自己的进程里运行。 */
    fun detach() {
        hosted = WeakReference(null)
        ui.detach()
    }

    /** 打开手机互联面板：未登录时申请二维码，已登录时显示账号状态。 */
    fun show() {
        panelOpen = true
        val activity = hosted.get() ?: return
        prefs?.edit()?.putBoolean("prompted", true)?.apply()
        when {
            loggedIn -> ui.showAccount(uid, nickname, username, mobile, receiving)
            engine == null -> ui.showQr(null, "互联引擎正在启动，请稍候。", "重试")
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
        panelOpen = false
        ui.dismiss()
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
        if (loggedIn && receiving && !wasReceiving) {
            ui.banner("手机互联已就绪，正在接收手机发送的地点")
        }
        if (ui.isShowing()) {
            when {
                loggedIn -> ui.showAccount(uid, nickname, username, mobile, receiving)
                issue.isNotEmpty() -> ui.showQr(null, issue, "重试")
            }
        }
    }

    private fun onPlace(place: Place) {
        // 与 CarUI 的去重键一致：有消息编号时带发送时间，只有发送时间时带上坐标；都没有时不拦截。
        val key = when {
            place.id.isNotEmpty() -> "id:${place.id}:${place.sentAt}"
            place.sentAt > 0L -> "sent:${place.sentAt}:${place.lat}:${place.lon}"
            else -> ""
        }
        if (key.isNotEmpty()) {
            if (!seen.add(key)) {
                return
            }
            while (seen.size > 64) {
                seen.remove(seen.first())
            }
        }
        ui.banner("手机发送的地点：${place.name}")
        navigate(place)
    }

    /**
     * 交给托管的高德规划到该地点的路线。高德重写了 NewMapActivity.startActivity（转给它自己的 presenter），
     * 这里从应用上下文发：目标是 singleTask 且已在当前任务栈顶，系统直接走 onNewIntent 解析 scheme。
     */
    private fun navigate(place: Place) {
        val activity = hosted.get() ?: return
        val scheme = "amapuri://route/plan/?sourceApplication=deepal&dlat=${place.lat}&dlon=${place.lon}" +
            "&dname=${Uri.encode(place.name)}&dev=1&t=0"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(scheme))
            .setClassName(activity, kHostedActivity)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        runCatching { activity.applicationContext.startActivity(intent) }
            .onSuccess { Log.i(kLogTag, "已请求高德规划路线：$scheme") }
            .onFailure { Log.w(kLogTag, "规划路线失败", it) }
    }

    private fun bind() {
        val application = hosted.get()?.application ?: return
        if (bound) {
            unbind()
        }
        bound = application.bindService(Intent(application, CarLinkService::class.java), connection, Context.BIND_AUTO_CREATE)
        if (!bound) {
            Log.w(kLogTag, "无法绑定引擎服务")
        }
    }

    private fun unbind() {
        if (bound) {
            hosted.get()?.application?.unbindService(connection)
            bound = false
        }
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
