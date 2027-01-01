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
    const val PLAN = 13 // 引擎→主：手机推送的路线或地点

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
    const val KEY_NAME = "name"
    const val KEY_SCHEME = "scheme"
    const val KEY_RESTORE = "restore"
    const val KEY_DEDUP = "dedup"
}

/** 路线在引擎线程组装、压缩。只有推送的地点或完整路线会带有可打开的 scheme。 */
internal class CarLinkPlan(
    val name: String,
    val scheme: String?,
    val restore: Boolean,
    val dedup: String,
) {
    fun toBundle(): Bundle = Bundle().apply {
        putString(CarLinkProtocol.KEY_NAME, name)
        putString(CarLinkProtocol.KEY_SCHEME, scheme)
        putBoolean(CarLinkProtocol.KEY_RESTORE, restore)
        putString(CarLinkProtocol.KEY_DEDUP, dedup)
    }

    companion object {
        fun fromBundle(data: Bundle) = CarLinkPlan(
            data.getString(CarLinkProtocol.KEY_NAME).orEmpty(),
            data.getString(CarLinkProtocol.KEY_SCHEME),
            data.getBoolean(CarLinkProtocol.KEY_RESTORE),
            data.getString(CarLinkProtocol.KEY_DEDUP).orEmpty(),
        )
    }
}
