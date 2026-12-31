package com.meixu6693.dshdeck.harness

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.meixu6693.dshdeck.BuildConfig
import java.io.File
import java.util.ArrayDeque
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 持久化诊断日志。
 *
 * logcat 的环形缓冲在真机上几秒就被系统日志冲掉，MCP/手机控制这类跨分钟的问题
 * 什么都留不下。这里把关键事件追加到 `Android/data/<pkg>/files/logs/`，adb 可直接拉取；
 * 单个文件超过 1 MB 轮转一份 .1。
 */
object DeckLog {
    private const val MAX_BYTES = 1_000_000L
    private val lock = Any()

    // Only fixed events, enum values, durations and error classes belong here.
    // The existing raw runtime and phone files can contain private data and are never attached.
    private val started = SystemClock.elapsedRealtime()
    private val recent = ArrayDeque<String>(200)

    internal fun event(summary: String) {
        synchronized(recent) {
            if (recent.size == 200) recent.removeFirst()
            recent.addLast("+${SystemClock.elapsedRealtime() - started}ms ${summary.take(160)}")
        }
    }

    /** Stage changes only. Do not record prompts, decisions, text, tokens or session IDs. */
    internal fun overlay(stage: String) {
        event(stage)
        Log.i("DeckApprovals", stage)
    }

    internal fun feedback(context: Context): String = buildString {
        appendLine("Deck ${BuildConfig.VERSION_NAME} commit=${BuildConfig.GIT_HASH} Android API=${Build.VERSION.SDK_INT}")
        val webViewVersion = runCatching { android.webkit.WebView.getCurrentWebViewPackage()?.versionName }.getOrNull()
        appendLine("WebView=" + (webViewVersion?.takeIf { it.matches(Regex("[0-9.]{1,48}")) } ?: "unknown"))
        if (Build.VERSION.SDK_INT >= 30) {
            // Numeric exit reasons survive a process death. No process names, traces or descriptions.
            runCatching {
                context.getSystemService(ActivityManager::class.java)
                    ?.getHistoricalProcessExitReasons(context.packageName, 0, 3)
                    ?.forEach { appendLine("previous exit reason=${it.reason} status=${it.status}") }
            }
        }
        synchronized(recent) { recent.forEach { appendLine(it) } }
        appendLine("+${SystemClock.elapsedRealtime() - started}ms feedback")
    }

    @Volatile
    private var dir: File? = null

    fun init(context: Context) {
        if (dir != null) return
        event("app start")
        dir = runCatching {
            File(context.getExternalFilesDir(null) ?: context.filesDir, "logs").apply { mkdirs() }
        }.getOrNull()
    }

    /** 手机控制：工具调用、授权请求/答复、超时。 */
    fun phone(message: String) = write("phone.log", message)

    /** DSH 运行时 stdout/stderr：MCP 客户端错误、工具失败都从这里过。 */
    fun runtime(message: String) {
        write("runtime.log", message)
        // Keep a diagnostic code only, never DSH stdout, request payloads or URLs.
        val code = runtimeCode.find(message)?.value ?: return
        event("runtime $code")
    }

    private val runtimeCode = Regex("""\b(?:EACCES|EPERM|ENOENT|ENOSPC|ECONNREFUSED|ECONNRESET|ENOTFOUND|ETIMEDOUT|ERR_MODULE_NOT_FOUND|MODULE_NOT_FOUND|TypeError|ReferenceError|SyntaxError|RangeError)\b""")

    private fun write(name: String, message: String) {
        Log.i("DeckLog", message)
        val base = dir ?: return
        val line = stamp() + " " + Thread.currentThread().name + " " + message
        synchronized(lock) {
            runCatching {
                val file = File(base, name)
                if (file.length() > MAX_BYTES) {
                    val old = File(base, name + ".1")
                    if (old.exists()) old.delete()
                    file.renameTo(old)
                }
                file.appendText(line + "\n")
            }
        }
    }

    private fun stamp(): String =
        SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
}