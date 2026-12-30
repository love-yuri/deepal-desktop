package dev.deepal.desktop.amap.carlink

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

private const val kLogTag = "CarLink" // 日志标签
private const val kEnginePrefs = "car_link_engine" // 引擎进程自己的偏好文件（与主进程的分开，避免多进程互相覆盖）
private const val kRootDir = "handcar-v1" // 引擎数据根目录（沿用 CarUI 的目录名）
private const val kMarker = ".ready" // 资源已释放标记（内容为资源版本戳）
private const val kAssetProbe = "EhpConfig.dat" // blRes 里的固定资源文件，用来确认资源真的释放过
private const val kServiceAccount = 1 // ServiceMgr.getBLService：账号服务
private const val kServicePush = 2 // ServiceMgr.getBLService：消息推送服务
private const val kGroupMask = 0x0077fffeL // 引擎日志分组掩码，与 CarUI 一致
private const val kPushConnected = 0 // MsgPushStatus.MsgPushStatusConnected
private const val kAccountSuccess = 20007 // GBL 账号接口的成功码（消息为 "Successful."），不是 0
private const val kQrRequestTimeoutSeconds = 20L // 等待二维码下发的时限
private const val kKeepAliveSeconds = 15L // 推送连接巡检间隔
private const val kRelistenIntervalMillis = 12_000L // 两次重新开始监听的最短间隔

/** 引擎向上层的回调；都在引擎的工作线程上，界面侧要自己切线程。 */
internal interface CarLinkCallbacks {
    fun onState(
        loggedIn: Boolean,
        uid: String,
        nickname: String,
        username: String,
        mobile: String,
        receiving: Boolean,
        issue: String,
    )

    fun onQr(data: ByteArray, timeoutSeconds: Int)

    fun onQrFailed(message: String)

    fun onPlace(place: Place)
}

/**
 * 高德车机版 GBL 引擎的驱动（参照 CarUI 的 CarLink 实现）：初始化引擎、授权、账号与消息推送服务，
 * 处理二维码登录，把手机"发送到汽车"的地点解析出来交给上层。
 *
 * 引擎层随合并包带入（两个 dex、一组 so、assets/blRes），类名按名字反射访问（见 Gbl）。
 * 网络参数里的 diu 是本机安装标识，adiu 由宿主进程从高德那里取来后经 setAdiu 传入。
 * 所有方法都在同一条工作线程上执行；GBL 的回调来自引擎自己的线程。
 */
internal class CarLinkEngine(private val context: Context, private val callbacks: CarLinkCallbacks) {
    private val work = Executors.newSingleThreadScheduledExecutor { runnable -> Thread(runnable, "CarLink").apply { isDaemon = true } }
    private val prefs: SharedPreferences = context.getSharedPreferences(kEnginePrefs, Context.MODE_PRIVATE)

    private var root = File(context.filesDir, kRootDir) // 引擎数据根目录
    private var deviceId = "" // 本机安装标识（diu）
    private var hostAdiu = "" // 高德宿主的 adiu
    private var manager: Any? = null // ServiceMgr
    private var account: Any? = null // 账号服务
    private var push: Any? = null // 消息推送服务
    private var userId = "" // 已登录的高德账号 uid
    private var listeningUser = "" // 正在监听哪个账号的推送
    private var listenAt = 0L // 上次开始监听的时刻
    private var issue = "" // 最近一次错误
    private var booted = false // 引擎已初始化
    private var started = false // 已启动过

    /** 一次扫码登录会话。 */
    private class QrSession {
        var requestTask = -1 // 二维码请求任务号
        var confirmTask = -1 // 确认登录请求任务号
    }

    private var qrSession: QrSession? = null // 进行中的扫码登录

    init {
        work.scheduleWithFixedDelay(
            {
                if (booted && userId.isNotEmpty()) {
                    runCatching { startPush() }.onFailure { error("巡检推送连接", it) }
                }
            }, kKeepAliveSeconds, kKeepAliveSeconds, TimeUnit.SECONDS)
    }

