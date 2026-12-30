package dev.deepal.desktop.amap

import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.os.Parcelable
import android.util.Base64
import android.util.Log
import dev.deepal.desktop.core.HiddenApi
import java.io.File

private const val kLogTag = "SignatureSpoof" // 日志标签
private const val kPackage = "yuri.deepal.desktop" // 合并包的包名；签名改写只对本包生效，高德按包名查自己时看到的是原版证书
private const val kPristineAsset = "assets/origin/base.apk" // 合并包内随包携带的原版 APK
/** 高德 17.06 原版签名证书（X.509 DER，609 字节，SHA-1 edd04a69…c53f）。 */
private const val kCertificate =
    "MIICXTCCAcagAwIBAgIETAMnKDANBgkqhkiG9w0BAQUFADByMQswCQYDVQQGEwJjbjEQMA4GA1UECBMHYmVpamluZzEQMA4GA1UEBxMHYmVpamluZzERMA8GA1UEChMIYXV0b25hdmkxGjAYBgNVBAsTEW1vYmlsZSBkZXBhcnRtZW50MRAwDgYDVQQDEwdtaW5pbWFwMCAXDTEwMDUzMTAzMDQwOFoYDzIwNjUwMzAzMDMwNDA4WjByMQswCQYDVQQGEwJjbjEQMA4GA1UECBMHYmVpamluZzEQMA4GA1UEBxMHYmVpamluZzERMA8GA1UEChMIYXV0b25hdmkxGjAYBgNVBAsTEW1vYmlsZSBkZXBhcnRtZW50MRAwDgYDVQQDEwdtaW5pbWFwMIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQCsJFya9LrTLtAH57peo1wD4m6eMT5Ap28+V5+o5hLCimPpB4ay3pzDcs6HxV5Q4vXm7EYzZuCIdzykjffVafAlXIRJdtNwCq2/ByMGQjvzI2fwfrUlCpC6C9VteuoYUDa1GAkGitcz+ywcLO8Pl5AJ1o3nPqEA5s2AAv6qAme0lwIDAQABMA0GCSqGSIb3DQEBBQUAA4GBAKUgZsDt+8nuWl/0yv85nbEadBsxVC1uacvP7wNZdniiVLQQKjxC++KQOvQy9vj93K2HBP4ulSw5tbv6yJIBnzLGe9vQgfQMXWNEN/Hm6+J9dnxiG5VSTIB7DRMYUY9yHEYQO4Mci7zvG3GSxtbOvhyDxvWqBGrSjbxvAThakGAc"

/**
 * 让本进程看到高德的官方签名。合并包改用桌面的密钥重签，包名换成桌面的；
 * 高德自身和各第三方 SDK 读签名都经由 PackageManager，而它返回的每个 PackageInfo 都是由
 * PackageInfo.CREATOR 从 Parcel 还原出来的：把这个 CREATOR 换成包装，本包的签名在创建时换成原版证书。
 * 不替换任何框架对象，PackageManager 与 IPackageManager 都保持原样。
 * 高德自带的安全 SDK 还会直接读 APK 文件校验签名，所以同时把安全库对真实 APK 的读取重定向到原版副本。
 * 必须在进程里任何签名查询之前安装，所以由组件工厂在应用创建前调用。
 */
internal object SignatureSpoof {
    private val signature: Signature by lazy { Signature(Base64.decode(kCertificate, Base64.DEFAULT)) }
    private var installed = false // 已安装

    /** 安装签名改写；重复调用返回已安装的结果。 */
    fun install(): Boolean {
        if (installed) {
            return true
        }
        return try {
            val creatorField = PackageInfo::class.java.getDeclaredField("CREATOR")
            creatorField.isAccessible = true
            if (creatorField.get(null) !is SpoofCreator) {
                val wrapped = SpoofCreator(creatorField.get(null) as Parcelable.Creator<PackageInfo>)
                HiddenApi.setStaticObjectField("android.content.pm.PackageInfo", "CREATOR", "Landroid/os/Parcelable\$Creator;", wrapped)
                if (creatorField.get(null) !== wrapped) {
                    Log.w(kLogTag, "CREATOR 替换未生效")
                    return false
                }
                // 框架在应用绑定阶段就查询过本包信息并缓存了真实签名；关掉这个进程级缓存，之后的查询才会重新还原。
                runCatching {
                    Class.forName("android.content.pm.PackageManager").getDeclaredMethod("disablePackageInfoCache").invoke(null)
                }.onFailure { Log.w(kLogTag, "无法关闭包信息缓存", it) }
            }
            installed = true
            Log.i(kLogTag, "签名改写已安装")
            prepareApkRedirect()
            true
        } catch (error: Throwable) {
            Log.w(kLogTag, "签名改写安装失败", error)
            false
        }
    }

