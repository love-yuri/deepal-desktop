package dev.deepal.desktop
import dev.deepal.desktop.wifi.*

/** 纯 JVM 规则回归，不连接车机 Wi-Fi 或系统服务。 */
fun main() {
    check(WifiRules.security("[ESS]") == WifiRules.OPEN)
    check(WifiRules.security("[WPA2-PSK-CCMP][ESS]") == WifiRules.WPA2)
    check(WifiRules.security("[WPA3-SAE-CCMP][ESS]") == WifiRules.WPA3)
    check(WifiRules.security("[WPA2-PSK+SAE-CCMP][ESS]") == WifiRules.WPA2)
    check(WifiRules.security("[RSN-PSK-CCMP]") == WifiRules.WPA2)
    check(WifiRules.security("[WEP][ESS]") == WifiRules.UNSUPPORTED)
    check(WifiRules.security("[WPA-PSK-TKIP]") == WifiRules.UNSUPPORTED)
    check(WifiRules.security("[WPA2-EAP-CCMP][ESS]") == WifiRules.UNSUPPORTED)
    check(WifiRules.security("[OWE][ESS]") == WifiRules.UNSUPPORTED)

    val rows = WifiRules.visible(
        listOf(
            WifiScanEntry("", 4, "[ESS]"),
            WifiScanEntry("Beta", 2, "[WPA2-PSK-CCMP][ESS]"),
            WifiScanEntry("Alpha", 3, "[WPA2-PSK-CCMP][ESS]"),
            WifiScanEntry("Beta", 4, "[WPA3-SAE-CCMP][ESS]"),
            WifiScanEntry("  ", 4, "[ESS]"),
            WifiScanEntry("Current", 1, "[ESS]"),
            WifiScanEntry("Gamma", 99, "[ESS]")
        ),
        "Current"
    )
    check(rows.map { it.ssid } == listOf("Current", "Beta", "Gamma", "Alpha"))
    check(rows[0].connected && rows[0].level == 1 && rows[0].security == WifiRules.OPEN)
    check(rows[1].level == 4 && rows[1].security == WifiRules.WPA3)
    check(rows[2].level == 4 && !rows[2].connected)

    val fallback = WifiRules.visible(
        listOf(WifiScanEntry("Other", 3, "[ESS]")),
        "琳",
        2
    )
    check(fallback.map { it.ssid } == listOf("琳", "Other"))
    check(fallback[0].connected && fallback[0].security == WifiRules.CONNECTED && fallback[0].level == 2)
    check(WifiRules.visible(emptyList(), "Missing").isEmpty())

    check(WifiRules.signalLevel(-33) == 4)
    check(WifiRules.signalLevel(-55) == 3)
    check(WifiRules.signalLevel(-66) == 2)
    check(WifiRules.signalLevel(-85) == 1)
    check(WifiRules.signalLevel(-100) == 0)

    check(WifiRules.passwordError(WifiRules.OPEN, "") == null)
    check(WifiRules.passwordError(WifiRules.WPA2, "1234567") == "密码长度应为 8–63 位")
    check(WifiRules.passwordError(WifiRules.WPA2, "12345678") == null)
    check(WifiRules.passwordError(WifiRules.WPA3, "correct horse") == null)
    check(WifiRules.passwordError(WifiRules.WPA2, "a".repeat(63)) == null)
    check(WifiRules.passwordError(WifiRules.WPA2, "z".repeat(64)) == "64 位密码只能包含十六进制字符")
    check(WifiRules.passwordError(WifiRules.WPA2, "0123abcd".repeat(8)) == null)
    check(WifiRules.passwordError(WifiRules.WPA2, "a".repeat(65)) == "密码长度应为 8–63 位")
    check(WifiRules.passwordError(WifiRules.WPA2, "密码密码密码密码") == "密码只能包含英文、数字和常用符号")
    check(WifiRules.passwordError(WifiRules.UNSUPPORTED, "12345678") == "暂不支持此加密方式")

    check(WifiRules.canScan(true, true))
    check(!WifiRules.canScan(false, true) && !WifiRules.canScan(true, false))
    check(WifiRules.permitLabel(false, false) == "需要附近设备与定位权限")
    check(WifiRules.permitLabel(false, true) == "需要附近设备权限")
    check(WifiRules.permitLabel(true, false) == "需要定位权限")
    check(WifiRules.permitLabel(true, true) == "")
    println("WifiRulesTest passed")
}
