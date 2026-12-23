package dev.deepal.desktop
import dev.deepal.desktop.shell.L06Shell

import java.io.File

/** 使用子进程模拟 ADB 管道，覆盖无换行、拆包、拒绝认证和普通 shell。 */
fun main(args: Array<String>) {
    if (args.isNotEmpty()) {
        val mode = args.single()
        if (mode != "plain") {
            print("please input verify pass")
            System.out.flush()
            Thread.sleep(80)
            print("word: ")
            System.out.flush()
            check(readln().isNotBlank())
            if (mode == "reject" || mode == "reprompt") {
                if (mode == "reject") println("verify failed!")
                print("verify password: ")
                System.out.flush()
                check(readlnOrNull() == null)
                return
            }
        }
        check(readln() == "echo __deepal_uid_\$(id -u)__")
        val uid = if (mode == "app") 10123 else 2000
        println("__deepal_uid_${uid}__")
        if (mode == "app") {
            check(readlnOrNull() == null)
            return
        }
        check(readln() == "run-helper")
        check(readln() == "exit")
        return
    }

    fun run(mode: String) = runCatching {
        val process = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/java").path,
            "-cp", System.getProperty("java.class.path"), "dev.deepal.desktop.L06ShellTestKt", mode
        ).start()
        L06Shell.launch(process, "run-helper")
    }
    check(run("reprompt").exceptionOrNull()?.message == "车机要求重新验证")
    check(run("ok").getOrThrow())
    check(run("plain").getOrThrow())
    check(run("app").exceptionOrNull()?.message == "本机 ADB 未取得 shell 身份")
    check(run("reject").exceptionOrNull()?.message == "车机拒绝了 ADB 验证")
    println("L06ShellTest passed")
}
