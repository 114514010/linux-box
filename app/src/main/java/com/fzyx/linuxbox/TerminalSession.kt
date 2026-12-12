package com.fzyx.linuxbox

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter

/**
 * 子进程终端会话：启动命令、异步读取输出、向 stdin 写命令。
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

    fun start(command: List<String>) {
        if (isRunning) return
        val pb = ProcessBuilder(command)
        pb.redirectErrorStream(true)
        // 继承环境变量；user.dir 为空时沿用进程默认工作目录
        System.getProperty("user.dir")?.let { pb.directory(java.io.File(it)) }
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
