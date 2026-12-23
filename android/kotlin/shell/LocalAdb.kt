package dev.deepal.desktop.shell

import dev.deepal.desktop.CardDisplayProvider
import dev.deepal.desktop.core.Worker
import dev.deepal.desktop.core.Workers
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.util.Log
import android.widget.EditText
import android.widget.Toast
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

private const val kAdbTag = "LocalAdb"

/** 通过本机回环 ADB 取得 shell 身份，用于把目标应用启动到虚拟显示器并转发触摸。 */
object LocalAdb {
    private const val kConnectService = "_adb-tls-connect._tcp."
    private const val kPairingService = "_adb-tls-pairing._tcp."
    private val directPorts = listOf(5555, 5557)
    private val directHosts = listOf("127.0.0.1", "::1")
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var server: PrivateAdbServer? = null
    @Volatile private var app: Context? = null
    @Volatile private var serial: String? = null
    @Volatile private var ready = false
    private val pending = ArrayList<(Boolean) -> Unit>()
    private var state = State.IDLE
    private var promptActivity: Activity? = null

    private enum class State { IDLE, CONNECTING, PROMPT, PAIRING }

    fun isReady(): Boolean = ready

    /** 应用启动时在后台尝试连接，不弹对话框；失败后等待用户选择应用时再申请。 */
    fun warmUp(activity: Activity) {
        val context = activity.applicationContext
        synchronized(lock) { app = context }
        if (Build.MODEL == "C518") return connectCar(context, null)
        synchronized(lock) {
            if (ready || state != State.IDLE) return
            state = State.CONNECTING
        }
        Workers.run(Worker.Io) {
            val connected = runCatching { connect(context) }
                .onFailure { Log.w(kAdbTag, "预热本机 ADB 失败", it) }
                .getOrDefault(false)
            if (connected) {
                promote(context)
                return@run
            }
            val waiting: Boolean
            synchronized(lock) {
                waiting = pending.isNotEmpty()
                if (!waiting) state = State.IDLE
            }
            if (waiting) {
                main.post {
                    val owner = promptActivity
                    if (owner != null && !owner.isFinishing && !owner.isDestroyed) prompt(owner) else complete(false)
                }
            }
        }
    }

    /** 请求本机 ADB 能力；尚未连接时在后台尝试，并在需要时弹配对框。回调在主线程。 */
    fun ensure(activity: Activity, callback: (Boolean) -> Unit) {
        val context = activity.applicationContext
        synchronized(lock) { app = context }
        if (Build.MODEL == "C518") return connectCar(context, callback)
        synchronized(lock) {
            if (ready) {
                // 串行等待首次握手。连接中断时允许下一次打开应用重新建立助手。
                Workers.run(Worker.Io) {
                    val ok = startTouch(context)
                    main.post { callback(ok) }
                }
                return
            }
            pending.add(callback)
            promptActivity = activity
            if (state != State.IDLE) return
            state = State.CONNECTING
        }
        Workers.run(Worker.Io) {
            val connected = runCatching { connect(context) }
                .onFailure { Log.w(kAdbTag, "连接本机 ADB 失败", it) }
                .getOrDefault(false)
            if (connected) promote(context) else main.post { prompt(activity) }
        }
    }

    /** 车机固定走本机 5555。预热和应用请求共用一次握手，失败时保留独立打开入口。 */
    private fun connectCar(context: Context, callback: ((Boolean) -> Unit)?) {
        synchronized(lock) {
            if (callback != null) pending.add(callback)
            if (state != State.IDLE) return
            state = State.CONNECTING
        }
        Workers.run(Worker.Io) {
            val ok = startTouch(context)
            main.post { complete(ok) }
        }
    }

    private fun launchCarHelper(context: Context, command: String): Boolean {
        val srv = adb(context)
        for (host in listOf("::1", "127.0.0.1")) {
            if (!canConnect(host, 5555)) continue
            val address = endpoint(host, 5555)
            srv.run(listOf("connect", address), timeoutSeconds = 5)
            val target = waitForDevice(srv, address, 5000) ?: continue
            return L06Shell.launch(srv.openShell(target), command)
        }
        Log.w(kAdbTag, "无法连接车机本机 ADB 5555")
        return false
    }

