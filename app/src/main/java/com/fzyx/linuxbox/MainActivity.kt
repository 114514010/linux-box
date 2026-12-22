package com.fzyx.linuxbox

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.LinearLayout
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private companion object {
        const val PROMPT = "linuxbox:~# "
    }

    private lateinit var manager: ContainerManager
    private lateinit var installer: ComponentInstaller
    private var session: TerminalSession? = null

    private lateinit var statusView: TextView
    private lateinit var terminalView: TextView
    private lateinit var scrollView: ScrollView
    private lateinit var commandInput: EditText
    private lateinit var btnSetup: Button
    private lateinit var vm: VmManager
    private lateinit var loadingMask: LinearLayout
    private lateinit var loadingTitle: android.widget.TextView
    private lateinit var loadingDetail: android.widget.TextView
    private lateinit var loadingElapsed: android.widget.TextView
    private lateinit var loadingLog: android.widget.TextView

    /** 启动遮罩上的滚动日志，最多留 8 行，最早的自动挤掉。 */
    private val bootLines = ArrayDeque<String>()
    private var lastHeartbeatSec = -1L

    private fun appendBootLog(msg: String) {
        if (!this::loadingLog.isInitialized) return
        val sec = ((SystemClock.elapsedRealtime() - loadingStartedAt) / 1000).coerceAtLeast(0)
        val stamp = String.format("%02d:%02d", sec / 60, sec % 60)
        bootLines.addLast("$stamp  $msg")
        while (bootLines.size > 8) bootLines.removeFirst()
        loadingLog.text = bootLines.joinToString("\n")
    }

    /** 串口回来的文本去掉 ANSI 转义、压成一行，够短才记进启动日志。 */
    private fun appendBootLogFromSerial(raw: String) {
        val clean = raw.replace(Regex("\\u001b\\[[0-9;?]*[a-zA-Z]"), "")
            .replace("\r", "")
            .trim()
        if (clean.isEmpty()) return
        clean.split('\n').map { it.trim() }
            .filter { it.isNotEmpty() }
            .takeLast(2)
            .forEach { appendBootLog(if (it.length > 58) it.take(58) + "…" else it) }
    }

    private val loadingHandler = Handler(Looper.getMainLooper())
    private var loadingStartedAt = 0L
    private var loadingTicker: Runnable? = null

    private var virtual: VirtualShell? = null
    private var simMode = false

    private val terminalText = StringBuilder()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashHandler()
        LogStore.init(this)
        setContentView(R.layout.activity_main)

        manager = ContainerManager(this)
        installer = ComponentInstaller(this, manager)
        vm = VmManager(this)
        manager.prepareAssets()

        statusView = findViewById(R.id.status)
        terminalView = findViewById(R.id.terminal)
        scrollView = findViewById(R.id.scroll)
        commandInput = findViewById(R.id.command)
        btnSetup = findViewById(R.id.btnSetup)
        findViewById<Button>(R.id.btnLog).setOnClickListener { submitLog() }
        findViewById<Button>(R.id.btnLog).setOnLongClickListener { askToken(); true }
        loadingMask = findViewById(R.id.loadingMask)
        loadingTitle = findViewById(R.id.loadingTitle)
        loadingDetail = findViewById(R.id.loadingDetail)
        loadingElapsed = findViewById(R.id.loadingElapsed)
        loadingLog = findViewById(R.id.loadingLog)

        findViewById<Button>(R.id.btnStart).setOnClickListener { startSim() }
        findViewById<Button>(R.id.btnStop).setOnClickListener { stopSession() }
        findViewById<Button>(R.id.btnReal).setOnClickListener { startVm() }
        findViewById<Button>(R.id.btnDiag).setOnClickListener { runVmDiag() }
        findViewById<Button>(R.id.btnSend).setOnClickListener { sendCommand() }
        commandInput.setOnEditorActionListener { _, actionId, event ->
            val isSend = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND ||
                actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                (event != null && event.keyCode == android.view.KeyEvent.KEYCODE_ENTER &&
                    event.action == android.view.KeyEvent.ACTION_DOWN)
            if (isSend) {
                sendCommand()
                true
            } else {
                false
            }
        }
        btnSetup.setOnClickListener { installComponents() }

        refreshStatus()
        LogStore.log("app", "onCreate " + LogStore.deviceInfo(this))
        requestStorage()
        showLastCrash()
        appendOutput("LinuxBox 已启动（内置离线版）。\n")
        appendOutput("组件随包内置，点「初始化环境」解压即可，全程无需联网。\n\n")
    }

    private fun requestStorage() {
        val perm = android.Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            val f = LogStore.relocate(this)
            LogStore.log("app", "日志目录 " + f.absolutePath)
            return
        }
        requestPermissions(arrayOf(perm), 1001)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1001) {
            val granted = grantResults.isNotEmpty() &&
                grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
            val f = LogStore.relocate(this)
            LogStore.log("app", "存储权限 granted=$granted 日志目录=" + f.absolutePath)
            appendOutput("［日志］保存位置：" + f.absolutePath + "\n")
        }
    }

    /** 未捕获异常写到 crash.txt，下次启动显示，便于真机排障。 */
    private fun installCrashHandler() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            LogStore.log("crash", "thread=${t.name}\n" + android.util.Log.getStackTraceString(e))
            runCatching {
                java.io.File(filesDir, "crash.txt").writeText(
                    "thread=${t.name}\n" + android.util.Log.getStackTraceString(e)
                )
            }
            prev?.uncaughtException(t, e)
        }
    }

    private fun showLastCrash() {
        val f = java.io.File(filesDir, "crash.txt")
        if (!f.exists()) return
        val text = runCatching { f.readText() }.getOrDefault("")
        f.delete()
        if (text.isBlank()) return
        appendOutput("—— 上次崩溃记录 ——\n" + text.take(3000) + "\n—— 记录结束 ——\n\n")
    }

    /** 提交日志：让用户自己选通道（GitHub 国内常断，得留后路）。 */
    private fun submitLog() {
        val files = LogStore.all()
        if (files.isEmpty()) {
            appendOutput("［日志］还没有日志文件。\n")
            return
        }
        val items = arrayOf(
            "① GitHub Issue（能连上 GitHub 时用）",
            "② 短链上传（GitHub 断了用这个）",
            "③ 系统分享文件（完全离线）"
        )
        android.app.AlertDialog.Builder(this)
            .setTitle("提交日志 · 选一种方式")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> submitIssue(files)
                    1 -> confirmPublicPaste(LogSubmitter.collectText(files))
                    else -> exportLog()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * 上传到 paste.rs 之前必须过一道确认：那是匿名公开站，内容不可删、会被索引。
     * 脱敏只管路径与设备标识，用户敲过的命令照样公开，所以得让他自己知道。
     */
    private fun confirmPublicPaste(text: String) {
        android.app.AlertDialog.Builder(this)
            .setTitle("上传到公开粘贴站")
            .setMessage(
                "日志将发到 paste.rs —— 匿名公开站，拿到链接的任何人可见，不能删除，" +
                    "也会被搜索引擎收录。\n\n" +
                    "存储路径、设备型号、串号已自动脱敏；你敲过的命令和内核输出保持原样。"
            )
            .setPositiveButton("仍然上传") { _, _ ->
                appendOutput("［日志］正在上传到短链…\n")
                submitPaste(text)
            }
            .setNegativeButton("改走系统分享") { _, _ -> exportLog() }
            .show()
    }

    /** 通道一：GitHub Issue。有 token 直传，没有就打开预填草稿。 */
    private fun submitIssue(files: List<java.io.File>) {
        val prefs = getSharedPreferences("linuxbox", MODE_PRIVATE)
        val token = prefs.getString("gh_token", "").orEmpty()
        if (token.isBlank()) {
            openIssueDraft(files)
            return
        }
        appendOutput("［日志］正在提交到 GitHub Issue…\n")
        LogStore.log("log", "submit start, files=${files.size}")
        Thread {
            val text = LogSubmitter.collectText(files)
            val title = "LinuxBox 运行日志 " +
                java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())
            val issueBody = "```\n" + text.take(60000) + "\n```\n"
            val result = runCatching { LogSubmitter.submitIssue(token, title, issueBody) }
            runOnUiThread {
                result.onSuccess { url ->
                    LogStore.log("log", "submit ok: $url")
                    appendOutput("［日志］已提交到仓库 Issue：\n" + url + "\n")
                    appendOutput("［日志］链接已复制，粘到对话里我就能读到。\n\n")
                    runCatching {
                        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("LinuxBox 日志", url))
                    }
                }.onFailure { e ->
                    LogStore.log("log", "issue fail: $e")
                    appendOutput("［日志］Issue 提交失败：" + (e.message ?: e.javaClass.name) + "\n")
                    appendOutput("［日志］匿名粘贴板会把日志公开，先问一句：\n")
                    confirmPublicPaste(text)
                }
            }
        }.start()
    }

    /**
     * 没有 token 也不拦人：把日志拼进 GitHub「新建 Issue」的预填链接，
     * 浏览器打开后只需点一下 Create，日志就正式归档到仓库 Issue 里。
     */
    private fun openIssueDraft(files: List<java.io.File>) {
        val text = LogSubmitter.collectText(files)
        val title = "LinuxBox 运行日志 " +
            java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(java.util.Date())
        val body = "### 自动提交的 LinuxBox 运行日志\n\n" +
            "```\n" + text.take(6000) + "\n```\n\n" +
            "<sub>由 LinuxBox 内置提交生成；完整日志见下方附件或设备本地目录。</sub>"
        val url = "https://github.com/114514010/linux-box/issues/new?title=" +
            java.net.URLEncoder.encode(title, "UTF-8") +
            "&body=" + java.net.URLEncoder.encode(body, "UTF-8") +
            "&labels=" + java.net.URLEncoder.encode("bug", "UTF-8")
        LogStore.log("log", "open issue draft, len=${text.length}")
        appendOutput("［日志］已生成 Issue 草稿：" + text.length + " 字符" +
            if (text.length > 6000) "（已截断到 6000，完整版请用分享导出）" else "" + "\n")
        val opened = runCatching {
            startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
            true
        }.getOrDefault(false)
        if (opened) {
            appendOutput("［日志］浏览器已打开新建 Issue 页面，内容已填好，点 Create 即可归档。\n")
            appendOutput("［日志］想以后完全免跳转（直接在 App 内提交），长按「提交日志」填一次 token 即可。\n\n")
        } else {
            appendOutput("［日志］没找到浏览器，改为导出文件。\n")
            exportLog()
        }
    }

    private fun askToken() {
        val input = android.widget.EditText(this).apply {
            hint = "粘贴 GitHub token（仅需 Issues: Read and write）"
            setText(getSharedPreferences("linuxbox", MODE_PRIVATE).getString("gh_token", ""))
            setPadding(40, 30, 40, 30)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("提交日志到 GitHub Issue")
            .setMessage("首次使用需要填一次仓库 token，之后一键提交。\n仓库：114514010/linux-box")
            .setView(input)
            .setPositiveButton("保存并提交") { _, _ ->
                getSharedPreferences("linuxbox", MODE_PRIVATE).edit()
                    .putString("gh_token", input.text.toString().trim()).apply()
                submitLog()
            }
            .setNeutralButton("先不用") { _, _ -> exportLog() }
            .show()
    }

    /** 回退：匿名粘贴板。 */
    private fun submitPaste(text: String) {
        Thread {
            val result = runCatching { LogSubmitter.submit(text) }
            runOnUiThread {
                result.onSuccess { url ->
                    LogStore.log("log", "paste ok: $url")
                    appendOutput("［日志］已上传到匿名粘贴板：\n" + url + "\n")
                    runCatching {
                        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("LinuxBox 日志", url))
                    }
                }.onFailure { e ->
                    appendOutput("［日志］上传失败：" + (e.message ?: e.javaClass.name) + "\n")
                    exportLog()
                }
            }
        }.start()
    }

    /** 把日志通过系统分享发出去（微信/邮件/文件管理器都能接）。 */
    private fun exportLog() {
        val files = LogStore.all()
        if (files.isEmpty()) {
            appendOutput("［日志］还没有日志文件。\n")
            return
        }
        runCatching {
            val uris = ArrayList<android.net.Uri>()
            for (f in files) {
                uris.add(
                    androidx.core.content.FileProvider.getUriForFile(
                        this, "$packageName.fileprovider", f
                    )
                )
            }
            val intent = android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).apply {
                type = "text/plain"
                putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, uris)
                putExtra(android.content.Intent.EXTRA_SUBJECT, "LinuxBox 日志")
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(android.content.Intent.createChooser(intent, "导出日志"))
            appendOutput("［日志］已发起分享，共 ${files.size} 个文件：" + files.joinToString { it.name } + "\n")
            LogStore.current()?.let { appendOutput("［日志］也可直接在文件管理器打开：\n" + it.absolutePath + "\n") }
        }.onFailure {
            appendOutput("［日志］导出失败：" + (it.message ?: it.javaClass.name) + "\n")
            LogStore.log("log", "export fail: $it")
        }
    }

    private fun refreshStatus() {
        statusView.text = if (simMode) "模拟容器：运行中（安全模式，不执行真实命令）" else manager.statusText()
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

    private fun showLoading(title: String, detail: String = "") {
        loadingStartedAt = SystemClock.elapsedRealtime()
        loadingTitle.text = title
        loadingDetail.text = detail
        loadingElapsed.text = "已等待 0 秒"
        bootLines.clear()
        lastHeartbeatSec = -1L
        loadingLog.text = ""
        loadingMask.visibility = View.VISIBLE
        loadingTicker?.let { loadingHandler.removeCallbacks(it) }
        val ticker = object : Runnable {
            override fun run() {
                val sec = (SystemClock.elapsedRealtime() - loadingStartedAt) / 1000
                loadingElapsed.text = "已等待 $sec 秒"
                // 内核引导阶段每 5 秒报一次心跳，否则一分钟没动静会被当成卡死
                if (loadingTitle.text.contains("内核启动中") &&
                    sec % 5 == 0L && sec != lastHeartbeatSec
                ) {
                    lastHeartbeatSec = sec
                    appendBootLog("仍在引导，已 $sec 秒")
                }
                loadingHandler.postDelayed(this, 500)
            }
        }
        loadingTicker = ticker
        loadingHandler.post(ticker)
    }

    private fun setLoadingDetail(text: String) {
        loadingDetail.text = text
    }

    private fun hideLoading() {
        loadingTicker?.let { loadingHandler.removeCallbacks(it) }
        loadingTicker = null
        loadingMask.visibility = View.GONE
    }

    private data class Probe(val code: Int, val out: String, val ms: Long)

    /** 跑一条外部命令并回收退出码，用于定位 SIGSYS(159) 发生在哪一步。 */
    private fun execProbe(cmd: List<String>, timeoutSec: Long): Probe {
        val t0 = System.currentTimeMillis()
        val pb = ProcessBuilder(cmd)
        pb.redirectErrorStream(true)
        pb.environment().apply {
            put("LD_LIBRARY_PATH", vm.vmDir.absolutePath + "/lib")
            put("TMPDIR", cacheDir.absolutePath)
            put("HOME", filesDir.absolutePath)
            put("TERM", "xterm")
        }
        val p = runCatching { pb.start() }.getOrElse {
            return Probe(-999, "start fail: " + (it.message ?: it.javaClass.name), 0)
        }
        val sb = StringBuilder()
        val reader = Thread {
            runCatching {
                val buf = ByteArray(4096)
                p.inputStream.use { ins ->
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        if (sb.length < 1500) sb.append(String(buf, 0, n))
                    }
                }
            }
        }
        reader.isDaemon = true
        reader.start()
        val done = runCatching { p.waitFor(timeoutSec, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false)
        if (!done) p.destroyForcibly()
        runCatching { reader.join(600) }
        val code = runCatching { p.exitValue() }.getOrDefault(-1)
        return Probe(if (done) code else -2, sb.toString(), System.currentTimeMillis() - t0)
    }

    /**
     * 分步自检：把「loader 能不能跑 → qemu 二进制能不能装载 → 机器能不能初始化 → 内核能不能引导」
     * 拆成 6 步单独执行，哪一步先返回 159 就说明死在那一段。
     */
    private fun runVmDiag() {
        appendOutput("\n—— QEMU 分步诊断 ——\n")
        appendOutput("159 = 128+31 = SIGSYS，说明进程被系统 seccomp 杀掉了。\n\n")
        LogStore.log("diag", "开始分步诊断")
        val uring = vm.uringInfo()
        LogStore.log("diag", uring)
        appendOutput("$uring\n")
        Thread {
            val ok = runCatching { vm.ensureAssets { _, _, _ -> } }.getOrDefault(false)
            if (!ok) {
                runOnUiThread { appendOutput("［诊断］虚拟机素材未就绪\n") }
                return@Thread
            }
            val ld = vm.qemuLoader.absolutePath
            val lib = vm.vmDir.absolutePath + "/lib"
            val q = vm.qemuBinary.absolutePath
            val img = vm.kernelImage.absolutePath
            val initrd = vm.initramfs.absolutePath
            val steps = listOf(
                Triple("P1 loader 自报版本", listOf(ld, "--version"), 12L),
                Triple("P2 loader 只解析依赖", listOf(ld, "--list", q), 12L),
                Triple("P3 qemu --version", listOf(ld, "--library-path", lib, q, "--version"), 15L),
                Triple("P4 qemu -M help", listOf(ld, "--library-path", lib, q, "-M", "help"), 15L),
                Triple(
                    "P5 起内核（单线程 TCG）",
                    listOf(
                        ld, "--library-path", lib, q,
                        "-M", "virt", "-cpu", "max", "-smp", "1", "-m", "128",
                        "-kernel", img, "-initrd", initrd,
                        "-append", "console=ttyAMA0 rdinit=/init",
                        "-accel", "tcg,thread=single",
                        "-display", "none", "-serial", "stdio", "-monitor", "none", "-no-reboot"
                    ), 25L
                ),
                Triple(
                    "P5b 只建机器（-S 冻结，活着即超时）",
                    listOf(
                        ld, "--library-path", lib, q,
                        "-M", "virt", "-cpu", "max", "-smp", "1", "-m", "128",
                        "-kernel", img, "-initrd", initrd,
                        "-append", "console=ttyAMA0 rdinit=/init",
                        "-accel", "tcg", "-display", "none", "-serial", "stdio",
                        "-monitor", "none", "-no-reboot", "-S"
                    ), 8L
                ),
                Triple(
                    "P6 起内核（默认 TCG）",
                    listOf(
                        ld, "--library-path", lib, q,
                        "-M", "virt", "-cpu", "cortex-a72", "-smp", "1", "-m", "128",
                        "-kernel", img, "-initrd", initrd,
                        "-append", "console=ttyAMA0 rdinit=/init",
                        "-accel", "tcg",
                        "-display", "none", "-serial", "stdio", "-monitor", "none", "-no-reboot"
                    ), 25L
                ),
                Triple(
                    "P7 起内核（split-wx）",
                    listOf(
                        ld, "--library-path", lib, q,
                        "-M", "virt", "-cpu", "cortex-a72", "-smp", "1", "-m", "128",
                        "-kernel", img, "-initrd", initrd,
                        "-append", "console=ttyAMA0 rdinit=/init",
                        "-accel", "tcg,split-wx=on",
                        "-display", "none", "-serial", "stdio", "-monitor", "none", "-no-reboot"
                    ), 25L
                )
            )
            for ((title, cmd, tmo) in steps) {
                val r = execProbe(cmd, tmo)
                val head = r.out.trim().replace("\n", " | ").take(240)
                val shown = if (head.isEmpty()) "(无输出)" else head
                LogStore.log("diag", "$title code=${r.code} ${r.ms}ms out=$shown")
                val tag = when (r.code) {
                    159 -> "SIGSYS(被seccomp杀)"
                    -2 -> "超时=进程还活着"
                    -999 -> "起不来"
                    0 -> "OK"
                    else -> ""
                }
                runOnUiThread {
                    appendOutput("[$title] code=${r.code} ${tag}  ${r.ms}ms\n    $shown\n")
                }
            }
            runOnUiThread {
                appendOutput("\n—— 诊断结束，可点「提交日志」把结果发出来 ——\n")
            }
        }.start()
    }

    /** 内核级虚拟机：QEMU 全系统模拟，guest 跑真内核。 */
    private fun startVm() {
        LogStore.log("vm", "点击启动内核级虚拟机")
        stopSession()
        simMode = false
        appendOutput("\n—— 内核级虚拟机（QEMU 全系统模拟）——\n")
        showLoading("正在准备虚拟机…", "释放 QEMU 与内核镜像")
        appendBootLog("检查运行环境")
        Thread {
          try {
            LogStore.log("vm", "开始释放运行环境 assets/vm")
            val ok = runCatching { vm.ensureAssets { done, total, path ->
                if (done % 10 == 0 || done == total) LogStore.log("vm", "解压 $done/$total $path")
                runOnUiThread {
                    setLoadingDetail("释放运行环境 $done/$total\n$path")
                    if (done % 10 == 0 || done == total) appendBootLog("解压 $done/$total")
                }
            } }.getOrDefault(false)
            if (!ok) {
                runOnUiThread {
                    hideLoading()
                    appendOutput("［错误］虚拟机素材未就绪：APK 里没有 assets/vm（QEMU 或内核镜像缺失）。\n")
                    refreshStatus()
                }
                return@Thread
            }
            runOnUiThread {
                loadingTitle.text = "Linux 内核启动中…"
                setLoadingDetail("首次启动需要解压并引导内核，约 1~2 分钟")
                appendBootLog("运行环境就绪")
                appendBootLog("启动 QEMU，准备引导内核")
            }
            val sess = TerminalSession(
                onOutput = { text ->
                    LogStore.serial(text)
                    runOnUiThread {
                        appendOutput(text)
                        // 遮罩还在时，把串口内容也镜像到启动日志里，让人看见内核真的在动
                        if (loadingMask.visibility == View.VISIBLE) appendBootLogFromSerial(text)
                        if (vm.isGuestShellReady(text)) {
                            if (loadingMask.visibility == View.VISIBLE) hideLoading()
                        }
                    }
                },
                onExit = { code ->
                    LogStore.log("vm", "虚拟机退出 code=$code")
                    runOnUiThread {
                        hideLoading()
                        appendOutput("\n[虚拟机退出 code=$code]\n")
                        refreshStatus()
                    }
                }
            )
            session = sess
            val cmd = vm.buildCommand()
            LogStore.log("vm", "exec: " + cmd.joinToString(" "))
            LogStore.log("vm", "env: " + vm.vmEnv())
            LogStore.log("vm", "=== 串口输出开始（以下为 guest 原样输出）===")
            runOnUiThread { appendBootLog("QEMU 已拉起，等待内核输出") }
            sess.start(cmd, vm.vmEnv())
            runOnUiThread { refreshStatus() }
          } catch (e: Throwable) {
            LogStore.log("vm", "启动异常: " + android.util.Log.getStackTraceString(e))
            runOnUiThread {
                hideLoading()
                appendOutput("\n［虚拟机启动异常］" + (e.message ?: e.javaClass.name) + "\n")
                appendOutput(android.util.Log.getStackTraceString(e).take(1500) + "\n")
                refreshStatus()
            }
          }
        }.start()
    }

    /** 启动模拟容器：纯内存，不执行任何真实命令。 */
    private fun startSim() {
        stopSession()
        session = null
        simMode = true
        if (virtual == null) virtual = VirtualShell(this)
        appendOutput("\n—— 模拟容器（安全模式）——\n")
        appendOutput("这是完全本地模拟的 Alpine 环境：不启动子进程、不读写真实文件系统。\n")
        appendOutput("ls / rm -rf / apk 之类都可以随便敲，最坏结果是屏幕出现一行提示。\n")
        appendOutput("想跑真容器请点「真实容器（实验，慎用）」。输入 help 看可用命令。\n\n")
        appendOutput(PROMPT)
        refreshStatus()
    }

    /** 0 = 还没试；1 = 正在用经典 proot；2 = 已切到 proot-next */
    private var engineAttempt = 0

    /** 本轮启动有没有产出过任何输出（判定"静默退出"用）。 */
    private var noOutputSinceLaunch = false

    /** 本次启动开始时终端已有内容的长度，用于算"这次启动产出了多少"。 */
    private var launchBaseLength = 0

    /** 真实容器：会启动 proot 子进程，属于实验功能。 */
    private fun startRealContainer() {
        simMode = false
        appendOutput("\n［真实容器］以下命令会真正执行（作用于内置 rootfs，不碰设备其它数据）。\n")
        stopSession()
        engineAttempt = 0
        Thread { selfTest(); runOnUiThread { launchWithEngine(useNext = false) } }.start()
    }

    /** 启动前探针：重点查 guest 外部命令为什么会 SIGSYS。 */
    private fun selfTest() {
        val r = manager.rootfsDir.absolutePath
        val p = manager.prootBinary.absolutePath
        val probes = listOf(
            "ls /" to listOf(p, "-0", "-r", r, "/bin/busybox", "ls", "/"),
            "cat os-release" to listOf(
                p, "-0", "-r", r, "/bin/busybox", "cat", "/etc/os-release"
            ),
            "sh -c ls /" to listOf(
                p, "-0", "-r", r, "/bin/busybox", "sh", "-c", "ls /"
            ),
            "verbose ls" to listOf(p, "-v", "3", "-0", "-r", r, "/bin/busybox", "ls", "/"),
            "no-fakeroot ls" to listOf(p, "-r", r, "/bin/busybox", "ls", "/"),
            "kernel 4.19 ls" to listOf(
                p, "-k", "4.19.0", "-0", "-r", r, "/bin/busybox", "ls", "/"
            )
        )
        for ((label, cmd) in probes) {
            val line = runCatching {
                val pb = ProcessBuilder(cmd)
                pb.redirectErrorStream(true)
                pb.environment().putAll(manager.prootEnv(cacheDir))
                val proc = pb.start()
                val out = proc.inputStream.bufferedReader().readText()
                val code = proc.waitFor()
                val tail = out.trim().replace("\n", " ⏎ ")
                val shown = if (tail.length > 260) "…" + tail.takeLast(260) else tail
                "[自检] $label → code=$code | $shown"
            }.getOrElse { "[自检] $label → 异常: ${it.message}" }
            runOnUiThread { appendOutput(line + "\n") }
        }
    }

    private fun launchWithEngine(useNext: Boolean) {
        if (!manager.isContainerReady()) {
            appendOutput("［提示］环境未初始化，先点「初始化环境」解压内置 rootfs。\n" +
                "当前退回本机 shell，仅用于验证界面与命令通道。\n")
            val sess = TerminalSession(
                onOutput = { runOnUiThread { appendOutput(it) } },
                onExit = { code -> runOnUiThread { appendOutput("\n[进程退出 code=$code]\n") } }
            )
            session = sess
            // 提示符带 [host] 前缀，避免和容器内的 # 混淆
            sess.start(
                listOf("/system/bin/sh", "-i"),
                env = mapOf("PS1" to "[host] # ", "ENV" to "/dev/null"),
                cwd = filesDir
            )
            refreshStatus()
            return
        }

        engineAttempt++
        noOutputSinceLaunch = true
        launchBaseLength = terminalText.length

        val sess = TerminalSession(
            onOutput = { runOnUiThread { appendOutput(it) } },
            onExit = { code ->
                runOnUiThread {
                    appendOutput("\n[进程退出 code=$code]\n")
                    val produced = terminalText.length - launchBaseLength
                    val silent = noOutputSinceLaunch || produced < 8
                    // 只有"啥都没跑出来"才值得换引擎；已经进过 shell 就别覆盖
                    val canFallback = engineAttempt == 1 && manager.isProotNextReady() && silent
                    if (canFallback) {
                        appendOutput("［重试］经典引擎退出，改用它内置的 proot-next 再试一次…\n")
                        launchWithEngine(useNext = true)
                    } else if (!silent) {
                        appendOutput("［提示］容器进程已结束，可再点「启动容器」重进。\n")
                    } else if (code != 0) {
                        appendOutput("若报 permission denied / exec 失败，请把上面几行报错发到 Issues。\n")
                    }
                    refreshStatus()
                }
            }
        )
        session = sess
        sess.start(manager.buildLaunchCommand(useNext), manager.prootEnv(cacheDir))
        appendOutput(PROMPT)
        refreshStatus()
    }

    private fun sendCommand() {
        val cmd = commandInput.text.toString().trim()
        if (cmd.isEmpty()) return
        // 还没启动任何容器时，自动进安全的模拟容器，避免敲了没反应
        if (!simMode && session?.isRunning != true) {
            startSim()
            appendOutput("［提示］尚未启动容器，已自动进入模拟模式；想跑真容器请点上面按钮。\n\n")
        }
        appendOutput(cmd + "\n")
        if (simMode) {
            val v = virtual ?: VirtualShell(this).also { virtual = it }
            val out = v.exec(cmd)
            if (out.isNotEmpty()) appendOutput(out)
            if (out == "\u000C") terminalText.setLength(0)
            appendOutput(PROMPT)
        } else {
            session?.sendLine(cmd)
        }
        commandInput.setText("")
    }

    private fun stopSession() {
        if (loadingMask.visibility == View.VISIBLE) hideLoading()
        if (simMode) {
            simMode = false
            appendOutput("\n［模拟容器已停止］\n")
        }
        session?.stop()
        session = null
    }

    @Volatile
    private var renderPending = false
    private val renderRunnable = Runnable {
        renderPending = false
        terminalView.text = terminalText.toString()
        scrollView.post { scrollView.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    /**
     * 追加输出。
     * 每来一行就 toString() + 全量 setText 是 O(n²)：apk add 刷几百行就卡到 ANR。
     * 这里把 50ms 内的多行合并成一次渲染，数据仍然逐行进 terminalText。
     */
    private fun appendOutput(text: String) {
        if (text.isNotBlank()) {
            noOutputSinceLaunch = false
            LogStore.log("term", text.trimEnd())
        }
        terminalText.append(text)
        if (terminalText.length > 200_000) {
            terminalText.delete(0, terminalText.length - 100_000)
        }
        if (!renderPending) {
            renderPending = true
            terminalView.postDelayed(renderRunnable, 50)
        }
    }

    override fun onDestroy() {
        stopSession()
        super.onDestroy()
    }
}
