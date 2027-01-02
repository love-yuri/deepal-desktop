package dev.deepal.desktop.vehicle

import android.car.VehiclePropertyIds

/**
 * 车辆属性编号。标准属性取自 SDK 34 的 [VehiclePropertyIds]；
 * 其余是 C518 厂商属性，SDK 里没有具名常量，只能按编号订阅。
 */
internal object VehicleIds {
    // 已在实车使用
    /** ID_IP_CLUSTER_SPEED：仪表 IP 域车速，原始值 0.01 km/h。 */
    const val CLUSTER_SPEED = 557855977
    /** ID_IP_CLUSTER_WARN_ICON_INFO：仪表警告图标，按区域返回状态码，和 SystemUI ClusterView 同源。 */
    const val CLUSTER_WARN_ICON_INFO = 692073946
    const val IVS_INFO_CHANNEL = 561002237 // 0x217036fd，原厂仪表的限速、巡航和超速提醒共用
    const val CLUSTER_SPEED_LIMIT = 60 // 仪表图标区域，决定是否显示数字限速
    const val DRV_FUNCTION_INFO = 692073669 // 区域 6 为制动开关
    const val DRIVE_COMMON_CTRL = 692073677 // 区域 2 为行车制动
    const val BMS_RESIDUAL_ENERGY = 557856394 // 电池剩余能量，0.1 kWh
    const val BMS_SOC_INFO = 557856446 // 电池管理系统 SOC，千分比
    const val CLUSTER_REAR_BELT = 8 // 后排三个座位分别上报
    const val CLUSTER_DRIVER_BELT = 9 // 主驾未系安全带
    const val CLUSTER_PASSENGER_BELT = 10 // 副驾未系安全带
    const val CLUSTER_AUTO_HOLD = 20 // 自动驻车：白灯待命，绿灯驻车
    const val CLUSTER_TURN_LEFT = 30 // 左转向灯：0 关闭，1 点亮
    const val CLUSTER_TURN_RIGHT = 31 // 右转向灯：0 关闭，1 点亮
    const val CLUSTER_HIGH_BEAM = 35 // 远光灯，区别于区域 58 的自动远光
    const val CLUSTER_CHARGING = 42 // 充电状态灯，区域 41 仅表示插枪
    const val CLUSTER_DISCHARGING = 43 // 外放电状态灯
    const val CLUSTER_ACC_LIGHT = 64 // ACC 指示灯状态码
    const val CLUSTER_IACC_LIGHT = 65 // IACC 指示灯状态码
    const val CLUSTER_NCA_LIGHT = 68 // NCA 指示灯状态码
    const val GEAR_SELECTION = VehiclePropertyIds.GEAR_SELECTION // 289408000
    const val CURRENT_GEAR = VehiclePropertyIds.CURRENT_GEAR     // 289408001

    // 其他车型的 Android Car 标准属性
    val RANGE_REMAINING = VehiclePropertyIds.RANGE_REMAINING
    val EV_BATTERY_LEVEL = VehiclePropertyIds.EV_BATTERY_LEVEL
    val EV_CURRENT_BATTERY_CAPACITY = VehiclePropertyIds.EV_CURRENT_BATTERY_CAPACITY
    val INFO_EV_BATTERY_CAPACITY = VehiclePropertyIds.INFO_EV_BATTERY_CAPACITY
    val HEADLIGHTS_STATE = VehiclePropertyIds.HEADLIGHTS_STATE
    val ENV_OUTSIDE_TEMPERATURE = VehiclePropertyIds.ENV_OUTSIDE_TEMPERATURE

    // 智驾与巡航属性：待实车验证。枚举含义没有确认，只记录原值。
    const val ACC_WORK_MODE = 557847335
    const val IACC_WORK_MODE = 557855744
    const val ACC_IACCHWA_MODE = 557855748
    const val ADS_STATUS_INFO = 692073541
    const val DRIVE_ASSIST_STATUS_FEEDBACK = 692073702
    const val CRUISE_INDICATE = 692074147
    const val TAR_CRUISE_SPD = 557856418
    const val ADS_AUTODRIVESTATE = 826278877
    const val ADS_NDA_STATUS = 826279499

    /** 全部待验证的智驾与巡航属性，名称只用于日志。 */
    val driveAssist: List<Pair<String, Int>> = listOf(
        "ACC_WORK_MODE" to ACC_WORK_MODE,
        "IACC_WORK_MODE" to IACC_WORK_MODE,
        "ACC_IACCHWA_MODE" to ACC_IACCHWA_MODE,
        "ADS_STATUS_INFO" to ADS_STATUS_INFO,
        "DRIVE_ASSIST_STATUS_FEEDBACK" to DRIVE_ASSIST_STATUS_FEEDBACK,
        "CRUISE_INDICATE" to CRUISE_INDICATE,
        "TAR_CRUISE_SPD" to TAR_CRUISE_SPD,
        "ADS_AUTODRIVESTATE" to ADS_AUTODRIVESTATE,
        "ADS_NDA_STATUS" to ADS_NDA_STATUS
    )

    /** 属性名；厂商属性只用于日志。 */
    fun name(id: Int): String = driveAssist.firstOrNull { it.second == id }?.first
        ?: when (id) {
            CLUSTER_SPEED -> "IP_CLUSTER_SPEED"
            CLUSTER_WARN_ICON_INFO -> "IP_CLUSTER_WARN_ICON_INFO"
            IVS_INFO_CHANNEL -> "IVS_INFO_CHANNEL"
            BMS_RESIDUAL_ENERGY -> "BMS_RESIDUAL_ENERGY"
            BMS_SOC_INFO -> "BMS_SOC_INFO"
            GEAR_SELECTION -> "GEAR_SELECTION"
            CURRENT_GEAR -> "CURRENT_GEAR"
            else -> "property#$id"
        }
}
