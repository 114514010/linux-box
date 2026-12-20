package com.fzyx.linuxbox

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 组件安装器：**优先使用 APK 内置的 rootfs**，完全离线，不需要联网。
 *
 * 内置资源：
 *  - rootfs：assets/bundled/rootfs.pkg（Alpine aarch64 minirootfs，gzip 原样）
 *  - proot ：jniLibs/arm64-v8a/libproot.so（随包进入 nativeLibraryDir，无需释放）
 *
 * 兜底：若内置 rootfs 缺失（例如源码裁剪版构建），才回落到外部直连下载。
 *
 * 审计 L-2 / L-10：与已删除的 ComponentDownloader 合并为单一实现，
 * 且所有下载路径都强制 sha256 校验（不再只验魔数）。
 */
class ComponentInstaller(
    private val context: Context,
    private val manager: ContainerManager
) {

    private val bundle = RootfsBundle(context)

    // 仅在缺少内置 rootfs 时使用的兜底下载源。
    // 钉死版本目录（不再用 latest-stable），并绑定 sha256，避免上游换包后悄悄换内容。
    private val rootfsUrl =
        "https://dl-cdn.alpinelinux.org/alpine/v3.25/releases/aarch64/alpine-minirootfs-3.25.0-aarch64.tar.gz"

    companion object {
        /** 与 components/MANIFEST.md 第 2 节一致。 */
        private const val ROOTFS_SHA256 =
            "d5b86450b26f7c28fd3a9384615e5b7054d1fb16addcabd8444478598dfb7672"
    }

    fun ensureComponents(onLog: (String) -> Unit, onDone: (Boolean, String) -> Unit) {
        Thread {
            try {
                if (!manager.isProotReady()) {
                    // proot 位于只读的 nativeLibraryDir，只能随包提供，不能运行时补写
                    throw IllegalStateException(
                        "内置 proot 未释放。\n" + manager.nativeLibDump()
                    )
                }
                onLog("proot 已内置，跳过")

                if (bundle.needsInstall(manager.rootfsDir)) {
                    if (bundle.isBundled()) {
                        onLog("释放内置 rootfs（已预解压，直接拄文件）…")
                        bundle.install(manager.rootfsDir, onLog)
                    } else if (manager.hasBundledRootfs()) {
                        onLog("从内置资源解压 rootfs…")
                        val tgz = File(context.cacheDir, "rootfs.pkg")
                        copyAsset(manager.bundledRootfs, tgz)
                        checkGzipMagic(tgz)
                        extractRootfs(tgz, onLog)
                        tgz.delete()
                    } else {
                        onLog("内置资源缺失，改为联网下载 rootfs…")
                        val tgz = File(context.cacheDir, "rootfs.pkg")
                        downloadBinary(rootfsUrl, tgz, executable = false, expectSha256 = ROOTFS_SHA256)
                        extractRootfs(tgz, onLog)
                        tgz.delete()
                    }
                } else {
                    onLog("rootfs 已就位，跳过")
                }

                val ok = manager.isContainerReady()
                if (ok) {
                    onDone(true, "环境就绪，可启动容器")
                } else {
                    onLog(manager.rootfsDiagnostic())
                    onDone(false, "环境仍未就绪（诊断见上）")
                }
            } catch (e: Exception) {
                onDone(false, "安装失败: ${e.message ?: "未知错误"}")
            }
        }.start()
    }

    private fun copyAsset(assetPath: String, target: File) {
        target.parentFile?.mkdirs()
        context.assets.open(assetPath).use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
    }

    private fun downloadBinary(
        url: String,
        target: File,
        executable: Boolean,
        expectSha256: String? = null
    ) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 30000
            instanceFollowRedirects = true
        }
        try {
            conn.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        output.write(buf, 0, read)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        if (tmp.length() == 0L) throw IllegalStateException("下载内容为空")
        if (executable) checkElfMagic(tmp)
        if (expectSha256 != null) {
            val got = sha256(tmp)
            if (!got.equals(expectSha256, ignoreCase = true)) {
                tmp.delete()
                throw IllegalStateException("组件校验失败：sha256=$got，期望 $expectSha256")
            }
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) throw IllegalStateException("落地文件失败")
        if (executable) target.setExecutable(true, false)
    }

    /** 流式计算 sha256，避免把几十 MB 全读进内存。 */
    private fun sha256(file: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { ins ->
            val buf = ByteArray(64 * 1024)
            var n: Int
            while (ins.read(buf).also { n = it } != -1) md.update(buf, 0, n)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** 校验 ELF 魔数 7f 45 4c 46。 */
    private fun checkElfMagic(file: File) {
        file.inputStream().use { input ->
            val head = ByteArray(4)
            if (input.read(head) != 4 ||
                head[0] != 0x7f.toByte() || head[1] != 'E'.code.toByte() ||
                head[2] != 'L'.code.toByte() || head[3] != 'F'.code.toByte()
            ) {
                throw IllegalStateException("proot 不是合法 ELF 可执行文件")
            }
        }
    }

    /** 校验 gzip 魔数 1f 8b。 */
    private fun checkGzipMagic(file: File) {
        file.inputStream().use { input ->
            val head = ByteArray(2)
            if (input.read(head) != 2 || head[0] != 0x1f.toByte() || head[1] != 0x8b.toByte()) {
                throw IllegalStateException("rootfs 不是合法 gzip 压缩包")
            }
        }
    }

    private fun extractRootfs(tgz: File, onLog: (String) -> Unit) {
        manager.rootfsDir.mkdirs()
        // 优先用内置纯 Java 解包器：不依赖系统 tar，避免 toybox 在部分 ROM 上返回 code=1
        try {
            var n = 0
            TarGzExtractor.extract(tgz, manager.rootfsDir) { n++ }
            val bad = TarGzExtractor.lastSymlinkFailures()
            onLog(if (bad == 0) "已解包 $n 个归档条目" else "已解包 $n 个归档条目（$bad 个符号链接创建失败）")
            if (manager.isRootfsReady()) return
            onLog("解包完成但未见 bin/sh，回退系统 tar 重试")
        } catch (e: Exception) {
            onLog("内置解包器失败（${e.message}），回退系统 tar")
        }
        // 审计 L-13：旧 ROM 可能没有 toybox tar，先判断再给可读提示，不直接抛 code=127
        val tarBin = File("/system/bin/tar")
        if (!tarBin.exists()) {
            throw IllegalStateException(
                "内置解包器失败，且本机没有 /system/bin/tar（部分旧 ROM 缺失）。\n" +
                    "请在设备上安装 busybox 或换用完整 ROM 后重试。"
            )
        }
        val pb = ProcessBuilder(
            tarBin.absolutePath, "-xzf", tgz.absolutePath,
            "-C", manager.rootfsDir.absolutePath
        )
        val proc = try {
            pb.start()
        } catch (e: Exception) {
            throw IllegalStateException("无法执行 /system/bin/tar（code=127）：${e.message}")
        }
        val err = proc.errorStream.bufferedReader().readText().trim()
        val code = proc.waitFor()
        if (code != 0) {
            throw IllegalStateException("rootfs 解压失败 code=$code ${err.take(300)}")
        }
    }
}
