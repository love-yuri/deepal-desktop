package dev.deepal.desktop.shell

import android.app.ActivityOptions
import android.os.Binder
import android.os.Bundle
import android.content.AttributionSource
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.util.Log
import android.view.Surface
import dev.deepal.desktop.AUTHORITY
import dev.deepal.desktop.CREATE
import dev.deepal.desktop.CardDisplayProvider
import dev.deepal.desktop.DESTROY_CONTENT_ON_REMOVAL
import dev.deepal.desktop.DISPLAY_FLAG_TRUSTED
import dev.deepal.desktop.LAUNCH
import dev.deepal.desktop.MEMORY
import dev.deepal.desktop.RECORDING
import dev.deepal.desktop.RELEASE
import dev.deepal.desktop.REPLACE
import dev.deepal.desktop.RESIZE
import dev.deepal.desktop.TRUSTED
import dev.deepal.desktop.vehicle.L06Signals



/** 平台签名进程和 shell 使用相同的屏幕策略。二级 Activity 是目标应用自己启动的，必须使用受信屏。 */
internal fun createCardDisplay(manager: DisplayManager, slot: Int, w: Int, h: Int, dpi: Int, surface: Surface): VirtualDisplay {
    require(slot in 0..1 && w in 1..8192 && h in 1..8192 && dpi in 1..1600 && surface.isValid)
    val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
        DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or DESTROY_CONTENT_ON_REMOVAL or TRUSTED
    val name = if (slot == 0) "DeepalNavigation" else "DeepalApp"
    val display = checkNotNull(manager.createVirtualDisplay(name, w, h, dpi, surface, flags))
    if (display.display.displayId <= 0 || display.display.flags and DISPLAY_FLAG_TRUSTED == 0) {
        display.release()
        error("系统未授予受信副屏")
    }
    return display
}

/** 仅在 app_process 内使用。桌面只能指定公开入口，不能提供 Intent、启动参数或用户 ID。 */
private class CardLauncher(private val ownerUid: Int) {
    private val user = ownerUid / 100000
    private val pm = Class.forName("android.app.AppGlobals").getMethod("getPackageManager").invoke(null)
    private val packageApi = Class.forName("android.content.pm.IPackageManager")
    private val query = packageApi.getMethod("queryIntentActivities", Intent::class.java, String::class.java,
        java.lang.Long.TYPE, Integer.TYPE)
    private val tasks = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
    private val start = Class.forName("android.app.IActivityTaskManager").getMethod("startActivityAsUser",
        Class.forName("android.app.IApplicationThread"), String::class.java, String::class.java, Intent::class.java,
        String::class.java, IBinder::class.java, String::class.java, Integer.TYPE, Integer.TYPE,
        Class.forName("android.app.ProfilerInfo"), Bundle::class.java, Integer.TYPE)
    private val windowing = ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Integer.TYPE)

    private fun allowed(component: ComponentName, category: String): Boolean {
        // 使用包名隐式查询，让系统匹配 MAIN 和入口类别。直接设置 component 会绕过过滤器。
        val filter = Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(component.packageName)
        val slice = query.invoke(pm, filter, null, 0L, user) ?: return false
        val matches = slice.javaClass.getMethod("getList").invoke(slice) as List<*>
        return matches.any {
            val info = (it as? ResolveInfo)?.activityInfo ?: return@any false
            info.packageName == component.packageName && info.name == component.className &&
                info.exported && info.enabled && info.applicationInfo.enabled &&
                (info.permission.isNullOrEmpty() ||
                    packageApi.getMethod("checkUidPermission", String::class.java, Integer.TYPE)
                        .invoke(pm, info.permission, ownerUid) == PackageManager.PERMISSION_GRANTED)
        }
    }

    fun launch(component: ComponentName, display: Int, navigation: Boolean) {
        require(display > 0 && component.packageName.isNotBlank() && component.className.isNotBlank())
        val category = if (navigation && allowed(component, Intent.CATEGORY_INFO)) Intent.CATEGORY_INFO else {
            check(allowed(component, Intent.CATEGORY_LAUNCHER)) { "不是桌面可启动的应用入口" }
            Intent.CATEGORY_LAUNCHER
        }
        val intent = Intent(Intent.ACTION_MAIN).addCategory(category).setComponent(component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(display)
        windowing.invoke(options, 1) // WINDOWING_MODE_FULLSCREEN
        val result = start.invoke(tasks, null, "com.android.shell", null, intent, null, null, null, -1, 0,
            null, options.toBundle(), user) as Int
        // START_SUCCESS / START_TASK_TO_FRONT / START_DELIVERED_TO_TOP。实际出画仍由 GL 确认。
        check(result == 0 || result == 2 || result == 3) { "系统未接受卡片启动请求 result=$result" }
    }
}

