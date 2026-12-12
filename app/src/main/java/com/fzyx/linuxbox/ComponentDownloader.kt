package com.fzyx.linuxbox

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 阶段二组件下载器：首次运行从外部公开直连源拉取 arm64 proot 与 Alpine aarch64 rootfs，
 * 解压到应用私有目录。组件不打进 APK、不进仓库，保持包体小巧。
 *
 * 输入源（见仓库 components/MANIFEST.md）：
 *  - proot  : selkies-project/proot-next Release 裸二进制 proot-aarch64（静态链接）
 *  - rootfs : Alpine 官方 CDN aarch64 minirootfs
 *
 * 注意：均为 aarch64 构建；x86_64 模拟器或其它 ABI 不可用。真机兼容性需实机验证。
 */
class ComponentDownloader(
    private val context: Context,
    private val manager: ContainerManager
) {

    private val prootUrl =
        "https://github.com/selkies-project/proot-next/releases/latest/download/proot-aarch64"
    private val rootfsUrl =
        "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64/alpine-minirootfs-3.25.0-aarch64.tar.gz"

    /** 后台执行：缺什么下什么；日志与结果回调回主线程由 UI 侧分发。 */
    fun ensureComponents(onLog: (String) -> Unit, onDone: (Boolean, String) -> Unit) {
        Thread {
            try {
                if (!manager.isProotReady()) {
                    onLog("下载 proot (arm64)…")
                    downloadBinary(prootUrl, File(manager.binDir, "proot"), executable = true)
                    onLog("proot 就位")
                } else {
                    onLog("proot 已就位，跳过")
                }

                if (!manager.isRootfsReady()) {
                    onLog("下载 Alpine rootfs (aarch64)…")
                    val tgz = File(context.cacheDir, "alpine-rootfs.tar.gz")
                    downloadBinary(rootfsUrl, tgz, executable = false)
                    onLog("校验 rootfs 格式…")
                    checkGzipMagic(tgz)
                    onLog("解压 rootfs…")
                    extractRootfs(tgz)
                    if (tgz.exists()) tgz.delete()
                } else {
                    onLog("rootfs 已就位，跳过")
                }

                val ok = manager.isContainerReady()
                onDone(ok, if (ok) "组件就绪，可启动容器" else "组件仍未就绪")
            } catch (e: Exception) {
                onDone(false, "组件安装失败: ${e.message ?: "未知错误"}")
            }
        }.start()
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

    /** 校验 ELF 魔数 7f 45 4c 46（.ELF），防止下到错误页面。 */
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
