package dev.deepal.desktop.wifi

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.SupplicantState
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import dev.deepal.desktop.Native
import dev.deepal.desktop.core.Channel
import dev.deepal.desktop.core.Task
import dev.deepal.desktop.core.Worker
import dev.deepal.desktop.core.WifiKey
import dev.deepal.desktop.core.Workers
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.util.concurrent.atomic.AtomicInteger

private const val kConnectTimeoutMs = 30_000
private const val kScanTimeoutMs = 8_000L
private const val kProtocol = 1 // 快照协议版本，与 native 的 WifiService::publish_snapshot 一致

/**
 * Wi-Fi 面板的平台侧。所有系统调用和状态写入都在主线程串行执行，
 * 每次状态变化把一份版本化二进制快照上报给 native；命令受理不等于连接成功。
 * 状态全部来自系统回调（广播、网络回调），只有扫描超时是调度器上的一个延时任务。
 */
internal object WifiService {
    private val main = Handler(Looper.getMainLooper())
    private val revision = AtomicInteger(0)

    private var app: Context? = null
    private var wifi: WifiManager? = null
    private var connectivity: ConnectivityManager? = null
    private var location: LocationManager? = null
    private var started = false
    private var receiving = false
    private var scanning = false
    private var scanGeneration = 0
    private var networks: List<WifiRow> = emptyList()
    private var scanMessage = ""
    private var connectState = 0
    private var connectId = 0
    private var connectSsid = ""
    private var connectMessage = ""
    private var session: Attempt? = null
    private var scanTimeout: Task? = null // 等待扫描结果的超时任务

    private data class Current(val connected: Boolean, val ssid: String, val ip: String)