/** 本桌面的两个显示槽位及 C518 记录仪只读状态。 */
internal class ShellDisplays(private val ownerUid: Int) : Binder(), AutoCloseable {
    private class ShellContext : ContextWrapper(null) {
        override fun getPackageName() = "com.android.shell"
        override fun getOpPackageName() = packageName
        override fun getApplicationContext(): Context = this
        override fun getDeviceId() = 0 // Android 14 默认设备
        override fun getMainLooper(): Looper = Looper.getMainLooper()
        override fun getAttributionTag(): String? = null
        override fun getAttributionSource(): AttributionSource =
            AttributionSource.Builder(Process.myUid()).setPackageName(packageName).build()
    }

    private val context = ShellContext()
    private val launcher by lazy { CardLauncher(ownerUid) }
    private val manager by lazy {
        DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            .apply { isAccessible = true }.newInstance(context)
    }
    private val screens = mutableMapOf<Int, VirtualDisplay>()
    private val packages = mutableMapOf<Int, String>()
    private val dvr = if (android.os.Build.MODEL == "C518") DvrMonitor() else null
    private var closed = false

    /** app_process 没有 Activity，直接使用 Android 13/14 的外部 ContentProvider 接口传递 Binder。 */
    fun register(token: String) {
        val activityManager = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)
        val api = Class.forName("android.app.IActivityManager")
        val lease = Binder()
        val user = ownerUid / 100000
        val holder = checkNotNull(api.getMethod("getContentProviderExternal", String::class.java,
            Integer.TYPE, IBinder::class.java, String::class.java)
            .invoke(activityManager, AUTHORITY, user, lease, "DeepalCard"))
        try {
            val provider = holder.javaClass.getField("provider").get(holder)
            val call = Class.forName("android.content.IContentProvider").getMethod("call",
                AttributionSource::class.java, String::class.java, String::class.java, String::class.java, Bundle::class.java)
            val args = Bundle().apply { putBinder("service", this@ShellDisplays) }
            val reply = call.invoke(provider, context.attributionSource, AUTHORITY, "register", token, args) as? Bundle
            check(reply?.getBoolean("accepted") == true) { "桌面拒绝显示服务注册" }
        } finally {
            api.getMethod("removeContentProviderExternalAsUser", String::class.java, IBinder::class.java, Integer.TYPE)
                .invoke(activityManager, AUTHORITY, lease, user)
        }
    }

    @Synchronized
    fun owns(id: Int) = id > 0 && screens.values.any { it.display.displayId == id }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != MEMORY || reply == null) return displayTransaction(code, data, reply, flags)
        data.enforceInterface(AUTHORITY)
        // 仅接受本会话的显示器 ID。包名来自助手实际启动的入口，调用方不能指定 PID 或包名。
        val targets = synchronized(this) {
            if (getCallingUid() != ownerUid || closed) throw SecurityException("无效的卡片会话")
            List(2) { slot ->
                val id = data.readInt()
                packages[slot]?.takeIf { id > 0 && screens[slot]?.display?.displayId == id }
            }
        }
        data.enforceNoDataAvail()
        // 进程查询和文件读取不持有显示与触摸共用的锁。
        val identity = clearCallingIdentity()
        try {
            val processes = if (targets.all { it == null }) emptyList() else runCatching {
                val manager = android.app.ActivityManager::class.java.getMethod("getService").invoke(null)
                val method = Class.forName("android.app.IActivityManager").getMethod("getRunningAppProcesses")
                cardProcesses(method.invoke(manager) as? List<*>)
            }.getOrDefault(emptyList())
            reply.writeNoException()
            for (name in targets) reply.writeLong(name?.let { CardRss.sumKiB(it, ownerUid / 100000, processes) } ?: -1L)
            return true
        } finally {
            restoreCallingIdentity(identity)
        }
    }

    @Synchronized
    private fun displayTransaction(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code !in CREATE..RECORDING || reply == null) return super.onTransact(code, data, reply, flags)
        if (getCallingUid() != ownerUid || closed) throw SecurityException("无效的卡片会话")
        data.enforceInterface(AUTHORITY)
        if (code == RECORDING) {
            data.enforceNoDataAvail()
            reply.writeNoException()
            reply.writeInt(dvr?.state() ?: -1)
            return true
        }
        val slot = data.readInt()
        require(slot in 0..1)
        val identity = clearCallingIdentity()
        try {
            val display = if (code == CREATE) {
                check(!screens.containsKey(slot))
                val w = data.readInt()
                val h = data.readInt()
                val dpi = data.readInt()
                val surface = Surface.CREATOR.createFromParcel(data)
                try {
                    createCardDisplay(manager, slot, w, h, dpi, surface).also { screens[slot] = it }
                } catch (error: Throwable) {
                    surface.release()
                    throw error
                }
            } else {
                checkNotNull(screens[slot]).also { check(it.display.displayId == data.readInt()) }
            }
            val id = display.display.displayId
            when (code) {
                RESIZE -> {
                    val w = data.readInt()
                    val h = data.readInt()
                    val dpi = data.readInt()
                    require(w in 1..8192 && h in 1..8192 && dpi in 1..1600)
                    display.resize(w, h, dpi)
                }
                REPLACE -> {
                    val old = display.surface
                    val next = Surface.CREATOR.createFromParcel(data)
                    try {
                        display.surface = next
                    } catch (error: Throwable) {
                        next.release()
                        throw error
                    }
                    old?.release()
                }
                RELEASE -> release(slot)
                LAUNCH -> {
                    val component = ComponentName.CREATOR.createFromParcel(data)
                    data.enforceNoDataAvail()
                    launcher.launch(component, id, slot == 0)
                    packages[slot] = component.packageName
                }
            }
            reply.writeNoException()
            reply.writeInt(id)
            return true
        } catch (error: Throwable) {
            Log.w("ShellTouch", "卡片显示操作失败 code=$code", error)
            throw IllegalStateException("卡片显示操作失败")
        } finally {
            restoreCallingIdentity(identity)
        }
    }

    private fun release(slot: Int) {
        packages.remove(slot)
        val screen = screens.remove(slot) ?: return
        val surface = screen.surface
        try { screen.release() } finally { surface?.release() }
    }

    @Synchronized
    override fun close() {
        closed = true
        dvr?.close()
        screens.keys.toList().forEach { runCatching { release(it) } }
    }
}

