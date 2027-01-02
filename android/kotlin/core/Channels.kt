package dev.deepal.desktop.core

/**
 * Kotlin 向 native 上报的通道与键。数值必须与 C++ 的 `deepal.app.native_bridge` 一致，
 * 两侧各有一份常量，改动时一起改。
 */
internal object Channel {
    const val APPEARANCE = 1     // 系统外观
    const val VEHICLE = 2        // 车辆状态
    const val DRIVE_ASSIST = 3   // 智驾与巡航原值
    const val HVAC = 4           // 空调
    const val MEDIA = 5          // 媒体会话
    const val WIFI = 6           // Wi-Fi
    const val CONNECTIVITY = 7   // 连接与记录仪状态
    const val CARD = 8           // 分屏卡片
    const val SHELL = 9          // 桌面壳层
    const val SETTINGS = 10      // 桌面设置状态
}

internal object AppearanceKey {
    /** bit0 深色，bit1 关闭动画，bit8 起为字体缩放百分比。 */
    const val FLAGS = 1
}

internal object VehicleKey {
    const val SPEED = 1
    const val GEAR = 2
    const val CURRENT_GEAR = 3
    const val RANGE_KM = 4
    const val BATTERY = 5
    const val CHARGE_KM = 6
    const val CHARGE_CONSUMPTION = 7
    const val LAMPS = 8
    const val OUTSIDE = 9
    const val TURN_LEFT = 10
    const val TURN_RIGHT = 11
    const val BRAKE = 12
    const val BELT_WARNINGS = 13
    const val CHARGING = 14
    const val DISCHARGING = 15
    const val HIGH_BEAM = 16
    const val AUTO_HOLD = 17
}

/** 前九项与原厂属性清单一一对应，后续为仪表图标与 IVS 读数。 */
internal object DriveAssistKey {
    const val ACC_WORK_MODE = 1
    const val IACC_WORK_MODE = 2
    const val ACC_IACCHWA_MODE = 3
    const val ADS_STATUS_INFO = 4
    const val DRIVE_ASSIST_FEEDBACK = 5
    const val CRUISE_INDICATE = 6
    const val TARGET_CRUISE_SPEED = 7
    const val ADS_AUTO_DRIVE_STATE = 8
    const val ADS_NDA_STATUS = 9
    const val SMART_MODE = 10
    const val SMART_TONE = 11
    const val SPEED_LIMIT_KPH = 12
    const val CRUISE_KPH = 13
}

internal object HvacKey {
    const val ROUND = 1
    const val DIAGNOSTIC = 2
    /** 一条失败分两次上报：先以 ERROR_TARGET + 项序号为键上报目标值，再以 ERROR_MESSAGE 上报说明。 */
    const val ERROR_TARGET = 16
    const val ERROR_MESSAGE = 17
}

internal object MediaKey {
    const val SESSION = 1
    const val ARTWORK = 2
}

internal object WifiKey {
    const val SNAPSHOT = 1
}

internal object ConnectivityKey {
    const val STATE = 1
}

internal object CardKey {
    const val MAP_EMBEDDED = 1
    const val APP_STATE = 2
    const val MAP_HOME = 3 // 仅在托管高德首页可以打开地图设置
    const val MAP_PHONE_LOGGED_IN = 4 // 手机高德账号状态，与车机扫码登录相互独立
    const val MAP_POINT = 5 // 地图点按或长按，立即打开桌面地点面板
    const val MAP_POINT_DETAIL = 6 // 仅更新同一次选点尚未关闭的面板
    const val MAP_APPEARANCE = 7 // 高德原生日间、夜间或跟随系统选项
}

internal object ShellKey {
    /** 系统返回键：请求关闭最上层的弹层或浮窗。 */
    const val BACK = 1
}

internal object SettingsKey {
    /** 设置状态位：bit0 导航引导条，bit1 系统状态栏，bit2 原车车速悬浮控件，bit3 开机自启动。 */
    const val STATE = 1
    /** 设置操作失败等一次性提示文字。 */
    const val MESSAGE = 2
    /** 当前系统默认桌面包名。 */
    const val DEFAULT_DESKTOP = 3
}
