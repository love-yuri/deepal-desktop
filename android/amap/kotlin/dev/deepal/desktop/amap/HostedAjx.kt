package dev.deepal.desktop.amap

import android.util.Log
import com.autonavi.jni.ajx3.ajx_biz.BizEntry
import com.autonavi.jni.ajx3.platform.ackor.AjxFileInfo
import com.autonavi.minimap.ajx3.upgrade.Ajx3UpgradeManager

/** 17.06 的启动与回前台共用这一个更新入口，按需下载、页面生命周期仍由原管理器处理。 */
internal class HostedAjx private constructor() : Ajx3UpgradeManager() {
    override fun checkUpgradeAsync(startup: Boolean) {
        Log.i(kTag, "已跳过 AJX 自动更新 startup=$startup")
    }

    companion object {
        private const val kTag = "HostedAjx"
        private val drive = DriveBundle()

        fun install() {
            val type = Ajx3UpgradeManager::class.java
            synchronized(type) {
                val instance = type.getDeclaredField("sInstance").apply { isAccessible = true }
                if (instance.get(null) == null) instance.set(null, HostedAjx())
                check(Ajx3UpgradeManager.getInstance() is HostedAjx) { "AJX 更新管理器已初始化" }
                Log.i(kTag, "已关闭主进程 AJX 自动更新检查")
            }
        }

        /** 首次托管时锁定，进入导航时再核对一次，覆盖初始化未完成和窗口重建。 */
        fun pinNavigation() {
            runCatching {
                val biz = BizEntry.getInstance()
                val state = drive.pin(AjxFileInfo::getFileDataByPath, biz::useAndFrozenBundle) { request ->
                    biz.onRollback(request) {
                        Log.w(kTag, "高德已通知驾车资源回退，待下次冷启动核对")
                    }
                }
                when (state) {
                    DriveBundle.State.PINNED -> Log.i(kTag, "已核对并锁定桌面驾车页")
                    DriveBundle.State.UNAVAILABLE -> Log.w(kTag, "驾车资源暂不可用，未锁定")
                    DriveBundle.State.ROLLBACK -> Log.w(kTag, "驾车资源不匹配，已请求仅回退驾车包")
                }
            }.onFailure { Log.w(kTag, "核对驾车资源失败", it) }
        }
    }
}
