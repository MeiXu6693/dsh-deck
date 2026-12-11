package com.meixu6693.dshdeck.harness

import android.content.Context
import android.util.Log
import java.io.File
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

    @Volatile
    private var dir: File? = null

    fun init(context: Context) {
        if (dir != null) return
        dir = runCatching {
            File(context.getExternalFilesDir(null) ?: context.filesDir, "logs").apply { mkdirs() }
        }.getOrNull()
    }

    /** 手机控制：工具调用、授权请求/答复、超时。 */
    fun phone(message: String) = write("phone.log", message)

    /** DSH 运行时 stdout/stderr：MCP 客户端错误、工具失败都从这里过。 */
    fun runtime(message: String) = write("runtime.log", message)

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