    /** 启动引擎并恢复账号；重复调用只汇报状态。 */
    fun start() = onWork {
        if (!started) {
            started = true
            restore()
        }
        reportState()
    }

    /** 高德宿主的 adiu，申请二维码前由宿主刷新。 */
    fun setAdiu(value: String) = onWork {
        if (!value.isNullOrEmpty() && value != "0" && value.length > 1) {
            hostAdiu = value
        }
    }

    /** 申请二维码；已登录时只汇报状态。 */
    fun requestQr() = onWork {
        if (!started) {
            started = true
            restore()
        }
        if (userId.isNotEmpty()) {
            reportState()
        } else {
            requestQrCode()
        }
    }

    /** 退出互联账号并停止接收。 */
    fun logout() = onWork {
        stopListening()
        val service = account ?: return@onWork
        execute(service, Gbl.create("user.account.model.AccountLogoutRequest"))
    }

    // ---- 引擎初始化（与 CarUI 的 CarLink.boot 一致） ----

    private fun restore() {
        if (!booted) {
            boot()
        }
        if (userId.isEmpty()) {
            userId = Gbl.text(Gbl.field(Gbl.call(account!!, "getUserData"), "uid"))
            if (userId.isNotEmpty()) {
                Log.i(kLogTag, "已恢复互联账号 $userId")
            }
        }
        startPush()
        reportState()
    }

    private fun boot() {
        issue = ""
        val base = root
        val cache = directory(base, "cache")
        ensureEngineAssets(cache)
        deviceId = localInstallId()
        System.loadLibrary("AutoDice")
        System.loadLibrary("Gbl")
        manager = Gbl.staticCall(Gbl.type("servicemanager.ServiceMgr"), "getServiceMgrInstance")
        val baseParam = Gbl.create("servicemanager.model.BaseInitParam")
        Gbl.assign(baseParam, "logPath", path(base, "log"))
        Gbl.assign(baseParam, "logFileName", "carlink")
        Gbl.assign(baseParam, "bLogcat", false)
        Gbl.assign(baseParam, "async", false)
        Gbl.assign(baseParam, "groupMask", kGroupMask)
        Gbl.assign(baseParam, "checkMode", 1)
        Gbl.assign(baseParam, "serverType", 0)
        Gbl.assign(baseParam, "assetPath", cache.absolutePath)
        Gbl.assign(baseParam, "cachePath", cache.absolutePath)
        Gbl.assign(baseParam, "userDataPath", path(base, "userdata"))
        Gbl.assign(baseParam, "aosDBPath", path(base, "aosdb"))
        val platformType = Gbl.type("util.observer.IPlatformInterface")
        val platform = Proxy.newProxyInstance(platformType.classLoader, arrayOf(platformType), PlatformHandler())
        Gbl.call(baseParam, "setIPlatformInterface", platformType to platform)
        val application: Application = context.applicationContext as Application
        requireZero("BASE", Gbl.call(manager!!, "initBaseLibs", Gbl.type("servicemanager.model.BaseInitParam") to baseParam, Application::class.java to application))
        val blParam = Gbl.create("servicemanager.model.BLInitParam")
        val dataPath = Gbl.field(blParam, "dataPath") ?: throw IllegalStateException("BLInitParam 缺少 dataPath")
        Gbl.assign(dataPath, "cfgFilePath", cache.absolutePath)
        val offline = path(base, "offline")
        Gbl.assign(dataPath, "offlinePath", offline)
        Gbl.assign(dataPath, "off3DDataPath", offline)
        Gbl.assign(dataPath, "onlinePath", path(base, "online"))
        Gbl.assign(dataPath, "lndsOfflinePath", path(base, "lnds"))
        val migrate = Gbl.field(blParam, "migrateDataPath") ?: throw IllegalStateException("BLInitParam 缺少 migrateDataPath")
        Gbl.assign(migrate, "syncPath", path(base, "sync"))
        Gbl.assign(migrate, "msgPushPath", path(base, "push"))
        Gbl.assign(migrate, "forecastPath", path(base, "forecast"))
        requireZero("BL", Gbl.call(manager!!, "initBL", Gbl.type("servicemanager.model.BLInitParam") to blParam, Application::class.java to application))
        initAuthorization(base)
        val service = Gbl.call(manager!!, "getBLService", Int::class.javaPrimitiveType!! to kServiceAccount)
            ?: throw IllegalStateException("账号服务不可用")
        val accountParam = Gbl.create("user.account.model.AccountServiceParam")
        Gbl.assign(accountParam, "dataPath", path(base, "account"))
        requireZero("ACCT", Gbl.call(service, "init", Gbl.type("user.account.model.AccountServiceParam") to accountParam))
        val observerType = Gbl.type("user.account.observer.IAccountServiceObserver")
        val observer = Proxy.newProxyInstance(observerType.classLoader, arrayOf(observerType), AccountHandler())
        requireZero("AOBS", Gbl.call(service, "addObserver", observerType to observer))
        account = service
        booted = true
        Log.i(kLogTag, "GBL 引擎与账号服务就绪")
    }

