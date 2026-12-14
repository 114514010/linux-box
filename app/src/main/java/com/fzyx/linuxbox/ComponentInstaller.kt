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
 */
class ComponentInstaller(
    private val context: Context,
    private val manager: ContainerManager
) {

    // 仅在缺少内置 rootfs 时使用的兜底下载源
    private val rootfsUrl =
        "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64/alpine-minirootfs-3.25.0-aarch64.tar.gz"

    fun ensureComponents(onLog: (String) -> Unit, onDone: (Boolean, String) -> Unit) {
        Thread {
            try {
                if (!manager.isProotReady()) {
                    // proot 位于只读的 nativeLibraryDir，只能随包提供，不能运行时补写
                    throw IllegalStateException("内置 proot 缺失：请使用内置离线版 APK")
                }
                onLog("proot 已内置，跳过")

                if (!manager.isRootfsReady()) {
                    if (manager.hasBundledRootfs()) {
                        onLog("从内置资源解压 rootfs…")
                        val tgz = File(context.cacheDir, "rootfs.pkg")
                        copyAsset(manager.bundledRootfs, tgz)
                        checkGzipMagic(tgz)
                        extractRootfs(tgz)
                        tgz.delete()
                    } else {
                        onLog("内置资源缺失，改为联网下载 rootfs…")
                        val tgz = File(context.cacheDir, "rootfs.pkg")
                        downloadBinary(rootfsUrl, tgz, executable = false)
                        checkGzipMagic(tgz)
                        extractRootfs(tgz)
                        tgz.delete()
                    }
                } else {
                    onLog("rootfs 已就位，跳过")
                }

                val ok = manager.isContainerReady()
                onDone(ok, if (ok) "环境就绪，可启动容器" else "环境仍未就绪")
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

    private fun downloadBinary(url: String, target: File, executable: Boolean) {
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
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) throw IllegalStateException("落地文件失败")
        if (executable) target.setExecutable(true, false)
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

    private fun extractRootfs(tgz: File) {
        manager.rootfsDir.mkdirs()
        val pb = ProcessBuilder(
            "/system/bin/tar", "-xzf", tgz.absolutePath,
            "-C", manager.rootfsDir.absolutePath
        )
        val code = pb.start().waitFor()
        if (code != 0) throw IllegalStateException("rootfs 解压失败 code=$code")
    }
}
