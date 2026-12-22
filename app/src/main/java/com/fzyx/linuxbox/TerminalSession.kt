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
            val rdr = java.io.InputStreamReader(p.inputStream, Charsets.UTF_8)
            val cbuf = CharArray(2048)
            val pending = StringBuilder()
            try {
                while (true) {
                    val n = rdr.read(cbuf)
                    if (n <= 0) break
                    pending.append(cbuf, 0, n)
                    var i = pending.indexOf("\n")
                    while (i >= 0) {
                        onOutput(pending.substring(0, i) + "\n")
                        pending.delete(0, i + 1)
                        i = pending.indexOf("\n")
                    }
                    // 提示符 `~ # ` 后面没有换行，若死等 newline 就永远吐不出这一行，
                    // 调用方也就永远判断不到「shell 就绪」。这里遇到提示符尾部立刻吐出。
                    val tail = pending.toString()
                    if (tail.isNotEmpty() && PROMPT_TAIL.any { tail.endsWith(it) }) {
                        onOutput(tail)
                        pending.setLength(0)
                    }
                }
                // 进程退出时残留的半行也要交出去，否则最后一段日志会丢
                if (pending.isNotEmpty()) onOutput(pending.toString())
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

    companion object {
        /** guest 提示符尾部：出现这些就说明这一行已经完整，即使没有换行符。 */
        private val PROMPT_TAIL = listOf("~ # ", "/ # ", "# ", "$ ", "login: ")
    }
}