    private fun initAuthorization(base: File) {
        val module = Gbl.staticCall(Gbl.type("authorization.AuthorizationModule"), "getInstance") ?: return
        val param = Gbl.create("authorization.model.AuthorizationInitParam")
        val activation = Gbl.field(param, "activation") ?: return
        Gbl.assign(activation, "szUserDataFileDir", path(base, "activation"))
        val status = Gbl.integer(Gbl.call(module, "init", Gbl.type("authorization.model.AuthorizationInitParam") to param), -1)
        if (status != 0) {
            Log.w(kLogTag, "授权模块初始化状态=$status")
        }
        val control = Gbl.call(module, "getActivationControl")
        val activate = if (control != null) Gbl.integer(Gbl.call(control, "getActivateStatus"), -1) else -1
        Log.i(kLogTag, "车机授权状态=$activate")
    }

    /** 建好推送服务并保证在监听当前账号。 */
    private fun startPush() {
        if (userId.isEmpty()) {
            return
        }
        if (push == null) {
            val service = Gbl.call(manager!!, "getBLService", Int::class.javaPrimitiveType!! to kServicePush)
                ?: throw IllegalStateException("推送服务不可用")
            val param = Gbl.create("user.msgpush.model.MsgPushInitParam")
            Gbl.assign(param, "dataPath", path(root, "push"))
            val observerType = Gbl.type("user.msgpush.observer.IMsgPushServiceObserver")
            val observer = Proxy.newProxyInstance(observerType.classLoader, arrayOf(observerType), PushHandler())
            requireZero("POBS", Gbl.call(service, "addObserver", observerType to observer))
            requireZero("PUSH", Gbl.call(service, "init", Gbl.type("user.msgpush.model.MsgPushInitParam") to param))
            push = service
        }
        val service = push!!
        val status = Gbl.integer(Gbl.call(service, "getMsgPushStatus"), -1)
        if (status == kPushConnected && listeningUser == userId) {
            return
        }
        if (listeningUser.isNotEmpty() && listeningUser != userId) {
            stopListening()
            return
        }
        if (SystemClock.elapsedRealtime() - listenAt < kRelistenIntervalMillis) {
            return
        }
        val info = Gbl.create("user.model.UserLoginInfo")
        Gbl.assign(info, "userId", userId)
        requireZero("LISTEN", Gbl.call(service, "startListen", Gbl.type("user.model.UserLoginInfo") to info))
        listeningUser = userId
        listenAt = SystemClock.elapsedRealtime()
        Log.i(kLogTag, "已开始接收账号 $userId 的推送，状态=${Gbl.integer(Gbl.call(service, "getMsgPushStatus"), -1)}")
        reportState()
    }

