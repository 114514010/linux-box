package com.fzyx.linuxbox

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var manager: ContainerManager
    private lateinit var installer: ComponentInstaller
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
        installer = ComponentInstaller(this, manager)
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
        appendOutput("LinuxBox 已启动（内置离线版）。\n")
        appendOutput("组件随包内置，点「初始化环境」解压即可，全程无需联网。\n\n")
    }

    private fun refreshStatus() {
        statusView.text = manager.statusText()
    }

    private fun installComponents() {
        appendOutput("—— 初始化环境 ——\n")
        btnSetup.isEnabled = false
        installer.ensureComponents(
            onLog = { msg -> runOnUiThread { appendOutput(msg + "\n") } },
            onDone = { _, msg ->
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
        if (!manager.isContainerReady()) {
            appendOutput("［提示］环境未初始化，先点「初始化环境」解压内置 rootfs。\n" +
                "当前退回本机 shell，仅用于验证界面与命令通道。\n")
            val sess = TerminalSession(
                onOutput = { runOnUiThread { appendOutput(it) } },
                onExit = { code -> runOnUiThread { appendOutput("\n[进程退出 code=$code]\n") } }
            )
            session = sess
            sess.start(listOf("/system/bin/sh"))
            refreshStatus()
            return
        }

        val sess = TerminalSession(
            onOutput = { runOnUiThread { appendOutput(it) } },
            onExit = { code ->
                runOnUiThread {
                    appendOutput("\n[进程退出 code=$code]\n")
                    if (code != 0) {
                        appendOutput("若报 permission denied / exec 失败，多为系统对应用私有目录的执行限制（W^X）所致，请把报错发到 Issues。\n")
                    }
                    refreshStatus()
                }
            }
        )
        session = sess
        sess.start(manager.buildLaunchCommand())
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
