package com.fzyx.linuxbox

import android.content.Context
import java.io.File

/**
 * 容器环境管理：私有目录布局、内置组件落盘、环境就绪判断。
 *
 * 目录约定：
 *  - nativeLibraryDir/libproot.so  proot 本体（随 APK 打包，位于可执行目录）
 *  - filesDir/rootfs               Alpine 根文件系统（首次运行从 assets 解压）
 *  - filesDir/scripts              启动脚本（随 APK assets 拷贝）
 *  - filesDir/wineprefix           Wine 前缀目录（阶段三接入点，默认不创建）
 */
class ContainerManager(private val context: Context) {

    val rootfsDir: File = File(context.filesDir, "rootfs")
    val scriptsDir: File = File(context.filesDir, "scripts")
    val winePrefixDir: File = File(context.filesDir, "wineprefix")

    /**
     * 内置 rootfs 归档（assets 内，离线可用）。
     * 注意：扩展名不能是 .gz/.tgz——aapt 会在打包时自动 gunzip 并改名，
     * 故用 .pkg 保持 gzip 原样。
     */
    val bundledRootfs = "bundled/rootfs.pkg"

    /**
     * proot 放在 nativeLibraryDir：这个目录系统挂载为可执行，
     * 不受 Android 10+ 对应用私有目录的执行限制（W^X）影响。
     */
    val prootBinary: File = File(context.applicationInfo.nativeLibraryDir, "libproot.so")

    val containerScript: File = File(scriptsDir, "start-container.sh")

    fun prepareAssets() {
        scriptsDir.mkdirs()
        copyAssetIfMissing("scripts/start-container.sh", containerScript)
        copyAssetIfMissing("scripts/install-box64-wine.sh", File(scriptsDir, "install-box64-wine.sh"))
        runCatching { containerScript.setExecutable(true, false) }
    }

    private fun copyAssetIfMissing(assetPath: String, target: File) {
        if (target.exists()) return
        context.assets.open(assetPath).use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
    }

    /** 内置 rootfs 归档是否随包提供。 */
    fun hasBundledRootfs(): Boolean {
        return runCatching {
            context.assets.open(bundledRootfs).close()
            true
        }.getOrDefault(false)
    }

    /** rootfs 是否已解压到位（Alpine 用 sh）。 */
    fun isRootfsReady(): Boolean = File(rootfsDir, "bin/sh").exists()

    /** proot 本体是否随包存在。 */
    fun isProotReady(): Boolean = prootBinary.exists() && prootBinary.length() > 0

    fun isContainerReady(): Boolean = isRootfsReady() && isProotReady()

    /**
     * 容器启动命令。proot 绑定 /dev、/proc、/sys 后切进 rootfs。
     * 阶段三：进容器后由脚本调用 Box64 + Wine 运行 Win32 程序。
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
            append("    proot: ").append(if (isProotReady()) "已内置" else "缺失")
            append("    容器: ").append(if (isContainerReady()) "可启动" else "未就绪")
        }
    }
}