    private fun stopListening() {
        val service = push ?: return
        if (listeningUser.isEmpty()) {
            return
        }
        Gbl.call(service, "stopListen")
        listeningUser = ""
    }

    // ---- 扫码登录 ----

    private fun requestQrCode() {
        val service = account ?: return
        qrSession = null
        val session = QrSession()
        qrSession = session
        val request = Gbl.create("user.account.model.QRCodeLoginRequest")
        session.requestTask = execute(service, request)
        Log.i(kLogTag, "已申请二维码，任务 ${session.requestTask}")
        work.schedule({
            if (qrSession === session && session.confirmTask < 0) {
                qrSession = null
                Gbl.call(service, "abortRequest", java.lang.Long.TYPE to session.requestTask.toLong())
                callbacks.onQrFailed("未收到高德二维码，请重试。")
            }
        }, kQrRequestTimeoutSeconds, TimeUnit.SECONDS)
    }

    /** 提交账号请求并返回任务号；失败抛异常。 */
    private fun execute(service: Any, request: Any): Int {
        val code = Gbl.integer(Gbl.call(service, "executeRequest", request.javaClass to request), -1)
        val task = Gbl.long(Gbl.field(request, "taskId"), -1L)
        if (code < 0 || task <= 0L) {
            throw IllegalStateException("请求被拒绝：code=$code task=$task")
        }
        return task.toInt()
    }

    /** 账号服务回调（引擎线程）。 */
    private fun onAccountResult(code: Int, result: Any) {
        work.execute {
            runCatching {
                when (result.javaClass.simpleName) {
                    "QRCodeLoginResult" -> onQrReceived(code, result)
                    "QRCodeLoginConfirmResult" -> onQrConfirmed(code, result)
                    "AccountLogoutResult" -> if (code == 0 || code == kAccountSuccess) {
                        userId = ""
                        listeningUser = ""
                        Log.i(kLogTag, "已退出互联账号")
                        reportState()
                    }
                }
            }.onFailure { error("账号回调", it) }
        }
    }

    private fun onQrReceived(code: Int, result: Any) {
        val session = qrSession ?: return
        val service = account ?: return
        val qr = Gbl.field(result, "qrcode")
        val id = Gbl.text(Gbl.field(qr, "id"))
        val buffer = Gbl.field(Gbl.field(qr, "data"), "buffer") as? ByteArray
        if (id.isEmpty() || buffer == null || buffer.isEmpty() || buffer.size > (1 shl 20)) {
            qrSession = null
            val reason = listOf("code=$code", Gbl.text(Gbl.field(result, "message"))).filter { it.isNotEmpty() && it != "code=0" }.joinToString(" ")
            callbacks.onQrFailed("获取二维码失败${if (reason.isEmpty()) "" else "：$reason"}，请重试。")
            return
        }
        val confirm = Gbl.create("user.account.model.QRCodeLoginConfirmRequest")
        Gbl.assign(confirm, "qrcodeId", id)
        session.confirmTask = execute(service, confirm)
        val timeout = Gbl.integer(Gbl.field(qr, "timeout"), 0)
        Log.i(kLogTag, "已收到二维码 id=$id ${buffer.size}B 有效期=${timeout}s，等待手机确认")
        callbacks.onQr(buffer.clone(), timeout)
        if (timeout > 0) {
            work.schedule({
                if (qrSession === session) {
                    qrSession = null
                    callbacks.onQrFailed("二维码已过期，请刷新。")
                }
            }, timeout.toLong(), TimeUnit.SECONDS)
        }
    }

