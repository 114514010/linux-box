package com.fzyx.linuxbox

import android.content.Context
import java.io.File

/**
 * 内核级虚拟机（QEMU 全系统模拟）。
 *
 * 与 proot 的区别：这里的 guest 跑自己的 Linux 内核和虚拟硬件，
 * 宿主只通过串口（-nographic / stdio）看到文本，guest 无法触及设备文件系统。
 */
class VmManager(private val ctx: Context) {

    val vmDir: File = File(ctx.filesDir, "vm")
    private val binDir = File(vmDir, "bin")
    private val libDir = File(vmDir, "lib")
    private val kerDir = File(vmDir, "kernel")

    val qemuBinary: File get() = File(binDir, "qemu-system-aarch64")

    /** Alpine 的 qemu 是 musl 动态程序，必须用自带 loader 拉起。 */
    val qemuLoader: File get() = File(libDir, "ld-musl-aarch64.so.1")
    val kernelImage: File get() = File(kerDir, "Image")
    val initramfs: File get() = File(kerDir, "initramfs")

    private val versionMark = File(vmDir, ".vm_version")
    // 每次替换 assets/vm 里的任何二进制都要抬这个值，否则真机沿用旧解压结果
    // vm-3：initramfs 补齐 /proc /sys /dev /tmp /run 挂载点并改写 /init
    private val version = "vm-3"

    fun isReady(): Boolean =
        qemuBinary.exists() && qemuLoader.exists() &&
            kernelImage.exists() && initramfs.exists() &&
            versionMark.exists() && versionMark.readText().trim() == version

    /** 私有目录里的 liburing 是不是补丁版：原版与补丁版字节数相同，只能比 md5。 */
    fun uringInfo(): String {
        val f = File(libDir, "liburing.so.2")
        if (!f.exists()) return "liburing=missing"
        return try {
            val md5 = java.security.MessageDigest.getInstance("MD5")
                .digest(f.readBytes())
                .joinToString("") { "%02x".format(it) }
            "liburing size=${f.length()} md5=$md5"
        } catch (e: Exception) {
            "liburing size=${f.length()} md5=err(${e.javaClass.simpleName})"
        }
    }

    /** 把 assets/vm 下的运行环境释放到私有目录；已经释放过则跳过。 */
    fun ensureAssets(onProgress: (Int, Int, String) -> Unit): Boolean {
        // 已经解压过：只补执行位，不重新拷贝 71MB
        if (isReady()) {
            ensureExecutable()
            return true
        }
        vmDir.mkdirs()
        val total = countAssets("vm")
        var done = 0
        copyAssetDir("vm", vmDir) { path ->
            done++
            onProgress(done, total, path)
        }
        ensureExecutable()
        versionMark.writeText(version)
        return isReady()
    }

    /** assets 解出来的文件默认 644，exec 会 EACCES；这里补 755 并回报结果。 */
    fun ensureExecutable(): Boolean {
        val a = qemuBinary.setExecutable(true, false)
        val b = qemuLoader.setExecutable(true, false)
        val okA = a && qemuBinary.canExecute()
        val okB = b && qemuLoader.canExecute()
        LogStore.log("vm", "chmod qemu=$okA(${qemuBinary.canExecute()}) loader=$okB(${qemuLoader.canExecute()})")
        return okA && okB
    }

    private fun countAssets(assetPath: String): Int {
        var n = 0
        val list = ctx.assets.list(assetPath) ?: return 0
        for (name in list) {
            val child = "$assetPath/$name"
            val sub = ctx.assets.list(child)
            n += if (sub.isNullOrEmpty()) 1 else countAssets(child)
        }
        return n
    }

    private fun copyAssetDir(assetPath: String, target: File, onFile: (String) -> Unit) {
        val list = ctx.assets.list(assetPath) ?: return
        for (name in list) {
            val child = "$assetPath/$name"
            val sub = ctx.assets.list(child)
            if (sub.isNullOrEmpty()) {
                val out = File(target, name)
                out.parentFile?.mkdirs()
                ctx.assets.open(child).use { input ->
                    out.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
                }
                onFile(child)
            } else {
                val dir = File(target, name)
                dir.mkdirs()
                copyAssetDir(child, dir, onFile)
            }
        }
    }

    /** QEMU 的库搜索路径：targetSdk 28 下 LD_LIBRARY_PATH 仍然生效。 */
    fun vmEnv(): Map<String, String> = mapOf(
        "LD_LIBRARY_PATH" to libDir.absolutePath,
        "TMPDIR" to File(ctx.cacheDir, "vm-tmp").apply { mkdirs() }.absolutePath,
        "HOME" to ctx.filesDir.absolutePath
    )

    /** 串口直连 stdio，宿主只看到文本。 */
    fun buildCommand(memMb: Int = 512): List<String> = listOf(
        qemuLoader.absolutePath,
        "--library-path", libDir.absolutePath,
        qemuBinary.absolutePath,
        "-M", "virt",
        "-cpu", "cortex-a72",
        "-smp", "1",
        "-m", memMb.toString(),
        "-kernel", kernelImage.absolutePath,
        "-initrd", initramfs.absolutePath,
        "-append", "console=ttyAMA0 rdinit=/init quiet",
        "-accel", "tcg",
        "-display", "none",
        "-serial", "stdio",
        "-monitor", "none",
        // 不带网卡：否则 QEMU 会去找 efi-virtio.rom 这类固件，包里没有会直接退出
        "-nic", "none",
        "-no-reboot"
    )

    /** 串口里出现这些字样，说明 guest 已经给了提示符。 */
    fun isGuestShellReady(line: String): Boolean {
        val s = line.trim()
        return s.endsWith("login:") || s.contains("~ #") || s.contains("/ #") ||
            s.contains("localhost:~#") || s.contains("Welcome to Alpine")
    }
}
