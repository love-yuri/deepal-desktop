package dev.deepal.desktop.amap

import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.zip.ZipFile

/** 归档复用安装包中的压缩流，不在堆内解压 dex、so 或地图包。 */
internal object ArchiveStore {
    private const val kIndex = "assets/origin/archive.dpa"
    private const val kMagic = 0x44504131 // DPA1
    private const val kChunk = 128 * 1024

    /** 多进程冷启动只写一份。升级时按源文件摘要复用，旧版留下的无标记文件先校验再接管。 */
    @Synchronized
    fun extract(apk: File, target: File) {
        val parent = checkNotNull(target.parentFile)
        check(parent.isDirectory || parent.mkdirs() || parent.isDirectory)
        RandomAccessFile(File(parent, target.name + ".lock"), "rw").use { lock ->
            lock.channel.lock().use {
                ZipFile(apk).use { zip ->
                    val entry = checkNotNull(zip.getEntry(kIndex)) { "归档索引缺失" }
                    DataInputStream(zip.getInputStream(entry).buffered()).use { input ->
                        check(input.readInt() == kMagic) { "归档索引版本错误" }
                        val length = input.readInt()
                        check(length > 0)
                        val expected = ByteArray(32).also { input.readFully(it) }
                        val stamp = File(parent, target.name + ".sha256")
                        if (target.length() == length.toLong()) {
                            if (stamp.length() == 32L && stamp.lastModified() == target.lastModified() &&
                                stamp.readBytes().contentEquals(expected)) return
                            if (matches(target, expected)) {
                                mark(stamp, target, expected)
                                return
                            }
                        }
                        val temp = File(parent, target.name + ".tmp")
                        try {
                            restore(input, apk, temp, length, expected)
                            stamp.delete()
                            Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE)
                            mark(stamp, target, expected)
                        } finally {
                            temp.delete()
                        }
                    }
                }
            }
        }
    }

    private fun mark(stamp: File, target: File, digest: ByteArray) {
        stamp.writeBytes(digest)
        stamp.setLastModified(target.lastModified())
    }

    private fun matches(file: File, expected: ByteArray): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(kChunk)
        file.inputStream().use { input ->
            while (true) {
                val size = input.read(bytes)
                if (size < 0) break
                digest.update(bytes, 0, size)
            }
        }
        return digest.digest().contentEquals(expected)
    }

    private fun restore(input: DataInputStream, apk: File, temp: File, length: Int, expected: ByteArray) {
        val digest = MessageDigest.getInstance("SHA-256")
        val bytes = ByteArray(kChunk)
        RandomAccessFile(apk, "r").use { source ->
            val limit = source.length()
            temp.outputStream().buffered(kChunk).use { output ->
                var remaining = length
                while (remaining > 0) {
                    val count = input.readInt()
                    check(count != 0 && count in -remaining..remaining) { "归档长度越界" }
                    if (count < 0) {
                        val start = input.readInt().toLong()
                        check(start >= 0 && start - count <= limit) { "归档位置越界" }
                        source.seek(start)
                    }
                    var left = kotlin.math.abs(count)
                    remaining -= left
                    while (left > 0) {
                        val size = minOf(left, bytes.size)
                        if (count < 0) source.readFully(bytes, 0, size) else input.readFully(bytes, 0, size)
                        digest.update(bytes, 0, size)
                        output.write(bytes, 0, size)
                        left -= size
                    }
                }
            }
        }
        check(input.read() == -1 && digest.digest().contentEquals(expected)) { "归档完整性校验失败" }
    }
}