    private fun shell(command: String, timeoutSeconds: Long = 10): AdbResult? {
        val context = app ?: return null
        val target = serial ?: return null
        if (!ready) return null
        return runCatching { adb(context).run(listOf("-s", target, "shell", command), timeoutSeconds = timeoutSeconds) }
            .onFailure { Log.w(kAdbTag, "执行 shell 命令失败", it) }
            .getOrNull()
    }

    /** 在已连接的本机 ADB 上执行一条 shell 命令；只在 io 线程调用。 */
    fun runShell(context: Context, command: String, timeoutSeconds: Long = 10): Boolean {
        val appContext = context.applicationContext
        if (Build.MODEL == "C518") {
            return runCatching { launchCarHelper(appContext, command) }
                .onFailure { Log.w(kAdbTag, "执行车机 shell 命令失败", it) }
                .getOrDefault(false)
        }
        if (!ready) return false
        return runCatching { shell(command, timeoutSeconds)?.code == 0 }
            .onFailure { Log.w(kAdbTag, "执行 shell 命令失败", it) }
            .getOrDefault(false)
    }

    private fun adb(context: Context): PrivateAdbServer = synchronized(lock) {
        server ?: PrivateAdbServer(context.applicationContext).also { server = it }
    }

    private fun connect(context: Context): Boolean {
        val srv = adb(context)
        for (port in directPorts) {
            for (host in directHosts) {
                if (!canConnect(host, port)) continue
                if (connectAndVerify(srv, endpoint(host, port), 20_000)) return true
            }
        }
        for (port in discover(context, kConnectService, 3000)) {
            if (connectAndVerify(srv, "127.0.0.1:$port", 4000)) return true
        }
        return false
    }

    private fun promote(context: Context) {
        ready = true
        val ok = startTouch(context)
        main.post { complete(ok) }
    }

