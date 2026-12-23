package dev.deepal.desktop.status

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import dev.deepal.desktop.Native
import dev.deepal.desktop.core.Channel
import dev.deepal.desktop.core.ConnectivityKey

/**
 * 顶栏的连接与记录状态。Wi-Fi、蓝牙音频和蜂窝制式全部来自系统回调，回调统一在主线程执行；
 * C518 没有回调可用的蜂窝格数和记录仪状态由 [L06Status] 低频采样后送回主线程。
 * 每次变化上报一轮五个整数；只订阅显示所需的状态，不读取 SSID、电话号码或蓝牙设备名称。
 */
internal class StatusService(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val networks = context.getSystemService(ConnectivityManager::class.java)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val phone = context.getSystemService(TelephonyManager::class.java)
    private val wifiNetworks = mutableSetOf<Network>()
    private var connectedAudio = false
    private var inService = false
    private var generation = 0
    private var bars = 0
    private var started = false
    private var vehicle: L06Status? = null
    private var tbox: Pair<Int, Int>? = null // C518 的蜂窝制式与格数，null 表示未读到
    private var recording = -1
    private var last: IntArray? = null // 上次上报的一轮状态

    private fun update() {
        if (!started) return
        val network = tbox ?: if (inService) generation to bars else 0 to 0
        publish(intArrayOf(
            if (wifiNetworks.isNotEmpty()) 1 else 0,
            if (connectedAudio) 1 else 0,
            network.first,
            network.second,
            recording
        ))
    }

    /** 只在一轮状态与上次不同时上报。 */
    private fun publish(state: IntArray) {
        if (state.contentEquals(last)) return
        last = state.copyOf()
        Native.publishInts(Channel.CONNECTIVITY, ConnectivityKey.STATE, state)
    }

    /** native 侧就绪后重发当前状态，补上启动竞态期间丢掉的上报。 */
    fun republish() {
        main.post {
            last = null
            update()
        }
    }

    private val wifi = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            wifiNetworks.add(network)
            update()
        }

        override fun onLost(network: Network) {
            wifiNetworks.remove(network)
            update()
        }
    }

    /** 蓝牙图标代表已接入蓝牙音频，而不是仅打开了蓝牙开关。 */
    private fun updateAudio() {
        connectedAudio = audio?.getDevices(AudioManager.GET_DEVICES_ALL)?.any {
            when (it.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> true
                else -> false
            }
        } == true
        update()
    }

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = updateAudio()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = updateAudio()
    }

    private val radio = object : TelephonyCallback(), TelephonyCallback.DisplayInfoListener,
        TelephonyCallback.SignalStrengthsListener, TelephonyCallback.ServiceStateListener {
        override fun onDisplayInfoChanged(info: TelephonyDisplayInfo) {
            generation = when (info.overrideNetworkType) {
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA,
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED -> 5
                else -> when (info.networkType) {
                    TelephonyManager.NETWORK_TYPE_NR -> 5
                    TelephonyManager.NETWORK_TYPE_LTE -> 4
                    TelephonyManager.NETWORK_TYPE_UMTS, TelephonyManager.NETWORK_TYPE_HSPA,
                    TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_HSDPA,
                    TelephonyManager.NETWORK_TYPE_HSUPA, TelephonyManager.NETWORK_TYPE_TD_SCDMA -> 3
                    TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GPRS,
                    TelephonyManager.NETWORK_TYPE_GSM -> 2
                    else -> 0
                }
            }
            update()
        }

        override fun onSignalStrengthsChanged(signal: SignalStrength) {
            bars = signal.level.coerceIn(0, 4)
            update()
        }

        override fun onServiceStateChanged(state: ServiceState) {
            inService = state.state == ServiceState.STATE_IN_SERVICE
            update()
        }
    }

    fun start() {
        if (started) return
        started = true
        // 单独监听 Wi-Fi，避免同时有车载蜂窝数据或 VPN 时把已连接的 Wi-Fi 误判为断开。
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        runCatching { networks?.registerNetworkCallback(request, wifi, main) }
        runCatching { audio?.registerAudioDeviceCallback(devices, main) }
        runCatching { phone?.registerTelephonyCallback(context.mainExecutor, radio) }
        if (android.os.Build.MODEL == "C518") {
            vehicle = L06Status { signal, state ->
                tbox = signal
                recording = state
                update()
            }.also { it.start() }
        }
        updateAudio()
    }

    fun stop() {
        if (!started) return
        started = false
        vehicle?.stop()
        vehicle = null
        tbox = null
        recording = -1
        runCatching { networks?.unregisterNetworkCallback(wifi) }
        runCatching { audio?.unregisterAudioDeviceCallback(devices) }
        runCatching { phone?.unregisterTelephonyCallback(radio) }
        wifiNetworks.clear()
        connectedAudio = false
        inService = false
        generation = 0
        bars = 0
        publish(intArrayOf(0, 0, 0, 0, -1))
    }
}