    /** 就地替换 PackageInfo 里的签名字段；调用方没有请求的字段为空，保持不动。 */
    private fun spoof(info: PackageInfo) {
        if (info.signatures != null) {
            info.signatures = arrayOf(signature)
        }
        info.signingInfo?.let { replaceSigningInfo(it) }
    }

    /**
     * 就地替换 SigningInfo 内部的签名明细（android.content.pm.SigningDetails）。明细类是隐藏类且构造签名
     * 随版本变化，所以不新建，只改它身上的签名字段；失败时保留系统返回的值。
     */
    private fun replaceSigningInfo(current: Any) {
        try {
            val details = current.javaClass.getDeclaredField("mSigningDetails").apply { isAccessible = true }.get(current) ?: return
            details.javaClass.getDeclaredField("mSignatures").apply {
                isAccessible = true
                set(details, arrayOf(signature))
            }
            details.javaClass.getDeclaredField("mPastSigningCertificates").apply {
                isAccessible = true
                set(details, null)
            }
        } catch (error: Throwable) {
            Log.w(kLogTag, "无法替换 SigningInfo", error)
        }
    }

    /**
     * 本进程 APK 的完整路径：取 ActivityThread 绑定数据里的 ApplicationInfo.sourceDir。
     * Android 17 / Linux 6.18 的 /proc/self/maps 会把长路径中间缩成 "..."（如 ../../~~xxx...sktop==/base.apk），
     * 原生 mappedApk 读到的缩写路径无法打开，所以优先用 Java 侧的系统数据。
     */
    private fun sourceApk(): String = runCatching {
        val threadClass = Class.forName("android.app.ActivityThread")
        val thread = threadClass.getMethod("currentActivityThread").invoke(null) ?: return ""
        val bind = threadClass.getDeclaredField("mBoundApplication").apply { isAccessible = true }.get(thread) ?: return ""
        val info = bind.javaClass.getDeclaredField("appInfo").apply { isAccessible = true }.get(bind)
            as? android.content.pm.ApplicationInfo ?: return ""
        info.sourceDir ?: ""
    }.getOrDefault("")

    /** 装好重定向钩子，解出原版副本并告诉原生层重定向目标。 */
    private fun prepareApkRedirect() {
        // 钩子必须先于安全库加载装好，之后加载的模块在 dlopen 时补上。
        HiddenApi.installRedirect()
        val apk = sourceApk().ifEmpty { HiddenApi.mappedApk() }
        if (apk.isEmpty()) {
            Log.w(kLogTag, "无法确定当前 APK 路径，跳过 APK 重定向")
            return
        }
        val user = android.os.Process.myUid() / 100000
        val pristine = ensurePristine(apk, "/data/user/$user/$kPackage") ?: return
        HiddenApi.setRedirect(apk, pristine)
        Log.i(kLogTag, "APK 重定向已生效：$apk -> $pristine")
    }

    /**
     * 从当前安装包里解出原版 APK。多个进程可能同时首次启动，先写临时文件再原子重命名。
     * @param apk 当前安装包（合并包）路径
     * @param dataDir 应用私有数据目录
     * @return 原版副本路径；解压失败时返回空
     */
    private fun ensurePristine(apk: String, dataDir: String): String? {
        return try {
            val target = File(dataDir, "origin/base.apk")
            java.util.zip.ZipFile(apk).use { archive ->
                val entry = archive.getEntry(kPristineAsset) ?: return null
                val expected = entry.size
                if (target.exists() && target.length() == expected) {
                    return target.absolutePath
                }
                val temporary = File(dataDir, "origin/base.apk.tmp.${android.os.Process.myPid()}")
                temporary.parentFile?.mkdirs()
                archive.getInputStream(entry).use { input -> temporary.outputStream().use { input.copyTo(it) } }
                if (!temporary.renameTo(target)) {
                    temporary.delete()
                    // 另一个进程可能刚好先完成了重命名；它写完的副本同样可用。
                    repeat(50) {
                        if (target.exists() && target.length() == expected) return target.absolutePath
                        Thread.sleep(100)
                    }
                    return null
                }
            }
            Log.i(kLogTag, "原版 APK 已解压到 ${target.absolutePath}")
            target.absolutePath
        } catch (error: Throwable) {
            Log.w(kLogTag, "解压原版 APK 失败", error)
            null
        }
    }

    /** PackageInfo.CREATOR 的包装：Parcel 还原出的本包信息在交给调用方之前换掉签名。 */
    private class SpoofCreator(private val original: Parcelable.Creator<PackageInfo>) : Parcelable.Creator<PackageInfo> {
        override fun createFromParcel(source: android.os.Parcel): PackageInfo {
            val info = original.createFromParcel(source)
            if (info.packageName == kPackage) {
                spoof(info)
            }
            return info
        }

        override fun newArray(size: Int): Array<PackageInfo?> = original.newArray(size)
    }
}