/** 每次会话固定使用创建它的服务和副屏 ID，避免旧回调操作新屏幕。 */
internal class RemoteCardDisplay(private val slot: Int, w: Int, h: Int, dpi: Int, surface: Surface,
                                onDeath: () -> Unit) {
    private val service = checkNotNull(CardDisplayProvider.service)
    private val death = IBinder.DeathRecipient { onDeath() }
    val id: Int = transact(CREATE) {
        it.writeInt(w)
        it.writeInt(h)
        it.writeInt(dpi)
        surface.writeToParcel(it, 0)
    }

    init {
        check(id > 0)
        service.linkToDeath(death, 0)
    }

    private fun transact(code: Int, write: (Parcel) -> Unit): Int {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(AUTHORITY)
            data.writeInt(slot)
            if (code != CREATE) data.writeInt(id)
            write(data)
            check(service.transact(code, data, reply, 0))
            reply.readException()
            return reply.readInt()
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    fun resize(width: Int, height: Int, dpi: Int) = transact(RESIZE) {
        it.writeInt(width)
        it.writeInt(height)
        it.writeInt(dpi)
    }

    fun replace(surface: Surface) = transact(REPLACE) { surface.writeToParcel(it, 0) }

    fun launch(component: ComponentName) = transact(LAUNCH) { component.writeToParcel(it, 0) }

    fun release() {
        runCatching { service.unlinkToDeath(death, 0) }
        runCatching { transact(RELEASE) {} }.onFailure { Log.w("ActivityViews", "副屏已断开", it) }
    }
}