    private val defaultCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = emit()
        override fun onLost(network: Network) = emit()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = emit()
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!started) return
            when (intent?.action) {
                WifiManager.SCAN_RESULTS_AVAILABLE_ACTION -> {
                    val updated = intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false)
                    scanGeneration++
                    scanning = false
                    scanTimeout?.cancel()
                    scanTimeout = null
                    scanMessage = when {
                        !hasScanPermission() -> permissionMessage()
                        !readNetworks() -> "无法读取扫描结果，请检查权限"
                        networks.isNotEmpty() -> ""
                        !locationEnabled() -> "请开启系统定位后刷新"
                        !updated -> "扫描过于频繁，请稍后重试"
                        else -> "未发现附近网络"
                    }
                    emit()
                }
                WifiManager.WIFI_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_UNKNOWN)
                    if (state != WifiManager.WIFI_STATE_ENABLED) {
                        scanning = false
                        if (state == WifiManager.WIFI_STATE_DISABLED) networks = emptyList()
                    }
                    emit()
                }
                WifiManager.NETWORK_STATE_CHANGED_ACTION -> emit()
            }
        }
    }

    private class Attempt(val ssid: String) {
        var network: Network? = null
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (session === this@Attempt && started) connected(this@Attempt, network)
            }
            override fun onLost(network: Network) {
                if (session === this@Attempt && started) lost(this@Attempt, network)
            }
            override fun onUnavailable() {
                if (session === this@Attempt && started) unavailable(this@Attempt)
            }
        }
    }

    /** 启动状态监听；由 Activity 生命周期在应用上下文调用。 */
    fun start(context: Context) {
        main.post {
            if (started) return@post
            val ctx = context.applicationContext
            app = ctx
            wifi = ctx.getSystemService(WifiManager::class.java)
            connectivity = ctx.getSystemService(ConnectivityManager::class.java)
            location = ctx.getSystemService(LocationManager::class.java)
            started = true
            val filter = IntentFilter().apply {
                addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
            }
            receiving = runCatching {
                ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                true
            }.getOrDefault(false)
            runCatching { connectivity?.registerDefaultNetworkCallback(defaultCallback, main) }
            emit()
        }
    }

    /** 停止监听并解除应用网络请求；不保留连接回调。 */
    fun stop() {
        main.post {
            if (!started) return@post
            started = false
            scanGeneration++
            scanTimeout?.cancel()
            scanTimeout = null
            cancelSession()
            if (receiving) runCatching { app?.unregisterReceiver(receiver) }
            receiving = false
            runCatching { connectivity?.unregisterNetworkCallback(defaultCallback) }
            runCatching { connectivity?.bindProcessToNetwork(null) }
            app = null
            wifi = null
            connectivity = null
            location = null
            scanning = false
            networks = emptyList()
            scanMessage = ""
            connectState = 0
            connectId = 0
            connectSsid = ""
            connectMessage = ""
        }
    }

    /** native 侧就绪后重发当前状态，补上启动竞态期间丢掉的上报。 */
    fun republish() {
        main.post { if (started) emit() }
    }

    /** Activity 回到前台后重新核对权限和连接状态。 */
    fun resume() {
        main.post { if (started) emit() }
    }

    /** 扫描附近网络；无权限或 Wi-Fi 关闭时由快照报告原因。 */
    fun requestScan() {
        main.post { scanNow() }
    }

    /** 权限结果回来后重新尝试扫描。 */
    fun onPermissionsResult() {
        main.post { if (started) scanNow() }
    }

    /** 请求系统开启 Wi-Fi；设备禁止普通应用切换时如实提示。 */
    @Suppress("DEPRECATION")
    fun requestEnable() {
        main.post {
            if (!started) return@post
            val manager = wifi ?: return@post
            val ok = runCatching { manager.isWifiEnabled || manager.setWifiEnabled(true) }.getOrDefault(false)
            if (!ok) scanMessage = "无法在此设备上开启 Wi-Fi，请在系统设置中开启"
            emit()
        }
    }

    /** 用口令请求连接指定网络，连接结果由系统回调确认。 */
    fun requestConnect(ssid: String, security: Int, password: String, requestId: Int) {
        main.post { connectNow(ssid, security, password, requestId) }
    }

    /** Android 13 起需要附近设备权限，扫描仍需精确定位；12 起须与粗略定位一起请求。 */
    fun requiredPermissions(): Array<String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return arrayOf(
                Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        }
        return arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    private fun scanNow() {
        if (!started) return
        val ctx = app
        val manager = wifi
        if (ctx == null || manager == null) {
            scanMessage = "此设备不支持 Wi-Fi"
            emit()
            return
        }
        scanGeneration++
        scanning = false
        scanTimeout?.cancel()
        scanTimeout = null
        if (!hasScanPermission()) {
            networks = emptyList()
            scanMessage = permissionMessage()
            emit()
            return
        }
        val enabled = runCatching { manager.isWifiEnabled }.getOrDefault(false)
        if (!enabled) {
            networks = emptyList()
            scanMessage = "Wi-Fi 已关闭"
            emit()
            return
        }
        readNetworks()
        scanMessage = ""
        val scan = runCatching { manager.startScan() }
        val requested = scan.getOrDefault(false)
        scanning = requested
        if (!requested) {
            scanMessage = when {
                networks.isNotEmpty() -> ""
                scan.exceptionOrNull() is SecurityException ->
                    permissionMessage().ifEmpty { "无法扫描附近网络，请检查系统定位与权限" }
                !locationEnabled() -> "请开启系统定位后刷新"
                else -> "扫描请求未启动，请稍后重试"
            }
        } else {
            val generation = scanGeneration
            // 系统迟迟不回扫描结果时按时超时；扫描结果到达会取消它。
            scanTimeout = Workers.after(kScanTimeoutMs, Worker.Main) {
                if (started && scanning && generation == scanGeneration) {
                    scanning = false
                    scanMessage = if (networks.isEmpty()) "扫描超时，请稍后重试" else ""
                    emit()
                }
            }
        }
        emit()
    }

    private fun readNetworks(): Boolean {
        if (!hasScanPermission()) return false
        val results = runCatching { wifi?.scanResults }.getOrNull() ?: return false
        val entries = results.mapNotNull { result ->
            val ssid = result.SSID
            if (ssid.isNullOrEmpty()) null
            else WifiScanEntry(ssid, WifiRules.signalLevel(result.level), result.capabilities ?: "")
        }
        val info = current()
        val connectedLevel = if (info.connected && info.ssid.isNotEmpty()) {
            WifiRules.signalLevel(runCatching { wifi?.connectionInfo?.rssi }.getOrNull() ?: -127)
        } else null
        networks = WifiRules.visible(entries, info.ssid, connectedLevel)
        return true
    }

    private fun connectNow(ssid: String, security: Int, password: String, requestId: Int) {
        if (!started) return
        cancelSession()
        connectId = requestId
        if (ssid.isBlank()) {
            failConnect(ssid, "网络名称无效")
            return
        }
        val error = WifiRules.passwordError(security, password)
        if (error != null) {
            failConnect(ssid, error)
            return
        }
        if (!hasScanPermission()) {
            failConnect(ssid, permissionMessage())
            return
        }
        val manager = wifi
        val cm = connectivity
        if (manager == null || cm == null) {
            failConnect(ssid, "此设备不支持 Wi-Fi")
            return
        }
        val enabled = runCatching { manager.isWifiEnabled }.getOrDefault(false)
        if (!enabled) {
            failConnect(ssid, "Wi-Fi 已关闭")
            return
        }
        val request = runCatching {
            val builder = WifiNetworkSpecifier.Builder().setSsid(ssid)
            when (security) {
                WifiRules.WPA3 -> builder.setWpa3Passphrase(password)
                WifiRules.WPA2 -> builder.setWpa2Passphrase(password)
            }
            NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(builder.build())
                .build()
        }.getOrNull()
        if (request == null) {
            failConnect(ssid, "密码或网络参数无效")
            return
        }
        val next = Attempt(ssid)
        session = next
        connectState = 1
        connectSsid = ssid
        connectMessage = "正在连接 $ssid…"
        emit()
        try {
            cm.requestNetwork(request, next.callback, main, kConnectTimeoutMs)
        } catch (error: Exception) {
            if (session === next) {
                session = null
                failConnect(ssid, if (error is SecurityException) {
                    permissionMessage().ifEmpty { "无法发起连接，请检查系统权限和网络状态" }
                } else {
                    "无法发起连接，请检查网络状态"
                })
            }
        }
    }

    private fun connected(attempt: Attempt, network: Network) {
        attempt.network = network
        connectState = 2
        connectSsid = attempt.ssid
        connectMessage = "已连接 ${attempt.ssid}"
        runCatching { connectivity?.bindProcessToNetwork(network) }
        emit()
    }

    private fun lost(attempt: Attempt, network: Network) {
        if (attempt.network != network) return
        attempt.network = null
        runCatching { connectivity?.bindProcessToNetwork(null) }
        connectState = 3
        connectSsid = attempt.ssid
        connectMessage = "连接已断开"
        finish(attempt)
        emit()
    }

    private fun unavailable(attempt: Attempt) {
        runCatching { connectivity?.bindProcessToNetwork(null) }
        finish(attempt)
        failConnect(attempt.ssid, "无法连接到 ${attempt.ssid}，请检查密码或信号")
    }

    private fun failConnect(ssid: String, message: String) {
        connectState = 3
        connectSsid = ssid
        connectMessage = message
        emit()
    }

    private fun finish(attempt: Attempt) {
        if (session !== attempt) return
        session = null
        runCatching { connectivity?.unregisterNetworkCallback(attempt.callback) }
    }

    private fun cancelSession() {
        val current = session ?: return
        session = null
        runCatching { connectivity?.unregisterNetworkCallback(current.callback) }
        runCatching { connectivity?.bindProcessToNetwork(null) }
    }

    private fun cleanSsid(value: String?): String {
        val ssid = value?.removeSurrounding("\"") ?: return ""
        return if (ssid.isEmpty() || ssid == "<unknown ssid>") "" else ssid
    }

    private fun wifiCapabilities(cm: ConnectivityManager, network: Network): NetworkCapabilities? =
        runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
            ?.takeIf { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }

    /**
     * 当前连接不一定由本应用发起，也可能不是系统默认网络。
     * 从网络能力、WifiManager 连接信息、扫描结果与配置网络依次读取 SSID，不编造名称。
     */
    private fun current(): Current {
        val cm = connectivity ?: return Current(false, "", "")
        val sessionNetwork = session?.network
        val activeNetwork = cm.activeNetwork
        val sessionWifi = sessionNetwork?.takeIf { wifiCapabilities(cm, it) != null }
        val activeWifi = activeNetwork?.takeIf { wifiCapabilities(cm, it) != null }
        val anyWifi = sessionWifi ?: activeWifi ?: runCatching {
            cm.allNetworks.firstOrNull { wifiCapabilities(cm, it) != null }
        }.getOrNull()
        val capabilities = anyWifi?.let { wifiCapabilities(cm, it) }
        val legacy = runCatching { wifi?.connectionInfo }.getOrNull()
        val legacyConnected = runCatching {
            wifi?.isWifiEnabled == true && legacy?.supplicantState == SupplicantState.COMPLETED
        }.getOrDefault(false)
        if (anyWifi == null && !legacyConnected) return Current(false, "", "")

        var ssid = cleanSsid((capabilities?.transportInfo as? WifiInfo)?.ssid)
        if (ssid.isEmpty()) ssid = cleanSsid(legacy?.ssid)
        if (ssid.isEmpty() && !legacy?.bssid.isNullOrEmpty()) {
            val bssid = legacy?.bssid
            ssid = cleanSsid(runCatching {
                wifi?.scanResults?.firstOrNull { it.BSSID.equals(bssid, ignoreCase = true) }?.SSID
            }.getOrNull())
        }
        if (ssid.isEmpty() && legacy != null && legacy.networkId >= 0) {
            ssid = cleanSsid(runCatching {
                wifi?.configuredNetworks?.firstOrNull { it.networkId == legacy.networkId }?.SSID
            }.getOrNull())
        }
        if (ssid.isEmpty() && sessionWifi != null) ssid = cleanSsid(session?.ssid)

        val ipNetwork = anyWifi ?: runCatching {
            cm.allNetworks.firstOrNull { wifiCapabilities(cm, it) != null }
        }.getOrNull()
        var ip = runCatching {
            ipNetwork?.let { network ->
                cm.getLinkProperties(network)?.linkAddresses
                    ?.firstOrNull { it.address is Inet4Address }?.address?.hostAddress
            }
        }.getOrNull() ?: ""
        if (ip.isEmpty()) {
            val raw = runCatching { legacy?.ipAddress ?: 0 }.getOrDefault(0)
            if (raw != 0) {
                ip = "${raw and 0xff}.${(raw shr 8) and 0xff}.${(raw shr 16) and 0xff}.${(raw shr 24) and 0xff}"
            }
        }
        return Current(true, ssid, ip)
    }

    private fun permissionMessage(): String {
        val missingNearby = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !granted(Manifest.permission.NEARBY_WIFI_DEVICES)
        val missingLocation = !granted(Manifest.permission.ACCESS_FINE_LOCATION)
        return WifiRules.permitLabel(!missingNearby, !missingLocation)
    }

    private fun hasScanPermission(): Boolean {
        val nearby = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            granted(Manifest.permission.NEARBY_WIFI_DEVICES)
        return WifiRules.canScan(nearby, granted(Manifest.permission.ACCESS_FINE_LOCATION))
    }

    private fun granted(permission: String): Boolean {
        val ctx = app ?: return false
        return ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun locationEnabled(): Boolean =
        runCatching { location?.isLocationEnabled == true }.getOrDefault(true)

    /** 把当前状态编成一份快照上报；每次系统回调都走这里，不做定时刷新。 */
    private fun emit() {
        if (!started) return
        app ?: return
        val supported = wifi != null
        val enabled = runCatching { wifi?.isWifiEnabled == true }.getOrDefault(false)
        val permission = hasScanPermission()
        if (!permission) scanMessage = permissionMessage()
        val info = current()
        val flags = (if (supported) 1 else 0) or
            (if (enabled) 2 else 0) or
            (if (permission) 4 else 0) or
            (if (scanning) 8 else 0) or
            (if (info.connected) 16 else 0) or
            (if (locationEnabled()) 32 else 0)
        runCatching { Native.publishBlob(Channel.WIFI, WifiKey.SNAPSHOT, encode(flags, info)) }
    }

    private fun encode(flags: Int, info: Current): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { stream ->
            stream.writeInt(kProtocol)
            stream.writeInt(revision.incrementAndGet())
            stream.writeInt(flags)
            stream.writeInt(connectState)
            stream.writeInt(connectId)
            stream.writeInt(networks.size)
            writeString(stream, connectSsid)
            writeString(stream, connectMessage)
            writeString(stream, info.ssid)
            writeString(stream, info.ip)
            writeString(stream, scanMessage)
            for (row in networks) {
                writeString(stream, row.ssid)
                stream.writeInt(row.level)
                stream.writeInt(row.security)
                stream.writeInt(if (row.connected) 1 else 0)
            }
        }
        return out.toByteArray()
    }

    private fun writeString(stream: DataOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        stream.writeInt(bytes.size)
        stream.write(bytes)
    }
}
