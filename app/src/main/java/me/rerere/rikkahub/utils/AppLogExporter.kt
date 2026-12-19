package me.rerere.rikkahub.utils

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import me.rerere.rikkahub.BuildConfig
import java.io.File

private const val TAG = "AppLogExporter"

/**
 * 运行时日志导出（lyfclaw 同步问题排查用，2026-12-19）。
 *
 * 读自己进程的 logcat 缓冲（`--pid` 过滤本应用，无需 READ_LOGS 权限），按 tag
 * 白名单筛出同步链路日志，落到 cache 目录后用系统分享面板发出。
 *
 * - 白名单按需扩：ChatService（同步/合并/对账）、LyfclawPushMgr（订阅）、
 *   LyfclawChatService（HTTP/SSE）；
 * - 分享底座复用 [FileProvider]（cache-path 已在 file_paths.xml 声明）；
 * - logcat 读不到（厂商 ROM 限制等）时输出提示行而不是静默空文件——
 *   排查时「日志为什么是空的」本身要可见。
 */
object AppLogExporter {
    private val TAG_PREFIXES = listOf(
        "ChatService",
        "LyfclawPushMgr",
        "LyfclawChatService",
        "CrashHandler",
        "AppLogExporter",
    )
    private const val MAX_LINES = 8000

    fun export(context: Context): File? {
        return runCatching { collect(context) }.getOrElse { e ->
            Log.w(TAG, "导出失败: ${e.message}")
            null
        }
    }

    fun share(context: Context) {
        val file = export(context) ?: run {
            android.widget.Toast.makeText(context, "日志导出失败", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "分享应用日志"))
    }

    private fun collect(context: Context): File {
        val pid = android.os.Process.myPid()
        val process = Runtime.getRuntime().exec(
            arrayOf("logcat", "-d", "--pid=$pid", "-v", "time", "*:I")
        )
        val lines = process.inputStream.bufferedReader().useLines { seq ->
            seq.filter { line -> TAG_PREFIXES.any { p -> lineContains(line, p) } }
                .toList()
        }
        process.waitFor()
        val selected = lines.takeLast(MAX_LINES)
        val outDir = File(context.cacheDir, "logs").apply { mkdirs() }
        // 只保留最新一份，避免 cache 堆积
        outDir.listFiles()?.forEach { it.delete() }
        val file = File(outDir, "rikkahub-log-${System.currentTimeMillis()}.txt")
        file.bufferedWriter().use { w ->
            w.appendLine("# rikkahub ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) / ${android.os.Build.MODEL} / Android ${android.os.Build.VERSION.RELEASE}")
            w.appendLine("# 导出时间: ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())} / 总行数: ${selected.size}${if (lines.size > MAX_LINES) "（截取最后 $MAX_LINES 行，原 ${lines.size}）" else ""}")
            w.appendLine("# tag 白名单: ${TAG_PREFIXES.joinToString()}")
            if (selected.isEmpty()) {
                w.appendLine("#（未捕获到白名单日志：可能进程刚重启，或该 ROM 禁止自读 logcat）")
            }
            selected.forEach(w::appendLine)
        }
        return file
    }

    private fun lineContains(line: String, tag: String): Boolean {
        // 行形如 "12-19 08:00:00.000 I/ChatService( 1234): …"；用 "/" 后、 "(" 前的段精确匹配 tag。
        val idx = line.indexOf('/')
        if (idx < 0) return false
        val rest = line.substring(idx + 1)
        val tagPart = rest.substringBefore('(').trim()
        return tagPart == tag
    }
}
