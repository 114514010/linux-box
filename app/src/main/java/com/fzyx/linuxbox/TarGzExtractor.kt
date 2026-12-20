package com.fzyx.linuxbox

import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * 纯 Java 实现的 tar.gz 解包器。
 *
 * 为什么不直接调 `/system/bin/tar`：Android 的 toybox tar 在不同 ROM/版本上
 * 对 gzip、pax 扩展头、符号链接的支持不一致，常见报错 `tar: ... code=1`。
 * 纯 Java 解包不依赖系统工具，也不受 selinux / noexec 影响。
 *
 * 支持：普通文件、目录、符号链接、硬链接、GNU longname（L）、pax 路径（x）。
 * 支持：UTStar / GNU 头、以 './' 或 '/' 开头的路径、7 位八进制与 base-256 尺寸。
 *
 * 审计 L-5：路径穿越防护（resolveInside 纯字符串运算，不跟随符号链接）
 * 加解压总量上限（压缩炸弹闸门）。
 */
object TarGzExtractor {

    private const val BLOCK = 512

    private var symlinkFailed = 0

    /** 解压后总量上限：Alpine minirootfs 约 9 MB，留 64 倍余量。 */
    private const val MAX_UNPACKED_BYTES = 512L * 1024 * 1024

    fun extract(gzFile: File, destDir: File, onEntry: ((String) -> Unit)? = null) {
        symlinkFailed = 0
        // 压缩炸弹闸门：归档头声明的解压总量超过这个值就整体放弃
        var declaredBytes = 0L
        destDir.mkdirs()
        val root = destDir.absoluteFile
        GZIPInputStream(gzFile.inputStream().buffered(64 * 1024), 64 * 1024).use { gz ->
            var longName: String? = null
            var paxPath: String? = null
            val header = ByteArray(BLOCK)
            while (true) {
                if (!readFully(gz, header)) break
                if (header.all { it == 0.toByte() }) break // 归档结束块

                val rawName = cstr(header, 0, 100)
                val sizeField = bytes(header, 124, 12)
                val type = header[156].toInt().toChar()
                val linkName = cstr(header, 157, 100)
                val modeField = cstr(header, 100, 8)
                val prefix = cstr(header, 345, 155).ifEmpty { "" }
                val size = parseSize(sizeField)
                declaredBytes += size
                if (declaredBytes > MAX_UNPACKED_BYTES) {
                    throw IllegalStateException(
                        "归档解压总量超过上限（${declaredBytes / 1048576} MB > ${MAX_UNPACKED_BYTES / 1048576} MB），疑似压缩炸弹"
                    )
                }

                // 扩展头：只解析需要的元数据，本身不落地
                when (type) {
                    'L' -> { // GNU longname：正文就是长文件名
                        longName = readBody(gz, size)?.toString(Charsets.UTF_8)?.trimEnd('\u0000', '\n')
                        continue
                    }
                    'x', 'X' -> { // pax 扩展头
                        val body = readBody(gz, size)?.toString(Charsets.UTF_8) ?: ""
                        paxPath = parsePaxPath(body) ?: paxPath
                        continue
                    }
                    'K', 'g' -> { // longlink / global header：读掉正文即可
                        readBody(gz, size)
                        continue
                    }
                }

                var name = longName ?: paxPath ?: if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
                longName = null
                paxPath = null
                name = name.trimStart('.', '/')
                if (name.isEmpty()) {
                    skipBody(gz, size)
                    continue
                }

                val target = resolveInside(root, name)
                if (target == null) {
                    skipBody(gz, size) // 防目录穿越
                    continue
                }

                when (type) {
                    '5' -> {
                        target.mkdirs()
                        applyMode(target, modeField)
                        onEntry?.invoke("d $name")
                    }
                    '2' -> { // 符号链接
                        target.parentFile?.mkdirs()
                        runCatching {
                            java.nio.file.Files.deleteIfExists(target.toPath())
                            android.system.Os.symlink(linkName, target.absolutePath)
                        }.onFailure { symlinkFailed++ }
                        onEntry?.invoke("l $name -> $linkName")
                    }
                    '1' -> { // 硬链接
                        target.parentFile?.mkdirs()
                        runCatching {
                            val src = resolveInside(root, linkName) ?: return@runCatching
                            if (src.exists()) {
                                if (target.exists()) target.delete()
                                java.nio.file.Files.createLink(target.toPath(), src.toPath())
                            }
                        }
                        onEntry?.invoke("h $name")
                    }
                    '3', '4', '6' -> { // 字符/块设备、FIFO：容器里用不到，跳过
                        skipBody(gz, size)
                        onEntry?.invoke("- $name (跳过)")
                    }
                    else -> { // 普通文件（'0' 或 '\u0000'）
                        target.parentFile?.mkdirs()
                        target.outputStream().buffered(64 * 1024).use { out ->
                            copyExact(gz, out, size)
                        }
                        applyMode(target, modeField)
                        onEntry?.invoke("f $name")
                    }
                }
                alignToBlock(gz, size)
            }
        }
    }