    private fun prompt(activity: Activity) {
        val canPrompt: Boolean
        synchronized(lock) {
            canPrompt = state == State.CONNECTING
            if (canPrompt) state = State.PROMPT
        }
        if (!canPrompt) return
        if (activity.isFinishing || activity.isDestroyed) {
            complete(false)
            return
        }
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(6))
            hint = "6 位配对码"
        }
        var resolved = false
        val alert = AlertDialog.Builder(activity)
            .setTitle("本机 ADB 授权")
            .setMessage(
                "普通安装需要借 shell 身份在虚拟显示器上启动应用。\n\n" +
                    "无线调试：在系统“无线调试”页点“使用配对码配对设备”，保持该页面打开，把 6 位配对码填到这里。\n\n" +
                    "车机已开启 ADB 5555：请在系统弹窗中允许调试，不需要配对码。"
            )
            .setView(input)
            .setPositiveButton("配对并连接", null)
            .setNegativeButton("稍后", null)
            .create()
        alert.setOnShowListener {
            alert.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = input.text.toString().trim()
                if (!code.matches(Regex("\\d{6}"))) {
                    Toast.makeText(activity, "请输入 6 位配对码", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                resolved = true
                synchronized(lock) { state = State.PAIRING }
                alert.dismiss()
                val context = activity.applicationContext
                Workers.run(Worker.Io) {
                    val ok = runCatching { pairAndConnect(context, code) }
                        .onFailure { Log.w(kAdbTag, "无线调试配对失败", it) }
                        .getOrDefault(false)
                    if (ok) {
                        promote(context)
                    } else {
                        main.post {
                            complete(false)
                            runCatching { Toast.makeText(activity, "配对失败，请确认无线调试配对页仍打开且配对码正确", Toast.LENGTH_LONG).show() }
                        }
                    }
                }
            }
            alert.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                resolved = true
                alert.dismiss()
                complete(false)
            }
        }
        alert.setOnCancelListener {
            if (!resolved) {
                resolved = true
                complete(false)
            }
        }
        alert.setOnDismissListener {
            if (!resolved) {
                resolved = true
                complete(false)
            }
        }
        alert.show()
    }

    private fun complete(ok: Boolean) {
        val callbacks: List<(Boolean) -> Unit>
        synchronized(lock) {
            ready = ok
            state = State.IDLE
            promptActivity = null
            callbacks = pending.toList()
            pending.clear()
        }
        for (callback in callbacks) runCatching { callback(ok) }
    }

    private fun pairAndConnect(context: Context, code: String): Boolean {
        val srv = adb(context)
        val pairingPorts = discover(context, kPairingService, 5000)
        var paired = false
        for (port in pairingPorts) {
            val result = srv.run(listOf("pair", "127.0.0.1:$port"), stdin = code, timeoutSeconds = 25)
            if (result.output.contains("Successfully paired", ignoreCase = true)) {
                paired = true
                break
            }
            Log.w(kAdbTag, "配对失败：${result.output.take(160)}")
        }
        if (!paired) return false
        for (port in discover(context, kConnectService, 4000)) {
            if (connectAndVerify(srv, "127.0.0.1:$port", 8000)) return true
        }
        return false
    }

    private fun connectAndVerify(srv: PrivateAdbServer, address: String, waitMs: Long): Boolean {
        srv.run(listOf("connect", address), timeoutSeconds = 8)
        val target = waitForDevice(srv, address, waitMs) ?: return false
        val result = srv.run(listOf("-s", target, "shell", "id"), timeoutSeconds = 8)
        val uid = result.output
        if (uid.contains("uid=2000") || uid.contains("uid=0")) {
            serial = target
            Log.i(kAdbTag, "本机 ADB 已连接：$target")
            return true
        }
        Log.w(kAdbTag, "ADB 身份校验失败：${result.output.take(120)}")
        return false
    }

    private fun waitForDevice(srv: PrivateAdbServer, address: String, timeoutMs: Long): String? {
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastReconnect = 0L
        while (System.currentTimeMillis() < deadline) {
            val devices = parseDevices(srv.run(listOf("devices"), timeoutSeconds = 5).output)
            val match = devices.firstOrNull { (serial, _) ->
                serial.equals(address, ignoreCase = true)
            }
            if (match != null && match.second == "device") return match.first
            val now = System.currentTimeMillis()
            if (now - lastReconnect > 3000) {
                lastReconnect = now
                srv.run(listOf("connect", address), timeoutSeconds = 5)
            }
            Thread.sleep(400)
        }
        return null
    }

    private fun parseDevices(output: String): List<Pair<String, String>> = output.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("List of devices") && !it.startsWith("*") && !it.startsWith("adb server") }
        .mapNotNull { line ->
            val parts = line.split(Regex("\\s+"))
            if (parts.size >= 2) parts[0] to parts[1] else null
        }.toList()

    private fun discover(context: Context, serviceType: String, timeoutMs: Long): List<Int> {
        val manager = context.getSystemService(NsdManager::class.java) ?: return emptyList()
        val ports = LinkedHashSet<Int>()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                runCatching {
                    manager.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            if (info.port in 1..65535) synchronized(ports) { ports += info.port }
                        }
                    })
                }
            }

            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        runCatching { manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { return emptyList() }
        try {
            Thread.sleep(timeoutMs)
        } finally {
            runCatching { manager.stopServiceDiscovery(listener) }
        }
        return synchronized(ports) { ports.toList() }
    }

    private fun canConnect(host: String, port: Int): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(InetAddress.getByName(host), port), 400)
            true
        }
    }.getOrDefault(false)

    private fun endpoint(host: String, port: Int): String = if (host.contains(':')) "[$host]:$port" else "$host:$port"

    /** 只在 io 线程调用：io 线程串行执行，不会并发启动多个助手。 */
    private fun startTouch(context: Context): Boolean {
        if (ShellTouchClient.ready && CardDisplayProvider.service?.isBinderAlive == true) return true
        val ok = runCatching { startTouchInternal(context) }
            .onFailure { Log.w(kAdbTag, "启动触摸助手失败", it) }
            .getOrDefault(false)
        if (!ok) Log.w(kAdbTag, "触摸助手不可用，保留独立打开入口")
        return ok
    }

    private fun startTouchInternal(context: Context): Boolean {
        val random = SecureRandom()
        val token = ByteArray(32).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val apk = context.applicationInfo.sourceDir.replace("'", "'\\''")
        val command = "CLASSPATH='$apk' DEEPAL_TOUCH_TOKEN='$token' app_process / dev.deepal.desktop.ShellTouch " +
            "--serve $port ${context.applicationInfo.uid} >/dev/null 2>&1 </dev/null &"
        CardDisplayProvider.expect(token)
        return try {
            val launched = if (Build.MODEL == "C518") launchCarHelper(context, command)
                else shell(command, timeoutSeconds = 8)?.code == 0
            val connected = launched && ShellTouchClient.start(port, token) &&
                CardDisplayProvider.service?.isBinderAlive == true
            if (connected) Log.i(kAdbTag, "本机 ADB 已连接，触摸助手握手成功")
            connected
        } finally {
            CardDisplayProvider.expect(null)
        }
    }
}

