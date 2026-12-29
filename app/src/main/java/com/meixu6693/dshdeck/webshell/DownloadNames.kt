package com.meixu6693.dshdeck.webshell

import com.meixu6693.dshdeck.core.cap.sandbox.ShareRules
import java.net.URI
import java.net.URLDecoder

/** 系统下载和页面生成的 Blob 共用的安全文件名。 */
internal object DownloadNames {
    private const val MAX_NAME_CHARS = 80
    private const val MAX_NAME_BYTES = 200
    private const val MAX_EXT_BYTES = 20
    private const val FALLBACK = "download"

    private val FILENAME_STAR = Regex("""filename\*\s*=\s*([^']*)'[^']*'([^;]+)""", RegexOption.IGNORE_CASE)
    private val FILENAME_QUOTED = Regex("""filename\s*=\s*"((?:[^"\\]|\\.)*)"""", RegexOption.IGNORE_CASE)
    private val FILENAME_TOKEN = Regex("""filename\s*=\s*([^;\s]+)""", RegexOption.IGNORE_CASE)
    /** 控制字符、双向控制符与零宽字符:能把「exe」显示成「pdf」之类。 */
    private val UNSAFE_CHARS = Regex("[\\u0000-\\u001f\\u007f-\\u009f\\u061c\\u200b-\\u200f\\u202a-\\u202e\\u2066-\\u2069\\ufeff]")
    private val MIME_EXT = mapOf(
        "application/pdf" to "pdf", "text/csv" to "csv", "text/plain" to "txt", "application/json" to "json",
        "application/zip" to "zip", "image/png" to "png", "image/jpeg" to "jpg", "image/gif" to "gif", "image/webp" to "webp",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.ms-excel" to "xls", "application/msword" to "doc", "text/html" to "html",
    )

    /** 依次采用响应头、页面建议的 [suggested]、网址和默认名。 */
    fun fileName(contentDisposition: String?, url: String, mime: String?, suggested: String? = null): String {
        val fromHeader = contentDisposition?.let { cd ->
            FILENAME_STAR.find(cd)?.let { m ->
                val charset = m.groupValues[1].ifBlank { "UTF-8" }
                runCatching { URLDecoder.decode(m.groupValues[2].trim().replace("+", "%2B"), charset) }.getOrNull()
            } ?: FILENAME_QUOTED.find(cd)?.groupValues?.get(1)?.replace(Regex("""\\(.)"""), "$1")
                ?: FILENAME_TOKEN.find(cd)?.groupValues?.get(1)
        }
        val fromUrl = runCatching { URI(url).rawPath }.getOrNull()?.substringAfterLast('/')
            ?.let { runCatching { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrNull() }
        var name = clean(fromHeader ?: "").ifEmpty { clean(suggested ?: "") }.ifEmpty { clean(fromUrl ?: "") }.ifEmpty { FALLBACK }
        if (!name.contains('.')) MIME_EXT[mime?.substringBefore(';')?.trim()?.lowercase()]?.let { name = "$name.$it" }
        return ShareRules.fitName(
            name, MAX_NAME_BYTES, MAX_NAME_CHARS,
            maxExtensionBytes = if (name.endsWith('.')) 0 else MAX_EXT_BYTES + 1,
        ).ifEmpty { FALLBACK }
    }

    private fun clean(raw: String): String {
        // 只留最后一段:正斜杠、反斜杠都算分隔符
        val last = raw.substringAfterLast('/').substringAfterLast('\\')
        return last.replace(UNSAFE_CHARS, "").trim().trimStart('.').trim().takeUnless { it == "." || it == ".." }.orEmpty()
    }
}
