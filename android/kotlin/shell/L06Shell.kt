package dev.deepal.desktop.shell

import java.util.concurrent.TimeUnit

/** C518 在每次打开 shell 时都可能要求认证。密码提示没有换行，不能用 readLine。 */
internal object L06Shell {
    private val prompt = Regex("""verify password\s*:""", RegexOption.IGNORE_CASE)
    private val uid = Regex("""__deepal_uid_(\d+)__""")

    // 与深蓝工具箱的 L06DefaultVerification 保持一致，仅在本机 5555 收到提示后使用。
    private const val DEFAULT_VERIFICATION = "adb36987"

    fun launch(process: Process, command: String): Boolean {
        val input = process.inputStream
        val output = process.outputStream
        val buffer = ByteArray(512)
        fun receive(timeoutMs: Long, done: (String) -> Boolean): String {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            val text = StringBuilder()
            while (System.nanoTime() < deadline) {
                if (input.available() == 0) {
                    check(process.isAlive) { "本机 ADB 会话已结束" }
                    Thread.sleep(25)
                    continue
                }
                val count = input.read(buffer)
                check(count > 0 && text.length + count <= 4096) { "本机 ADB 响应异常" }
                text.append(String(buffer, 0, count, Charsets.UTF_8))
                val response = text.toString()
                check(!response.contains("verify failed", ignoreCase = true)) { "车机拒绝了 ADB 验证" }
                if (done(response)) return response
            }
            return text.toString()
        }
        try {
            // 原生 ADB 直接进入 shell。只有实际收到厂商提示时才读取并提交一次配置。
            val greeting = receive(2000, prompt::containsMatchIn)
            if (prompt.containsMatchIn(greeting)) {
                output.write(DEFAULT_VERIFICATION.toByteArray())
                output.write(10)
                output.flush()
                // 让厂商验证进程先读完这一行，避免把下一条命令一起读成密码。
                val response = receive(500, prompt::containsMatchIn)
                check(!prompt.containsMatchIn(response)) { "车机要求重新验证" }
            }
            output.write("echo __deepal_uid_\$(id -u)__\n".toByteArray())
            output.flush()
            val result = receive(5000) { uid.containsMatchIn(it) || prompt.containsMatchIn(it) }
            check(!prompt.containsMatchIn(result) && uid.find(result)?.groupValues?.get(1) in setOf("2000", "0")) {
                "本机 ADB 未取得 shell 身份"
            }
            output.write("$command\nexit\n".toByteArray())
            output.flush()
            return process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0
        } finally {
            if (process.isAlive) process.destroyForcibly()
            input.close()
            output.close()
        }
    }
}
