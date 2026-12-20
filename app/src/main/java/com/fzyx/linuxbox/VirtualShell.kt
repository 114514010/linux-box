package com.fzyx.linuxbox

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 模拟容器：完全在 App 内存里模拟一个 Alpine 环境的 shell。
 *
 * 不启动任何子进程、不碰真实文件系统、不调用 proot，
 * 因此任何命令（包括 rm -rf /、dd、mkfs）都不会对设备产生实际影响。
 * 文件树来自内置 assets/shell_tree.txt（由真实 rootfs 清单生成）。
 */
class VirtualShell(private val ctx: Context) {

    private class Node(val type: Char, val size: Long, val target: String)

    private val nodes = HashMap<String, Node>()
    private var cwd = "/root"

    private val mockFiles = mapOf(
        "/etc/os-release" to "NAME=\"Alpine Linux\"\nID=alpine\nVERSION_ID=3.21.0\nPRETTY_NAME=\"Alpine Linux v3.21\"\nHOME_URL=\"https://alpinelinux.org/\"\n",
        "/etc/alpine-release" to "3.21.0\n",
        "/etc/hostname" to "linuxbox\n",
        "/etc/hosts" to "127.0.0.1\tlocalhost linuxbox\n::1\t\tlocalhost\n",
        "/etc/passwd" to "root:x:0:0:root:/root:/bin/sh\nbin:x:1:1:bin:/bin:/sbin/nologin\nnobody:x:65534:65534:nobody:/:/sbin/nologin\n",
        "/etc/group" to "root:x:0:root\nbin:x:1:root,bin\nwheel:x:10:root\nnobody:x:65534:\n",
        "/etc/fstab" to "/dev/cdrom\t/media/cdrom\tauto\tro,noauto\t0 0\n",
        "/proc/version" to "Linux version 6.1.75-android14 (build@linuxbox) (aarch64) #1 SMP PREEMPT\n",
        "/proc/cpuinfo" to "processor\t: 0\nBogoMIPS\t: 38.40\nCPU implementer\t: 0x41\nCPU architecture: 8\nCPU variant\t: 0x0\nCPU part\t: 0xd0d\nCPU revision\t: 0\n\nprocessor\t: 1\nBogoMIPS\t: 38.40\nCPU implementer\t: 0x41\nCPU architecture: 8\n",
        "/proc/meminfo" to "MemTotal:        7712344 kB\nMemFree:         3204112 kB\nMemAvailable:    5102224 kB\nBuffers:           88216 kB\nCached:          2001120 kB\nSwapTotal:             0 kB\nSwapFree:              0 kB\n"
    )

    init {
        load()
    }