    private fun onQrConfirmed(code: Int, result: Any) {
        val session = qrSession ?: return
        if (session.confirmTask < 0) {
            return
        }
        // 以 uid 为准：GBL 账号接口成功时返回 20007（"Successful."）而不是 0。
        val uid = Gbl.text(Gbl.field(Gbl.field(result, "profile"), "uid"))
        if (uid.isEmpty()) {
            Log.w(kLogTag, "手机确认登录返回 $code：${Gbl.text(Gbl.field(result, "message"))}")
            callbacks.onQrFailed("手机确认登录失败：${Gbl.text(Gbl.field(result, "message"))}")
            return
        }
        qrSession = null
        userId = uid
        Log.i(kLogTag, "手机已确认登录，账号 $uid（code=$code）")
        startPush()
        reportState()
    }

    // ---- 推送消息 ----

    /** 推送服务回调（引擎线程）。 */
    private fun onPushMessage(message: Any) {
        work.execute {
            runCatching {
                val place = parsePlace(message) ?: return@runCatching
                Log.i(kLogTag, "收到手机发送的地点：${place.name} (${place.lat}, ${place.lon}) poi=${place.poiId}")
                callbacks.onPlace(place)
            }.onFailure { error("推送消息", it) }
        }
    }

    /** 从三种推送消息里取出终点；格式见 CarUI 的 CarLink.destination。 */
    private fun parsePlace(message: Any): Place? {
        val kind = message.javaClass.simpleName
        var content = Gbl.field(message, "content") ?: return null
        val name: String
        val poiId: String
        val lat: Double
        val lon: Double
        when (kind) {
            "AimRoutePushMsg" -> {
                val routeParam = Gbl.field(content, "routeParam") ?: return null
                val destination = Gbl.field(routeParam, "destination")
                val endPoint = (Gbl.field(routeParam, "endPoints") as? List<*>)?.firstOrNull() ?: return null
                name = Gbl.text(Gbl.field(destination, "name"))
                poiId = Gbl.text(Gbl.field(destination, "poiId"))
                lat = Gbl.decimal(Gbl.field(endPoint, "lat"))
                lon = Gbl.decimal(Gbl.field(endPoint, "lon"))
            }
            "DestinationPushMsg" -> {
                val poi = Gbl.field(content, "endPoi") ?: return null
                content = poi
                name = Gbl.text(Gbl.field(poi, "name"))
                poiId = Gbl.text(Gbl.field(poi, "poiId"))
                val location = Gbl.field(poi, "poiLoc") ?: return null
                lat = Gbl.decimal(Gbl.field(location, "lat"))
                lon = Gbl.decimal(Gbl.field(location, "lon"))
            }
            "AimPoiPushMsg" -> {
                name = Gbl.text(Gbl.field(content, "name"))
                poiId = Gbl.text(Gbl.field(content, "poiId"))
                // 这个消息的坐标是百万分之一度整数。
                lat = Gbl.decimal(Gbl.field(content, "lat")) / 1e6
                lon = Gbl.decimal(Gbl.field(content, "lon")) / 1e6
            }
            else -> return null
        }
        if (kotlin.math.abs(lat) > 90.0 || kotlin.math.abs(lon) > 180.0 || (lat == 0.0 && lon == 0.0)) {
            return null
        }
        // 推送消息的接收人必须是当前登录账号，避免旧账号残留消息混入。
        val recipient = Gbl.text(Gbl.field(message, "userId"))
        if (recipient.isNotEmpty() && recipient != userId) {
            return null
        }
        val rawId = Gbl.text(Gbl.field(message, "id"))
        val messageId = Gbl.long(Gbl.field(message, "messageId"), 0L)
        val id = when {
            rawId.isNotEmpty() -> rawId
            messageId > 0L -> messageId.toString()
            else -> ""
        }
        val sentAt = parseTime(Gbl.field(message, "createTime")).takeIf { it > 0L }
            ?: parseTime(Gbl.field(message, "sendTime"))
        return Place(name, poiId, lat, lon, id, sentAt)
    }

