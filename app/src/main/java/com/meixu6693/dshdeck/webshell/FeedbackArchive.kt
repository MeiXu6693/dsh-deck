package com.meixu6693.dshdeck.webshell

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal class FeedbackError(message: String) : IOException(message)

internal data class FeedbackFile(val name: String, val open: () -> InputStream)

/** Consume only the first root log in DSH's streaming ZIP. Neither the attachment
 * store nor a subagent's log is implicitly shared with the developer. */
internal object FeedbackArchive {
    const val LIMIT = 25L * 1024 * 1024
    private val rootLog = Regex("""session(?:\.v[1-9]\d*)?\.jsonl""")
    private val unsafe = Regex("""[\p{Cntrl}/\\:\p{Cf}]""")
    private const val LOG_ERROR = "无法读取所选会话的完整日志，请重试或不附会话。"
    private const val TOO_LARGE = "反馈压缩后超过 25 MiB，请减少附件或不附会话。"

    private const val FRAME = "(?:models|deck|plugin|asset|unknown):[0-9]{1,7}:[0-9]{1,7}"
    private val webEntry = Regex(
        "(?:script|resource|promise|console|boundary|blank) (?:models|settings|deck|other) " +
            "(?:Error|TypeError|RangeError|ReferenceError|SyntaxError|URIError|EvalError|AggregateError|DOMException) " +
            "(?:react-[0-9]{1,4}|property|call|iterate|undefined|recursion|hooks|parse|unknown) $FRAME(?:>$FRAME){0,3}"
    )

    // The document never supplies free-form log lines, including on remote connections.
    fun webEvent(ms: Long, entry: String): String? =
        if (ms in 0..Int.MAX_VALUE.toLong() && entry.length <= 160 && webEntry.matches(entry))
            "web +${ms}ms $entry" else null

    internal fun filename(name: String) = name.replace(unsafe, "_")
        .trim(' ', '.').take(180).ifBlank { "attachment" }

    fun write(
        target: File,
        message: String,
        version: String,
        remote: Boolean,
        session: InputStream?,
        files: List<FeedbackFile>,
        sessionId: String = "",
        diagnostics: String? = null,
        configText: String? = null,
    ) {
        require((session == null) == sessionId.isEmpty())
        val report = buildJsonObject {
            // The inbox already presents the summary as part of the message.
            // Append after the description length check, preserving YAML whitespace and comments.
            put("message", if (configText == null) message else buildString {
                append(message).append("\n\n")
                appendLine(if (remote) "远程 DSH 用户配置（主机已遮盖声明的敏感字段）" else "本机 DSH 配置原文（cordis.patch.yml）")
                append(configText.ifEmpty { "（配置为空或尚未创建）" })
            })
            put("deck", version)
            put("mode", if (remote) "remote" else "local")
            put("session", session != null)
            put("files", files.size)
            put("appLogs", diagnostics != null)
        }
        target.outputStream().buffered().use { output ->
            ZipOutputStream(Limited(output)).use { zip ->
                zip.putNextEntry(ZipEntry("feedback.json"))
                zip.write(report.toString().encodeToByteArray())
                zip.closeEntry()
                if (diagnostics != null) {
                    zip.putNextEntry(ZipEntry("app/diagnostics.log"))
                    zip.write(diagnostics.encodeToByteArray())
                    zip.closeEntry()
                }
                if (session != null) {
                    try {
                        ZipInputStream(session).use { incoming ->
                            val first = incoming.nextEntry ?: throw FeedbackError(LOG_ERROR)
                            if (!rootLog.matches(first.name)) throw FeedbackError(LOG_ERROR)
                            zip.putNextEntry(ZipEntry("session/" + first.name))
                            // Read through end of entry to verify the CRC, never decode/re-encode the JSONL.
                            copySession(incoming.buffered(), zip, sessionId)
                            zip.closeEntry()
                        }
                    } catch (e: FeedbackError) {
                        throw e
                    } catch (_: IOException) {
                        throw FeedbackError(LOG_ERROR)
                    }
                }
                files.forEachIndexed { index, file ->
                    val name = filename(file.name)
                    zip.putNextEntry(ZipEntry("attachments/${index + 1}/$name"))
                    try {
                        file.open().use { it.copyTo(zip) }
                    } catch (e: FeedbackError) {
                        throw e
                    } catch (_: IOException) {
                        throw FeedbackError("无法完整读取「$name」，请重新选择。")
                    }
                    zip.closeEntry()
                }
            }
        }
    }

    // DSH's first JSONL record identifies the export. Write the original bytes,
    // including the line ending, rather than reserializing the parsed record.
    private fun copySession(input: InputStream, zip: ZipOutputStream, sessionId: String) {
        val header = ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte < 0 || header.size() >= 1024 * 1024) throw FeedbackError(LOG_ERROR)
            header.write(byte)
            if (byte == 10) break
        }
        val expected = runCatching {
            val row = Json.parseToJsonElement(header.toByteArray().decodeToString(throwOnInvalidSequence = true)).jsonObject
            row["type"]?.jsonPrimitive?.content == "session" && row["id"]?.jsonPrimitive?.content == sessionId
        }.getOrDefault(false)
        if (!expected) throw FeedbackError("导出的会话与所选会话不符，请重新选择。")
        header.writeTo(zip)
        input.copyTo(zip)
    }

    private class Limited(private val output: OutputStream) : OutputStream() {
        private var count = 0L
        override fun write(b: Int) {
            if (++count > LIMIT) throw FeedbackError(TOO_LARGE)
            output.write(b)
        }
        override fun write(b: ByteArray, off: Int, len: Int) {
            count += len
            if (count > LIMIT) throw FeedbackError(TOO_LARGE)
            output.write(b, off, len)
        }
    }
}
