package com.fzyx.linuxbox

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 阶段二组件下载器：首次运行从公开 GitHub Release 拉取 arm64 proot 与 Alpine aarch64 rootfs，
 * 解压到应用私有目录。组件不打进 APK，保持包体小巧。
 *
 * 注意：proot / rootfs 均为 arm64(aarch64) 构建；x86_64 模拟器或其它 ABI 不可用。
 */
class ComponentDownloader(
    private val context: Context,
    private val manager: ContainerManager
) {

    // 组件托管在本仓库公开 GitHub Release；上传对应资产后直链即生效
    private val prootUrl =
        "https://github.com/114514010/linux-box/releases/download/v0.1/proot-arm64"
    private val rootfsUrl =
        "https://github.com/114514010/linux-box/releases/download/v0.1/alpine-minirootfs-3.25.0-aarch64.tar.gz"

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
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) throw IllegalStateException("落地文件失败")
        if (executable) target.setExecutable(true, false)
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