    /** 解析消息里的时间字段（秒/毫秒数字或常见日期字符串），失败返回 0。 */
    private fun parseTime(value: Any?): Long {
        if (value == null) {
            return 0L
        }
        if (value is Number) {
            val raw = value.toLong()
            return if (raw in 1L until 1_000_000_000_000L) raw * 1000L else raw.coerceAtLeast(0L)
        }
        val text = value as? String ?: return 0L
        if (text.isEmpty()) {
            return 0L
        }
        text.toLongOrNull()?.let { raw ->
            return if (raw in 1L until 1_000_000_000_000L) raw * 1000L else raw.coerceAtLeast(0L)
        }
        for (pattern in arrayOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX")) {
            try {
                val format = SimpleDateFormat(pattern, Locale.ROOT)
                format.isLenient = false
                format.timeZone = TimeZone.getTimeZone("Asia/Shanghai")
                val position = ParsePosition(0)
                val date = format.parse(text, position) ?: continue
                if (position.index == text.length) {
                    return date.time
                }
            } catch (_: Exception) {
            }
        }
        return 0L
    }

    /** 向上层汇报账号与接收状态。 */
    private fun reportState() {
        val receiving = userId.isNotEmpty() && push != null && listeningUser.isNotEmpty() && listeningUser == userId &&
            Gbl.integer(Gbl.call(push!!, "getMsgPushStatus"), -1) == kPushConnected
        val profile = profile()
        callbacks.onState(
            userId.isNotEmpty(), userId, profile[0], profile[1], profile[2], receiving, issue,
        )
    }

    /** 当前账号资料：昵称、用户名、手机号；未登录或字段缺失时为空串。 */
    private fun profile(): Array<String> {
        val data = runCatching { account?.let { Gbl.call(it, "getUserData") } }.getOrNull()
        return arrayOf(
            Gbl.text(Gbl.field(data, "nickname")),
            Gbl.text(Gbl.field(data, "username")),
            Gbl.text(Gbl.field(data, "mobile")),
        )
    }

    // ---- 引擎回调的动态代理 ----