    private fun load() {
        val lines = runCatching {
            ctx.assets.open("shell_tree.txt").bufferedReader().readLines()
        }.getOrDefault(emptyList())
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val parts = line.split(' ')
            if (parts.size < 2) continue
            val path = parts[1]
            when (parts[0]) {
                "D" -> nodes[path] = Node('D', 0, "")
                "F" -> nodes[path] = Node('F', parts.getOrNull(2)?.toLongOrNull() ?: 0, "")
                "L" -> nodes[path] = Node('L', 0, parts.getOrNull(2) ?: "")
            }
            ensureParents(path)
        }
        if (nodes["/root"] == null) nodes["/root"] = Node('D', 0, "")
        if (nodes["/"] == null) nodes["/"] = Node('D', 0, "")
    }

    /** 补全中间目录，保证 cd / ls 能逐级走进任何已列出的路径。 */
    private fun ensureParents(path: String) {
        var p = path
        while (true) {
            val idx = p.lastIndexOf('/')
            if (idx <= 0) break
            p = p.substring(0, idx)
            if (p.isEmpty()) break
            if (nodes[p] == null) nodes[p] = Node('D', 0, "")
        }
        if (nodes["/"] == null) nodes["/"] = Node('D', 0, "")
    }

    fun exec(raw: String): String {
        val line = raw.trim()
        if (line.isEmpty()) return ""
        val tokens = tokenize(line)
        if (tokens.isEmpty()) return ""
        val cmd = tokens[0]
        val args = tokens.drop(1)
        return when (cmd) {
            "help" -> HELP
            "pwd" -> "$cwd\n"
            "cd" -> cd(args)
            "ls" -> ls(args)
            "cat" -> cat(args)
            "echo" -> echo(args)
            "whoami" -> "root\n"
            "id" -> "uid=0(root) gid=0(root) groups=0(root)\n"
            "uname" -> uname(args)
            "date" -> date()
            "df" -> df()
            "free" -> free()
            "ps" -> ps()
            "mkdir" -> mkdir(args)
            "touch" -> touch(args)
            "rm" -> rm(args)
            "clear" -> "\u000C"
            "exit", "logout" -> "（模拟容器：不会真的退出，可继续敲命令）\n"
            "apk", "mount", "su", "sudo", "reboot", "poweroff", "shutdown", "dd", "mkfs", "chroot" ->
                "sh: $cmd: 模拟容器中不执行（真实环境里同样被拦）\n"
            else -> "sh: $cmd: not found\n"
        }
    }

    private fun tokenize(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var quote = ' '
        for (ch in line) {
            when {
                quote != ' ' -> if (ch == quote) quote = ' ' else sb.append(ch)
                ch == '"' || ch == '\'' -> quote = ch
                ch == ' ' || ch == '\t' -> {
                    if (sb.isNotEmpty()) { out.add(sb.toString()); sb.clear() }
                }
                else -> sb.append(ch)
            }
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    private fun normalize(p: String): String {
        val base = if (p.startsWith("/")) p else if (p.startsWith("~")) p.replaceFirst("~", "/root") else "$cwd/$p"
        val stack = ArrayList<String>()
        for (seg in base.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
                else -> stack.add(seg)
            }
        }
        return "/" + stack.joinToString("/")
    }

    private fun cd(args: List<String>): String {
        val target = normalize(args.firstOrNull() ?: "/root")
        val node = nodes[target] ?: return "sh: cd: can't cd to ${args.firstOrNull()}: No such file or directory\n"
        if (node.type != 'D') return "sh: cd: can't cd to ${args.firstOrNull()}: Not a directory\n"
        cwd = target
        return ""
    }

    private fun childrenOf(path: String): List<Pair<String, Node>> {
        val prefix = if (path == "/") "/" else "$path/"
        return nodes.entries
            .filter { it.key != path && it.key.startsWith(prefix) }
            .filter { !it.key.substring(prefix.length).contains('/') }
            .map { it.key.substring(prefix.length) to it.value }
            .sortedBy { it.first }
    }

    private fun ls(args: List<String>): String {
        val flags = args.filter { it.startsWith("-") }.joinToString("")
        val target = normalize(args.firstOrNull { !it.startsWith("-") } ?: cwd)
        val node = nodes[target] ?: return "ls: $target: No such file or directory\n"
        if (node.type != 'D') return target.substringAfterLast('/') + "\n"
        val items = childrenOf(target).let {
            if ('a' in flags) it else it.filter { (n, _) -> !n.startsWith(".") }
        }
        val sb = StringBuilder()
        if ('l' in flags) {
            if ('a' in flags) sb.append("total ${items.size * 4}\n")
            for ((name, n) in items) {
                val perm = when (n.type) {
                    'D' -> "drwxr-xr-x"
                    'L' -> "lrwxrwxrwx"
                    else -> "-rw-r--r--"
                }
                val size = if (n.type == 'L') "${n.target.length}".padStart(6) else n.size.toString().padStart(6)
                val suffix = if (n.type == 'L') " -> ${n.target}" else ""
                sb.append("$perm    1 root     root $size ${name.padEnd(18)}$suffix\n")
            }
        } else {
            var col = 0
            for ((name, _) in items) {
                sb.append(name.padEnd(18))
                if (++col % 4 == 0) sb.append('\n')
            }
            if (col % 4 != 0) sb.append('\n')
        }
        return sb.toString()
    }

    private fun cat(args: List<String>): String {
        if (args.isEmpty()) return "cat: 需要文件名\n"
        val sb = StringBuilder()
        for (a in args) {
            val p = normalize(a)
            val node = nodes[p]
            if (node == null) {
                sb.append("cat: $a: No such file or directory\n")
                continue
            }
            if (node.type == 'D') {
                sb.append("cat: $a: Is a directory\n")
                continue
            }
            val mock = mockFiles[p]
            if (mock != null) sb.append(mock)
            else sb.append("（模拟容器未加载文件内容：$p，${node.size} 字节）\n")
        }
        return sb.toString()
    }

    private fun echo(args: List<String>): String = args.joinToString(" ").let {
        when (it) {
            "\$SHELL" -> "/bin/sh\n"
            "\$USER", "\$LOGNAME" -> "root\n"
            "\$HOME" -> "/root\n"
            "\$PATH" -> "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\n"
            else -> it + "\n"
        }
    }

    private fun uname(args: List<String>): String {
        val all = args.any { it == "-a" || it == "--all" }
        return if (all) "Linux linuxbox 6.1.75-android14 #1 SMP PREEMPT aarch64 GNU/Linux\n"
        else when {
            args.contains("-r") -> "6.1.75-android14\n"
            args.contains("-m") -> "aarch64\n"
            args.contains("-n") -> "linuxbox\n"
            else -> "Linux\n"
        }
    }

    private fun date(): String =
        SimpleDateFormat("EEE MMM dd HH:mm:ss zzz yyyy", Locale.US).format(Date()) + "\n"

    private fun df(): String = buildString {
        append("Filesystem            Size      Used Available Use% Mounted on\n")
        append("/dev/block/vold/1      4.0G    612.0M      3.4G  15% /root/rootfs\n")
        append("tmpfs                512.0M      0.0K    512.0M   0% /dev\n")
    }

    private fun free(): String = buildString {
        append("              total        used        free      shared  buff/cache   available\n")
        append("Mem:        7531.2M      412.6M     3129.4M        0.0M      3989.2M     4982.7M\n")
        append("Swap:           0.0M         0.0M         0.0M\n")
    }

    private fun ps(): String = buildString {
        append("PID   USER     TIME  COMMAND\n")
        append("    1 root      0:00 /bin/busybox sh\n")
        append("   42 root      0:00 ps\n")
    }

    private fun mkdir(args: List<String>): String {
        val dirs = args.filter { !it.startsWith("-") }
        if (dirs.isEmpty()) return "mkdir: 需要目录名\n"
        val sb = StringBuilder()
        for (d in dirs) {
            val p = normalize(d)
            if (nodes[p] != null) { sb.append("mkdir: can't create directory '$d': File exists\n"); continue }
            nodes[p] = Node('D', 0, "")
        }
        return sb.toString()
    }

    private fun touch(args: List<String>): String {
        for (f in args.filter { !it.startsWith("-") }) {
            val p = normalize(f)
            if (nodes[p] == null) nodes[p] = Node('F', 0, "")
        }
        return ""
    }

    private fun rm(args: List<String>): String {
        val flags = args.filter { it.startsWith("-") }.joinToString("")
        val targets = args.filter { !it.startsWith("-") }
        if (targets.isEmpty()) return "rm: 需要文件名\n"
        val sb = StringBuilder()
        for (t in targets) {
            val p = normalize(t)
            if (p == "/" || p.isEmpty()) {
                sb.append("rm: 已拦截：拒绝删除根目录 /（模拟容器与真实容器都不允许）\n")
                continue
            }
            val node = nodes[p]
            if (node == null) {
                sb.append("rm: can't remove '$t': No such file or directory\n")
                continue
            }
            if (node.type == 'D' && 'r' !in flags && 'R' !in flags) {
                sb.append("rm: '$t' is a directory\n")
                continue
            }
            nodes.keys.removeAll { it == p || it.startsWith("$p/") }
        }
        return sb.toString()
    }

    private companion object {
        const val HELP = """可用命令（模拟容器，全部在本机内存中执行，不会影响设备）：
  pwd  cd  ls [-l] [-a]  cat  echo  mkdir  touch  rm [-r]
  uname [-a]  whoami  id  date  df  free  ps  clear  exit
说明：文件树来自内置 Alpine rootfs 清单；rm -rf / 会被拦截；
     apk / mount / dd 等系统级命令在此模式下一律不执行。
"""
    }
}
