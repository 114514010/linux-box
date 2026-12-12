package com.fzyx.linuxbox

import android.content.Context
import java.io.File

/**
 * 容器环境管理：私有目录布局、assets 脚本落盘、组件就绪判断。
 *
 * 目录约定（应用私有目录，无需存储权限）：
 *  - filesDir/rootfs    Linux 根文件系统（Alpine aarch64 解压到此）
 *  - filesDir/bin       arm64 预编译组件：proot；后续 Box64 / Wine 放置点
 *  - filesDir/scripts  启动脚本（随 APK assets 拷贝）
 *  - filesDir/wineprefix Wine 前缀目录（阶段三接入点，默认不创建）
 */
class ContainerManager(private val context: Context) {

    val rootfsDir: File = File(context.filesDir, "rootfs")
    val binDir: File = File(context.filesDir, "bin")
    val scriptsDir: File = File(context.filesDir, "scripts")
    val winePrefixDir: File = File(context.filesDir, "wineprefix")

    val prootBinary: File = File(binDir, "proot")
    val containerScript: File = File(scriptsDir, "start-container.sh")

    /** 首次运行把 assets 里的脚本拷贝到私有目录并加可执行权限。 */
    fun prepareAssets() {
        scriptsDir.mkdirs()
        binDir.mkdirs()
        copyAssetIfMissing("scripts/start-container.sh", containerScript)
        runCatching { containerScript.setExecutable(true, false) }
    }

    private fun copyAssetIfMissing(assetPath: String, target: File) {
        if (target.exists()) return
        context.assets.open(assetPath).use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
    }

    /** rootfs 是否已解压到位（存在 /bin/sh 视为就绪；Alpine 用 sh，bash 可选装）。 */
    fun isRootfsReady(): Boolean {
        return File(rootfsDir, "bin/sh").exists()
    }

    /** proot 二进制是否已就位并可执行。 */
    fun isProotReady(): Boolean {
        return prootBinary.exists() && prootBinary.canExecute()
    }

    /** 容器是否可启动：rootfs 与 proot 都就绪。 */
    fun isContainerReady(): Boolean = isRootfsReady() && isProotReady()

    /**
     * 拼接进入容器的启动命令。
     * 阶段二：proot 绑定挂载并 chroot 到 rootfs。
     * 阶段三：进入容器后再由脚本调用 Box64 + Wine 运行指定 Win32 程序。
     */
    fun buildLaunchCommand(): List<String> {
        return listOf(
            prootBinary.absolutePath,
            "-S", rootfsDir.absolutePath,
            "-w", "/root",
            "--bind", "/dev",
            "--bind", "/proc",
            "--bind", "/sys",
            "/bin/sh", "--login"
        )
    }

    fun statusText(): String {
        return buildString {
            append("rootfs: ").append(if (isRootfsReady()) "已就绪" else "未安装")
            append("    proot: ").append(if (isProotReady()) "已就位" else "缺失")
            append("    容器: ").append(if (isContainerReady()) "可启动" else "未就绪")
        }
    }
}
