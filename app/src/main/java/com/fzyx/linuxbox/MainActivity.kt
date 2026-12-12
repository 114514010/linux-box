package com.fzyx.linuxbox

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var manager: ContainerManager
    private lateinit var downloader: ComponentDownloader
    private var session: TerminalSession? = null

    private lateinit var statusView: TextView
    private lateinit var terminalView: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var commandInput: EditText
    private lateinit var btnSetup: Button

    private val terminalText = StringBuilder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        manager = ContainerManager(this)
        downloader = ComponentDownloader(this, manager)
        manager.prepareAssets()

        statusView = findViewById(R.id.status)
        terminalView = findViewById(R.id.terminal)
        scrollView = findViewById(R.id.scroll)
        commandInput = findViewById(R.id.command)
        btnSetup = findViewById(R.id.btnSetup)

        findViewById<Button>(R.id.btnStart).setOnClickListener { startContainer() }
        findViewById<Button>(R.id.btnStop).setOnClickListener { stopSession() }
        findViewById<Button>(R.id.btnSend).setOnClickListener { sendCommand() }
        btnSetup.setOnClickListener { installComponents() }

        refreshStatus()
        appendOutput("LinuxBox 阶段二外壳已启动。\n")
        appendOutput("首次使用请点「下载并安装组件」，从 GitHub Release 拉取 proot 与 Alpine rootfs。\n\n")
    }

    private fun refreshStatus() {
        statusView.text = manager.statusText()
    }

    private fun installComponents() {
        if (!manager.isContainerReady()) appendOutput("—— 开始安装组件 ——\n")
        btnSetup.isEnabled = false
        downloader.ensureComponents(
            onLog = { msg -> runOnUiThread { appendOutput(msg + "\n") } },
            onDone = { ok, msg ->
                runOnUiThread {
                    appendOutput(msg + "\n\n")
                    btnSetup.isEnabled = true
                    refreshStatus()
                }
            }
        )
    }

    private fun startContainer() {
        stopSession()
        val command: List<String> = if (manager.isContainerReady()) {
            manager.buildLaunchCommand()
        } else {
            appendOutput("［提示］组件未就绪，当前使用本机 shell 演示；请先安装组件。\n")
            listOf("/system/bin/sh")
        }
        val sess = TerminalSession(
            onOutput = { runOnUiThread { appendOutput(it) } },
            onExit = { code ->
                runOnUiThread {
                    appendOutput("\n[进程退出 code=$code]\n")
                    refreshStatus()
                }
            }
        )
        session = sess
        sess.start(command)
        refreshStatus()
    }

    private fun sendCommand() {
        val cmd = commandInput.text.toString().trim()
        if (cmd.isEmpty()) return
        appendOutput("$ $cmd\n")
        session?.sendLine(cmd)
        commandInput.setText("")
    }

    private fun stopSession() {
        session?.stop()
        session = null
    }

    private fun appendOutput(text: String) {
        terminalText.append(text)
        if (terminalText.length > 200_000) {
            terminalText.delete(0, terminalText.length - 100_000)
        }
        terminalView.text = terminalText.toString()
        scrollView.post { scrollView.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        stopSession()
        super.onDestroy()
    }
}
