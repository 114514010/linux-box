package com.fzyx.linuxbox

import android.content.Context
import java.io.File
import java.util.zip.ZipInputStream

/**
 * 内置 rootfs 的落盘器。
 *
 * 包内形态：assets/bundled/rootfs.zip —— 一个普通的 zip，里面就是**已解压好的目录树**。
 * 另配两份纯文本清单：
 *   assets/bundled/meta.txt   L 路径 链接目标（相对）/ X 路径（需要执行位）
 *   assets/bundled/list.txt   应当出现的实体文件清单，用于装完核对
 *
 * 为什么不用 tar.gz：Android 的 toybox tar 对 pax/符号链接支持不稳，报 code=1。
 * 为什么不用 assets 目录树逐文件拄：aapt 打包后个别 `*.so*` 资源在部分设备上
 * 复制会失败（实测 lib/ld-musl-aarch64.so.1、usr/lib/libz.so.1.4），
 * 改成单个 zip + ZipInputStream 读，稳定且快。
 */
class RootfsBundle(private val context: Context) {

    companion object {
        const val ZIP_ASSET = "bundled/rootfs.zip"
        const val META_ASSET = "bundled/meta.txt"
        const val LIST_ASSET = "bundled/list.txt"

        /** 内置 rootfs 版本；内容变了必须改，已装设备会自动重装。 */
        const val VERSION = "zip-1"
        const val MARKER = ".bundle_version"

        /** aapt/zip 都不保留空目录，这些是 Alpine 里常见但为空的关键目录。 */
        private val REQUIRED_DIRS = listOf(
            "tmp", "run", "dev", "proc", "sys", "root", "home", "mnt", "opt", "srv",
            "var/tmp", "var/log", "var/cache", "usr/local", "etc/profile.d"
        )
    }

    private val failed = ArrayList<String>()

    /** 已装的 rootfs 是否与当前包一致；不一致就重装。 */
    fun needsInstall(targetDir: File): Boolean {
        val installed = runCatching { File(targetDir, MARKER).readText().trim() }.getOrDefault("")
        if (installed != VERSION) return true
        return !File(targetDir, "bin/busybox").isFile
    }

    fun isBundled(): Boolean = runCatching {
        context.assets.open(ZIP_ASSET).close(); true
    }.getOrDefault(false)

    /** 解压 zip → 补空目录 → 重建链接 → 补执行位 → 核对 → 写版本标记。 */
    fun install(targetDir: File, onLog: (String) -> Unit): Int {
        failed.clear()
        targetDir.mkdirs()
        var files = 0

        context.assets.open(ZIP_ASSET).use { raw ->
            ZipInputStream(raw.buffered(64 * 1024)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.replace('\\', '/')
                    if (entry.isDirectory) { zip.closeEntry(); continue }
                    val target = safeTarget(targetDir, name)
                    if (target == null) { zip.closeEntry(); continue } // 防穿越
                    target.parentFile?.mkdirs()
                    runCatching {
                        // 清掉历史残留：同名目录、或指向不存在目标的悬空符号链接，
                        // 都会让 FileOutputStream 直接失败
                        if (java.nio.file.Files.isSymbolicLink(target.toPath())) {
                            java.nio.file.Files.deleteIfExists(target.toPath())
                        }
                        if (target.isDirectory) target.deleteRecursively()
                        target.outputStream().buffered(64 * 1024).use { out -> zip.copyTo(out) }
                    }.onSuccess {
                        files++
                    }.onFailure { e ->
                        failed.add(name + " [" + (e.message ?: e.javaClass.simpleName) + "]")
                    }
                    zip.closeEntry()
                }
            }
        }

        for (d in REQUIRED_DIRS) File(targetDir, d).mkdirs()

        var links = 0
        var linksFailed = 0
        var execs = 0
        for (line in readAssetLines(META_ASSET)) {
            val parts = line.split(' ')
            when (parts.firstOrNull()) {
                "L" -> {
                    if (parts.size < 3) continue
                    val path = File(targetDir, parts[1])
                    val linkTarget = parts.drop(2).joinToString(" ")
                    path.parentFile?.mkdirs()
                    val ok = runCatching {
                        if (path.isDirectory) path.deleteRecursively()
                        java.nio.file.Files.deleteIfExists(path.toPath())
                        android.system.Os.symlink(linkTarget, path.absolutePath)
                    }.isSuccess
                    if (ok) links++ else linksFailed++
                }
                "X" -> {
                    val p = File(targetDir, parts.getOrElse(1) { "" })
                    if (p.isFile) { runCatching { p.setExecutable(true, false) }; execs++ }
                }
            }
        }

        runCatching { File(targetDir, MARKER).writeText(VERSION) }

        if (failed.isNotEmpty()) onLog("解压失败 ${failed.size} 个：" + failed.take(6).joinToString(", "))
        val missing = verify(targetDir)
        if (missing.isNotEmpty()) onLog("缺文件 ${missing.size} 个：" + missing.take(8).joinToString(", "))

        onLog("已释放 $files 个文件、重建 $links 个符号链接" +
            (if (linksFailed > 0) "（$linksFailed 个失败）" else "") + "，补执行位 $execs 个")
        return files
    }

    private fun readAssetLines(asset: String): List<String> =
        runCatching { context.assets.open(asset).bufferedReader().readLines() }.getOrDefault(emptyList())

    private fun verify(targetDir: File): List<String> =
        readAssetLines(LIST_ASSET).filter { it.isNotBlank() && !File(targetDir, it).isFile }

    /** 纯字符串路径归一，拒绝逃逸；不碰文件系统，避免跟随符号链接。 */
    private fun safeTarget(root: File, name: String): File? {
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
}
