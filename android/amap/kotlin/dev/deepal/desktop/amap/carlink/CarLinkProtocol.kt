package dev.deepal.desktop.amap.carlink

import android.os.Bundle

/** 主进程与引擎进程（:carlink）之间的消息编号。 */
internal object CarLinkProtocol {
    const val START = 1 // 主→引擎：启动引擎并恢复账号
    const val SET_ADIU = 2 // 主→引擎：高德宿主的 adiu
    const val REQUEST_QR = 3 // 主→引擎：申请二维码
    const val LOGOUT = 4 // 主→引擎：退出账号
    const val STATE = 10 // 引擎→主：账号与接收状态
    const val QR = 11 // 引擎→主：二维码内容
    const val QR_FAILED = 12 // 引擎→主：二维码没拿到或已过期
    const val PLACE = 13 // 引擎→主：手机推送的地点

    const val KEY_ADIU = "adiu" // String
    const val KEY_LOGGED_IN = "loggedIn" // Boolean
    const val KEY_UID = "uid" // String
    const val KEY_NICKNAME = "nickname" // String：账号昵称
    const val KEY_USERNAME = "username" // String：账号用户名
    const val KEY_MOBILE = "mobile" // String：绑定手机号
    const val KEY_RECEIVING = "receiving" // Boolean
    const val KEY_ISSUE = "issue" // String：最近一次错误，可能为空
    const val KEY_CONTENT = "content" // ByteArray：引擎下发的二维码图片或文本数据
    const val KEY_TIMEOUT = "timeout" // Int：二维码有效期（秒）
    const val KEY_MESSAGE = "message" // String
    const val KEY_NAME = "name" // String
    const val KEY_POI_ID = "poiId" // String
    const val KEY_LAT = "lat" // Double
    const val KEY_LON = "lon" // Double
    const val KEY_ID = "id" // String：消息编号
    const val KEY_SENT_AT = "sentAt" // Long：发送时间（毫秒）
}

/** 手机推送来的一个地点（GCJ-02 坐标），可以装进 Bundle 跨进程传递。 */
internal class Place(
    val name: String, // 地点名称
    val poiId: String, // 高德 POI 编号
    val lat: Double, // 纬度
    val lon: Double, // 经度
    val id: String, // 消息编号，去重用
    val sentAt: Long = 0L, // 发送时间（毫秒），用于区分重复消息与重复发送
) {
    fun toBundle(): Bundle = Bundle().apply {
        putString(CarLinkProtocol.KEY_NAME, name)
        putString(CarLinkProtocol.KEY_POI_ID, poiId)
        putDouble(CarLinkProtocol.KEY_LAT, lat)
        putDouble(CarLinkProtocol.KEY_LON, lon)
        putString(CarLinkProtocol.KEY_ID, id)
        putLong(CarLinkProtocol.KEY_SENT_AT, sentAt)
    }

    companion object {
        fun fromBundle(data: Bundle): Place? {
            val lat = data.getDouble(CarLinkProtocol.KEY_LAT, Double.NaN)
            val lon = data.getDouble(CarLinkProtocol.KEY_LON, Double.NaN)
            if (lat.isNaN() || lon.isNaN()) {
                return null
            }
            return Place(
                data.getString(CarLinkProtocol.KEY_NAME) ?: "",
                data.getString(CarLinkProtocol.KEY_POI_ID) ?: "",
                lat,
                lon,
                data.getString(CarLinkProtocol.KEY_ID) ?: "",
                data.getLong(CarLinkProtocol.KEY_SENT_AT, 0L),
            )
        }
    }
}
