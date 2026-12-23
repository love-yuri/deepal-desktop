package dev.deepal.desktop.seat

import android.app.Activity
import android.content.Intent

/** 座椅设置服务。座椅的加热和通风状态目前没有可读属性，设置交给原厂空调页面，桌面不猜测。 */
internal object SeatService {
    /**
     * 打开原厂空调页面里的座椅设置。
     * @return 已交给原厂页面时为真；设备上没有该页面时为假
     */
    fun openSettings(activity: Activity): Boolean = runCatching {
        activity.startActivity(
            Intent().setClassName("com.wt.airconditioner", "com.wt.airconditioner.ui.activity.AirMainActivity")
        )
        true
    }.getOrDefault(false)
}
