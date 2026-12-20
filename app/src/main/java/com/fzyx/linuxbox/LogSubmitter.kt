package com.fzyx.linuxbox

import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 一键提交日志：把日志正文贴到匿名 paste 服务，返回可读链接。
 * 不内置任何账号或密钥，失败时由调用方回退到系统分享。
 */
object LogSubmitter {

    private const val ENDPOINT = "https://paste.rs"
    private const val OWNER = "114514010"
    private const val REPO = "linux-box"

    /** 提交到仓库 Issue，返回 issue 链接。token 需要 Issues: Read and write。 */
    fun submitIssue(token: String, title: String, body: String): String {
        val payload = org.json.JSONObject().apply {
            put("title", title)
            put("body", body)
        }.toString()
        val conn = URL("https://api.github.com/repos/$OWNER/$REPO/issues").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setRequestProperty("User-Agent", "LinuxBox/Android")
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code in 200..299) {
                return org.json.JSONObject(text).optString("html_url", "")
            }
            throw IllegalStateException("HTTP $code " + text.take(160))
        } finally {
            conn.disconnect()
        }
    }

    fun collectText(files: List<File>, limit: Int = 200_000): String {
        val sb = StringBuilder()
        sb.append("# LinuxBox 日志包\n\n")
        for (f in files) {
            sb.append("\n===== ").append(f.name).append(" =====\n")
            val body = runCatching { f.readText() }.getOrDefault("(读取失败)")
            sb.append(body.take(limit))
            if (body.length > limit) sb.append("\n…(截断)")
            sb.append('\n')
        }
        val s = sb.toString()
        return if (s.length > limit) s.take(limit) else s
    }

    /** 阻塞调用，必须在子线程执行。成功返回链接。 */
    fun submit(text: String): String {
        val conn = URL(ENDPOINT).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 25_000
            conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            conn.setRequestProperty("User-Agent", "LinuxBox/Android")
            conn.outputStream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }?.trim().orEmpty()
            if (code in 200..299 && body.startsWith("http")) return body
            throw IllegalStateException("HTTP $code ${body.take(120)}")
        } finally {
            conn.disconnect()
        }
    }
}