data class AdbResult(val code: Int, val output: String)

/** 仅在本机回环上运行 adb server / client，使用应用私有目录保存密钥与状态。 */
private class PrivateAdbServer(context: Context) {
    private val app = context.applicationContext
    private val stateDirectory = File(app.filesDir, "adb-state").apply { mkdirs() }
    private val binary = File(app.applicationInfo.nativeLibraryDir, "libadb.so")
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val localPort = ServerSocket(0, 1, loopback).use { it.localPort }
    private var process: Process? = null
    private val lock = Any()

    init {
        require(binary.isFile && binary.canExecute()) { "当前设备没有可运行的本机 ADB 组件" }
    }

    private fun client(arguments: List<String>): Process {
        ensureServer()
        return ProcessBuilder(listOf(binary.absolutePath, "-H", "127.0.0.1", "-P", localPort.toString()) + arguments)
            .directory(stateDirectory)
            .redirectErrorStream(true)
            .apply { configureEnvironment() }
            .start()
    }

    fun openShell(target: String): Process = synchronized(lock) {
        client(listOf("-s", target, "shell", "-T"))
    }

    fun run(arguments: List<String>, stdin: String? = null, timeoutSeconds: Long = 30): AdbResult = synchronized(lock) {
        val process = client(arguments)
        val output = StringBuilder()
        val reader = Thread {
            runCatching {
                BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).useLines { lines ->
                    lines.forEach { line -> synchronized(output) { output.appendLine(line) } }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            process.outputStream.use { stream ->
                if (stdin != null) {
                    stream.write((stdin + "\n").toByteArray(Charsets.UTF_8))
                    stream.flush()
                }
            }
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                reader.join(500)
                return AdbResult(-1, synchronized(output) { output.toString() })
            }
            reader.join(1000)
            return AdbResult(process.exitValue(), synchronized(output) { output.toString() })
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun ensureServer() {
        if (process?.isAlive == true) return
        val started = ProcessBuilder(binary.absolutePath, "-L", "tcp:$localPort", "server", "nodaemon")
            .directory(stateDirectory)
            .redirectErrorStream(true)
            .apply { configureEnvironment() }
            .start()
        process = started
        Thread {
            runCatching { BufferedReader(InputStreamReader(started.inputStream, Charsets.UTF_8)).useLines { lines -> lines.forEach { } } }
        }.apply {
            isDaemon = true
            start()
        }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (System.nanoTime() < deadline) {
            if (!started.isAlive) throw IllegalStateException("本机 ADB 服务无法启动")
            val ready = runCatching {
                Socket(loopback, localPort).use { socket ->
                    socket.soTimeout = 500
                    socket.getOutputStream().write("000chost:version".toByteArray(Charsets.US_ASCII))
                    val response = ByteArray(4)
                    socket.getInputStream().read(response) == 4 && response.contentEquals("OKAY".toByteArray())
                }
            }.getOrDefault(false)
            if (ready) return
            Thread.sleep(50)
        }
        started.destroyForcibly()
        process = null
        throw IllegalStateException("本机 ADB 服务启动超时")
    }

    private fun ProcessBuilder.configureEnvironment() {
        val temporary = File(stateDirectory, "tmp").apply { mkdirs() }
        environment()["HOME"] = stateDirectory.absolutePath
        environment()["ANDROID_USER_HOME"] = stateDirectory.absolutePath
        environment()["TMPDIR"] = temporary.absolutePath
        environment()["ADB_MDNS_OPENSCREEN"] = "1"
        environment()["ADB_MDNS_AUTO_CONNECT"] = "0"
        environment()["ADB_LOCAL_TRANSPORT_MAX_PORT"] = "0"
        environment()["ADB_TRACE"] = ""
    }
}