    /** 引擎向宿主要网络参数：补上 diu（本机安装标识）和 adiu（高德宿主的 adiu）。 */
    private inner class PlatformHandler : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            if (method.declaringClass == Any::class.java) {
                return proxyObject(proxy, method, args)
            }
            if (method.name != "getAosNetworkParam") {
                return null
            }
            val list = args?.firstOrNull() as? MutableList<Any?> ?: return false
            var hasDiu = false
            var hasAdiu = false
            for (item in list) {
                when (Gbl.text(Gbl.field(item, "key"))) {
                    "diu" -> {
                        hasDiu = true
                        if (Gbl.text(Gbl.field(item, "value")).isEmpty()) {
                            Gbl.assign(item!!, "value", deviceId)
                        }
                    }
                    "adiu" -> if (hostAdiu.isNotEmpty()) {
                        hasAdiu = true
                        if (Gbl.text(Gbl.field(item, "value")).isEmpty()) {
                            Gbl.assign(item!!, "value", hostAdiu)
                        }
                    }
                }
            }
            val keyValueType = Gbl.type("util.model.KeyValue")
            if (!hasDiu) {
                list.add(keyValueType.getConstructor(String::class.java, String::class.java).newInstance("diu", deviceId))
            }
            if (!hasAdiu && hostAdiu.isNotEmpty()) {
                list.add(keyValueType.getConstructor(String::class.java, String::class.java).newInstance("adiu", hostAdiu))
            }
            return true
        }
    }

    /** 账号服务观察者的动态代理。 */
    private inner class AccountHandler : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            if (method.declaringClass == Any::class.java) {
                return proxyObject(proxy, method, args)
            }
            val result = args?.getOrNull(2) ?: return null
            onAccountResult(args[1] as? Int ?: -1, result)
            return null
        }
    }

    /** 推送服务观察者的动态代理。 */
    private inner class PushHandler : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            if (method.declaringClass == Any::class.java) {
                return proxyObject(proxy, method, args)
            }
            when (method.name) {
                "notifyStatus" -> Log.i(kLogTag, "推送状态=${args?.firstOrNull()}")
                "notifyMessage" -> args?.firstOrNull()?.let { onPushMessage(it) }
            }
            return null
        }
    }

    /** 动态代理上的 Object 方法。 */
    private fun proxyObject(proxy: Any, method: Method, args: Array<out Any?>?): Any? = when (method.name) {
        "toString" -> "dev.deepal.desktop.amap.carlink.Proxy"
        "hashCode" -> System.identityHashCode(proxy)
        "equals" -> proxy === args?.firstOrNull()
        else -> null
    }

    // ---- 工具 ----

    /** 把任务排到工作线程，异常转为错误状态。 */
    private fun onWork(action: () -> Unit) {
        work.execute {
            runCatching { action() }.onFailure { error("引擎", it) }
        }
    }

    /** 本机安装标识：首次生成并持久化，格式为 32 位十六进制。 */
    private fun localInstallId(): String {
        val saved = prefs.getString("local_install_id", "") ?: ""
        if (Regex("[0-9a-f]{32}").matches(saved)) {
            return saved
        }
        val generated = UUID.randomUUID().toString().replace("-", "")
        prefs.edit().putString("local_install_id", generated).commit()
        return generated
    }

    private fun requireZero(step: String, result: Any?) {
        val code = Gbl.integer(result, -1)
        if (code != 0) {
            throw IllegalStateException("$step 返回 $code")
        }
    }

    private fun directory(parent: File, name: String): File = File(parent, name).also {
        if (!it.isDirectory && !it.mkdirs() && !it.isDirectory) {
            throw IOException("无法创建目录 $it")
        }
    }

    private fun path(parent: File, name: String): String = directory(parent, name).absolutePath

    /**
     * 释放 GBL 的 blRes 资源。旧版包（或带 --no-carlink 构建）会在资源不存在时也留下旧的 .ready 标记，
     * APK 升级后 assets 变了必须重新释放，所以标记里记录版本戳，并核对一个固定资源文件确实存在。
     */
    private fun ensureEngineAssets(cache: File) {
        val marker = File(cache, kMarker)
        val stamp = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.lastUpdateTime}:${info.versionName}:${context.assets.list("blRes")?.size ?: 0}"
        }.getOrDefault("")
        val copied = File(cache, kAssetProbe).isFile
        if (copied && marker.isFile && stamp.isNotEmpty() && marker.readText().trim() == stamp) {
            return
        }
        copyAssets("blRes", cache)
        if (File(cache, kAssetProbe).isFile) {
            marker.writeText(stamp)
        }
    }

    /** 把 assets 子目录完整释放到本地目录。 */
    private fun copyAssets(assetPath: String, target: File) {
        val children = context.assets.list(assetPath) ?: return
        for (child in children) {
            val source = "$assetPath/$child"
            val destination = File(target, child)
            val nested = context.assets.list(source)
            if (nested != null && nested.isNotEmpty()) {
                copyAssets(source, destination)
            } else {
                destination.parentFile?.mkdirs()
                context.assets.open(source).use { input -> destination.outputStream().use { input.copyTo(it) } }
            }
        }
    }

    private fun error(action: String, error: Throwable) {
        Log.w(kLogTag, "手机互联：$action 失败", error)
        issue = "$action 失败：${error.message ?: error.javaClass.simpleName}"
        val profile = profile()
        callbacks.onState(userId.isNotEmpty(), userId, profile[0], profile[1], profile[2], false, issue)
        if (action == "引擎" && userId.isEmpty()) {
            callbacks.onQrFailed(issue)
        }
    }
}
