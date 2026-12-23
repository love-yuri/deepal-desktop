package dev.deepal.desktop.wifi

/** 单次系统扫描条目，只保留列表与连接判定需要的字段。 */
internal data class WifiScanEntry(
    val ssid: String,
    val level: Int,
    val capabilities: String
)

/** 界面列表行；security 数值与 C++ WifiSecurity 保持一致。 */
internal data class WifiRow(
    val ssid: String,
    val level: Int,
    val security: Int,
    val connected: Boolean
)

/** Wi-Fi 扫描与口令规则的纯 JVM 部分，不访问 Android 服务。 */
internal object WifiRules {
    const val OPEN = 0
    const val WPA2 = 1
    const val WPA3 = 2
    const val UNSUPPORTED = 3
    const val CONNECTED = 4

    /** 从 ScanResult.capabilities 分类；未知能力不当作开放网络。 */
    fun security(capabilities: String): Int {
        val text = capabilities.uppercase()
        if (text.contains("WEP") || text.contains("EAP") || text.contains("SUITE-B") ||
            text.contains("OWE") || text.contains("WPA3-ENTERPRISE") ||
            text.contains("WPA3-ENT")) return UNSUPPORTED
        val sae = text.contains("SAE") || text.contains("WPA3")
        val wpa2 = text.contains("WPA2") || text.contains("RSN")
        val wpa1 = text.contains("WPA")
        return when {
            sae && wpa2 -> WPA2 // 过渡网络按 WPA2 口令请求，由系统协商
            sae -> WPA3
            wpa2 -> WPA2
            wpa1 -> UNSUPPORTED
            else -> OPEN
        }
    }

    /**
     * 去重并按当前连接、信号强度排序；空 SSID 无法按名称连接，直接忽略。
     * 扫描未返回当前连接时，用系统连接信息补一行，避免名称和已连接状态消失。
     */
    fun visible(
        entries: List<WifiScanEntry>,
        connectedSsid: String,
        connectedLevel: Int? = null
    ): List<WifiRow> {
        val best = LinkedHashMap<String, WifiScanEntry>()
        for (entry in entries) {
            if (entry.ssid.isBlank()) continue
            val previous = best[entry.ssid]
            if (previous == null || entry.level > previous.level) best[entry.ssid] = entry
        }
        val rows = best.values.map { entry ->
            WifiRow(
                ssid = entry.ssid,
                level = entry.level.coerceIn(0, 4),
                security = security(entry.capabilities),
                connected = entry.ssid == connectedSsid
            )
        }.toMutableList()
        if (connectedSsid.isNotBlank() && rows.none { it.ssid == connectedSsid } && connectedLevel != null) {
            rows.add(WifiRow(connectedSsid, connectedLevel.coerceIn(0, 4), CONNECTED, true))
        }
        return rows.sortedWith(
            compareByDescending<WifiRow> { it.connected }
                .thenByDescending { it.level }
                .thenBy { it.ssid.lowercase() }
        )
    }

    /** 连接前校验口令；开放网络不需要密码。 */
    fun passwordError(security: Int, password: String): String? = when (security) {
        OPEN -> null
        WPA2, WPA3 -> when {
            password.length in 8..63 ->
                if (password.all { it.code in 0x20..0x7e }) null else "密码只能包含英文、数字和常用符号"
            password.length == 64 ->
                if (password.all { it in "0123456789abcdefABCDEF" }) null else "64 位密码只能包含十六进制字符"
            else -> "密码长度应为 8–63 位"
        }
        else -> "暂不支持此加密方式"
    }

    /** 扫描和读取当前名称需要附近设备与定位权限。 */
    fun canScan(nearby: Boolean, fineLocation: Boolean): Boolean = nearby && fineLocation

    /** RSSI（dBm）换算为 5 级信号格数 0–4；阈值与系统 WifiManager 换算一致。 */
    fun signalLevel(rssi: Int): Int {
        if (rssi <= -100) return 0
        if (rssi >= -44) return 4
        return ((rssi + 100) * 4 / 56).coerceIn(0, 4)
    }

    /** 按缺失项给出权限提示，不读取其它设备信息。 */
    fun permitLabel(nearby: Boolean, fineLocation: Boolean): String = when {
        !nearby && !fineLocation -> "需要附近设备与定位权限"
        !nearby -> "需要附近设备权限"
        !fineLocation -> "需要定位权限"
        else -> ""
    }
}
