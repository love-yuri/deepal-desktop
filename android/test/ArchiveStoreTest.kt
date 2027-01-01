package dev.deepal.desktop

import dev.deepal.desktop.amap.ArchiveStore
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 参数为合并包、原始输入归档。使用小堆测试流式恢复与损坏保护。 */
fun main(args: Array<String>) {
    val packed = File(args[0])
    val original = File(args[1])
    val dir = Files.createTempDirectory("amap-storage-test").toFile()
    val output = File(dir, "archive.apk")
    fun digest(file: File): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256")
        val block = ByteArray(64 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val count = input.read(block)
                if (count < 0) break
                hash.update(block, 0, count)
            }
        }
        return hash.digest()
    }
    val expected = digest(original)
    fun verify() = check(digest(output).contentEquals(expected))
    try {
        ArchiveStore.extract(packed, output)
        verify()
        val stamp = output.lastModified()
        ArchiveStore.extract(packed, output)
        check(stamp == output.lastModified())
        // 模拟旧版没有缓存标记，且文件与正确输入等长。
        File(dir, "archive.apk.sha256").delete()
        java.io.RandomAccessFile(output, "rw").use { file ->
            file.writeInt(0)
        }
        ArchiveStore.extract(packed, output)
        verify()
        val broken = File(dir, "invalid.zip")
        for (count in listOf(0, Int.MIN_VALUE, 8, -4, 4)) {
            ZipOutputStream(broken.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("assets/origin/archive.dpa"))
                val data = java.io.DataOutputStream(zip)
                data.writeInt(0x44504131)
                data.writeInt(4)
                data.write(ByteArray(32))
                data.writeInt(count)
                data.writeInt(Int.MAX_VALUE)
                zip.closeEntry()
            }
            check(runCatching { ArchiveStore.extract(broken, output) }.isFailure)
            check(!File(dir, "archive.apk.tmp").exists())
            check(output.length() == original.length())
        }
        verify()
        println("归档恢复、缓存、同长度损坏修复与越界保护测试通过")
    } finally {
        dir.deleteRecursively()
    }
}
