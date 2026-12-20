package com.fzyx.linuxbox

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * 子进程终端会话：启动命令、异步读取输出、向 stdin 写命令。
 *
 * 审计 L-7：工作目录不再取 `user.dir`（Android 上是进程启动目录，通常是 "/"，
 * 不可写会让 exec 直接失败），改为由调用方显式传入可写目录，不传则不设。
 */
class TerminalSession(
    private val onOutput: (String) -> Unit,
    private val onExit: (Int) -> Unit
) {
    private var process: Process? = null
    private var reader: BufferedReader? = null
    private var writer: OutputStreamWriter? = null
    private var pumpThread: Thread? = null

    val isRunning: Boolean
        get() = process?.isAlive == true

    fun start(command: List<String>, env: Map<String, String> = emptyMap(), cwd: java.io.File? = null) {
        if (isRunning) return
        val pb = ProcessBuilder(command)
        pb.redirectErrorStream(true)
        pb.environment().putAll(env)
        // 只接受调用方给的目录，且必须是真实存在的目录。
        cwd?.let { if (it.isDirectory) pb.directory(it) }
        val p = pb.start()
        process = p
        reader = BufferedReader(InputStreamReader(p.inputStream))
        writer = OutputStreamWriter(p.outputStream, Charsets.UTF_8)

        pumpThread = Thread {
            try {
                reader!!.forEachLine { line -> onOutput(line + "\n") }
            } catch (_: Exception) {
            }
            val code = try { p.waitFor() } catch (_: Exception) { -1 }
            onExit(code)
        }.also { it.isDaemon = true; it.start() }
    }

    fun sendLine(text: String) {
        val w = writer ?: return
        runCatching {
            w.write(text + "\n")
            w.flush()
        }
    }

    fun stop() {
        runCatching { writer?.flush() }
        process?.destroy()
        process = null
    }
}
