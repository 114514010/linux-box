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
     * 前提是 AndroidManifest 里 android:extractNativeLibs="true"，
     * 否则 APK 里的 lib 只是 Stored 直读，不会释放到这个目录。
     */
    val nativeLibDir: File = File(context.applicationInfo.nativeLibraryDir)

    /** 引擎 A：proot-me 5.3.0 静态版（经典 C 实现，参数 -r/-0）。 */
    val prootBinary: File = File(nativeLibDir, "libproot.so")

    /** 引擎 B：proot-next 0.3.11（Rust 实现，参数 -S），作为兜底。 */
    val prootNextBinary: File = File(nativeLibDir, "libprootx.so")

    /** nativeLibraryDir 里实际有什么，用于排障。 */
    fun nativeLibDump(): String {
        val names = runCatching {
            nativeLibDir.list()?.sorted()?.joinToString(", ")
        }.getOrNull()
        return "nativeLibraryDir=$nativeLibDir\n目录内容：${names ?: "（无法读取）"}"
    }

    val containerScript: File = File(scriptsDir, "start-container.sh")

    fun prepareAssets() {
        scriptsDir.mkdirs()
        copyAssetIfChanged("scripts/start-container.sh", containerScript)
        copyAssetIfChanged("scripts/install-box64-wine.sh", File(scriptsDir, "install-box64-wine.sh"))
        runCatching { containerScript.setExecutable(true, false) }
    }

    /**
     * 把资产脚本同步到 [target]。
     *
     * 审计 L-12：原实现是「存在即跳过」+ 非原子写，两个后果——
     * 中途被杀留下半截脚本且永远不再修；APK 升级后脚本改了也不会生效。
     * 现在先整段读进内存、与目标逐字节比对，不同才写；
     * 写入一律先落 .tmp 再 rename，rename 失败则覆盖兜底。
     */
    private fun copyAssetIfChanged(assetPath: String, target: File) {
        val bytes = runCatching {
            context.assets.open(assetPath).use { it.readBytes() }
        }.getOrNull() ?: return

        if (target.isFile && target.length() == bytes.size.toLong()) {
            val same = runCatching { target.readBytes().contentEquals(bytes) }.getOrDefault(false)
            if (same) return
        }

        val tmp = File(target.parentFile, target.name + ".tmp")
        runCatching {
            tmp.outputStream().use { it.write(bytes) }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }.onFailure { tmp.delete() }
    }

    /** 内置 rootfs 归档是否随包提供。 */
    fun hasBundledRootfs(): Boolean {
        return runCatching {
            context.assets.open(bundledRootfs).close()
            true
        }.getOrDefault(false)
    }

    /**
     * rootfs 是否已就位。
     * 注意：不能只判断 bin/sh.exists()——它是**绝对路径符号链接** `-> /bin/busybox`，
     * 在 Android 命名空间里 /bin/busybox 不存在，exists() 会返回 false（假阴性）。
     * 所以用 busybox 实体 + sh 链接（不跟随）两条一起判断。
     */
    fun isRootfsReady(): Boolean {
        val busybox = File(rootfsDir, "bin/busybox")
        val sh = File(rootfsDir, "bin/sh")
        val shPresent = sh.exists() || runCatching {
            java.nio.file.Files.isSymbolicLink(sh.toPath())
        }.getOrDefault(false)
        return busybox.isFile && shPresent
    }

    /** 就绪诊断：逐项列出关键路径是否到位，便于真机排障。 */
    fun rootfsDiagnostic(): String {
        val items = listOf(
            "bin/busybox", "bin/sh", "etc/passwd", "etc/alpine-release",
            "lib/ld-musl-aarch64.so.1", "usr/bin/env"
        )
        val sb = StringBuilder("rootfs=$rootfsDir\n")
        for (it in items) {
            val f = File(rootfsDir, it)
            val link = runCatching { java.nio.file.Files.isSymbolicLink(f.toPath()) }.getOrDefault(false)
            sb.append("  ").append(it).append(": ")
                .append(
                    when {
                        link -> "链接(" + runCatching { java.nio.file.Files.readSymbolicLink(f.toPath()).toString() }
                            .getOrDefault("?") + ")"
                        f.isFile -> "文件 ${f.length()}B"
                        f.isDirectory -> "目录"
                        else -> "缺失"
                    }
                ).append('\n')
        }
        return sb.toString().trimEnd()
    }

    /** proot 本体是否随包存在。 */
    fun isProotReady(): Boolean = prootBinary.exists() && prootBinary.length() > 0

    fun isProotNextReady(): Boolean = prootNextBinary.exists() && prootNextBinary.length() > 0

    fun isContainerReady(): Boolean = isRootfsReady() && isProotReady()

    /**
     * 容器启动命令。proot 绑定 /dev、/sys 后切进 rootfs。
     * 审计 L-6：不再 --bind /proc——绑宿主 /proc 会让容器内任何网上拿来的
     * install 脚本都能读到宿主进程与 /proc/self/environ；/proc 交给 proot 自己的伪实现。
     * 阶段三：进容器后由脚本调用 Box64 + Wine 运行 Win32 程序。
     */
    fun buildLaunchCommand(useNext: Boolean = false): List<String> {
        return if (useNext) {
            // proot-next：-S 是「-0 -r path + 推荐 bind」的别名
            listOf(
                prootNextBinary.absolutePath,
                "-S", rootfsDir.absolutePath,
                "-w", "/root",
                "/bin/busybox", "sh"
            )
        } else {
            // 经典 proot：显式 -0 fake root + -r rootfs + 逐个 bind
            listOf(
                prootBinary.absolutePath,
                "-0",
                "-r", rootfsDir.absolutePath,
                "-w", "/root",
                "-b", "/dev",
                "-b", "/sys",
                "/bin/busybox", "sh"
            )
        }
    }

    /** proot 需要的环境变量：临时目录必须可写，Android 上没有 /tmp。 */
    fun prootEnv(cacheDir: File): Map<String, String> {
        val tmp = File(cacheDir, "proot-tmp").apply { mkdirs() }
        return mapOf(
            "PROOT_TMP_DIR" to tmp.absolutePath,
            "PROOT_NO_SECCOMP" to "1",
            "HOME" to "/root",
            "TERM" to "xterm-256color",
            "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "PS1" to "linuxbox:~# ",
            "ENV" to "/dev/null"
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
