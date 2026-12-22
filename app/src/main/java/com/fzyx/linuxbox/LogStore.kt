package com.fzyx.linuxbox

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 持久化日志：所有终端输出、启动步骤、退出码、异常都落到 filesDir/logs/ 下，
 * 崩溃后也能留下现场，方便复现与定位。
 */
object LogStore {

    private var logFile: File? = null
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val nameFmt = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)

    /** 日志目录候选：优先用户能在文件管理器里直接看到的公共目录。 */
    private fun pickDir(ctx: Context): File {
        val candidates = listOf(
            File("/storage/emulated/0/Download/LinuxBox/logs"),
            File("/sdcard/Download/LinuxBox/logs"),
            File("/storage/emulated/0/LinuxBox/logs"),
            File("/sdcard/LinuxBox/logs"),
            File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "logs"),
            File(ctx.filesDir, "logs")
        )
        for (d in candidates) {
            val ok = runCatching {
                d.mkdirs()
                val probe = File(d, ".probe")
                probe.writeText("ok")
                probe.delete()
                true
            }.getOrDefault(false)
            if (ok) return d
        }
        return File(ctx.filesDir, "logs").apply { mkdirs() }
    }

    fun dir(ctx: Context): File = logFile?.parentFile ?: pickDir(ctx)

    fun init(ctx: Context): File {
        val dir = pickDir(ctx)
        // 只保留最近 4 个日志，防止无限增长
        val old = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
        old.drop(4).forEach { it.delete() }
        val f = File(dir, "linuxbox-${nameFmt.format(Date())}.log")
        logFile = f
        f.appendText("=== LinuxBox 日志开始 ${stamp.format(Date())} ===\n")
        return f
    }

    /** 拿到存储权限后再调一次，把日志迁移到公共目录并继续写。 */
    fun relocate(ctx: Context): File {
        val target = pickDir(ctx)
        val cur = logFile
        if (cur != null && cur.parentFile?.absolutePath == target.absolutePath) return cur
        val oldText = cur?.let { runCatching { it.readText() }.getOrDefault("") } ?: ""
        val f = File(target, "linuxbox-${nameFmt.format(Date())}.log")
        runCatching { f.appendText(oldText) }
        logFile = f
        return f
    }

    fun log(tag: String, msg: String) {
        val f = logFile ?: return
        runCatching { f.appendText("${stamp.format(Date())} [$tag] $msg\n") }
    }

    private val ANSI = Regex("\u001b\\[[0-9;?]*[a-zA-Z]")

    /**
     * 虚拟机串口原样输出：保留换行结构、去掉 ANSI 颜色控制符，直接追加到日志文件。
     * 启动过程的内核日志、guest 输出全靠这里留存，崩溃也能留下现场。
     */
    fun serial(text: String) {
        val f = logFile ?: return
        val clean = text.replace(ANSI, "").replace("\r", "")
        if (clean.isEmpty()) return
        runCatching { f.appendText(clean) }
    }

    fun current(): File? = logFile

    fun all(): List<File> {
        val f = logFile ?: return emptyList()
        val dir = f.parentFile ?: return emptyList()
        return (dir.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList())
    }

    fun deviceInfo(ctx: Context): String = buildString {
        append("model=").append(android.os.Build.MODEL)
        append(" brand=").append(android.os.Build.BRAND)
        append(" android=").append(android.os.Build.VERSION.RELEASE)
        append(" sdk=").append(android.os.Build.VERSION.SDK_INT)
        append(" abi=").append(android.os.Build.SUPPORTED_ABIS.joinToString(","))
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        append(" memAvailMB=").append(mi.availMem / 1024 / 1024)
        append(" memTotalMB=").append(mi.totalMem / 1024 / 1024)
        append(" lowMem=").append(mi.lowMemory)
        append(" appVersion=").append(
            runCatching {
                ctx.packageManager.getPackageInfo(ctx.packageName, 0).let {
                    "${it.versionName}(${it.versionCode})"
                }
            }.getOrDefault("?")
        )
    }
}