    /**
     * 把归档里的相对路径解析成 root 下的绝对路径，**纯字符串运算**。
     * 不能用 File.canonicalFile：它会跟随已存在的符号链接，
     * rootfs 里大量 `bin/sh -> /bin/busybox` 这类链接会直接导致 ELOOP。
     * 返回 null 表示越界（含 .. 逃逸）或空路径。
     */
    private fun resolveInside(root: File, name: String): File? {
        val stack = ArrayList<String>()
        for (part in name.split('/')) {
            when (part) {
                "", "." -> {}
                ".." -> { if (stack.isEmpty()) return null else stack.removeAt(stack.size - 1) }
                else -> stack.add(part)
            }
        }
        if (stack.isEmpty()) return null
        return File(root, stack.joinToString("/"))
    }

    /** 上一轮解包中创建失败的符号链接数量（有些 ROM 对 symlink 有限制）。 */
    fun lastSymlinkFailures(): Int = symlinkFailed

    /** 只统计解包了多少条，便于日志。 */
    fun countEntries(gzFile: File): Int {
        var n = 0
        GZIPInputStream(gzFile.inputStream().buffered(64 * 1024)).use { gz ->
            val header = ByteArray(BLOCK)
            while (readFully(gz, header) && !header.all { it == 0.toByte() }) {
                val size = parseSize(bytes(header, 124, 12))
                skipExact(gz, size)
                n++
            }
        }
        return n
    }

    private fun readBody(input: InputStream, size: Long): ByteArray? {
        if (size <= 0 || size > 4L * 1024 * 1024) {
            skipExact(input, size)
            return null
        }
        val buf = ByteArray(size.toInt())
        if (!readFully(input, buf)) return null
        alignToBlock(input, size)
        return buf
    }

    /** pax 正文形如 "28 path=xxx/yyy\n"，逐条取 path。 */
    private fun parsePaxPath(body: String): String? {
        var idx = 0
        while (idx < body.length) {
            val space = body.indexOf(' ', idx)
            if (space < 0) break
            val len = body.substring(idx, space).trim().toIntOrNull() ?: break
            if (len <= 0) break
            val record = body.substring(idx, minOf(idx + len, body.length))
            val kv = record.substringAfter(' ', "")
            if (kv.startsWith("path=")) return kv.removePrefix("path=").trimEnd('\n')
            idx += len
        }
        return null
    }

    private fun applyMode(file: File, modeField: String) {
        val mode = modeField.trim().toIntOrNull(8) ?: return
        val exec = (mode and 0b001_000_000) != 0 || (mode and 0b000_001_000) != 0 || (mode and 0b000_000_001) != 0
        runCatching {
            if (exec) file.setExecutable(true, false)
            file.setReadable(true, false)
        }
    }

    private fun parseSize(field: ByteArray): Long {
        // base-256 编码：首字节最高位为 1
        if (field.isNotEmpty() && (field[0].toInt() and 0x80) != 0) {
            var v = (field[0].toInt() and 0x7f).toLong()
            for (i in 1 until field.size) v = (v shl 8) or (field[i].toLong() and 0xff)
            return v
        }
        val s = String(field, Charsets.US_ASCII).trim { it == ' ' || it == '\u0000' }
        return s.toLongOrNull(8) ?: 0L
    }

    private fun bytes(b: ByteArray, off: Int, len: Int): ByteArray =
        b.copyOfRange(off, minOf(off + len, b.size))

    private fun cstr(b: ByteArray, off: Int, len: Int): String {
        val end = (off until minOf(off + len, b.size)).firstOrNull { b[it] == 0.toByte() } ?: minOf(off + len, b.size)
        return String(b, off, end - off, Charsets.UTF_8)
    }

    private fun readFully(input: InputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) return false
            off += n
        }
        return true
    }

    private fun copyExact(input: InputStream, out: java.io.OutputStream, size: Long) {
        var left = size
        val buf = ByteArray(64 * 1024)
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) throw IllegalStateException("归档意外结束（还差 $left 字节）")
            out.write(buf, 0, n)
            left -= n
        }
    }

    private fun skipExact(input: InputStream, size: Long) {
        var left = size
        val buf = ByteArray(16 * 1024)
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) return
            left -= n
        }
    }

    private fun skipBody(input: InputStream, size: Long) {
        skipExact(input, size)
        alignToBlock(input, size)
    }

    private fun alignToBlock(input: InputStream, size: Long) {
        val pad = (BLOCK - (size % BLOCK)) % BLOCK
        if (pad > 0) skipExact(input, pad)
    }
}
