package com.meixu6693.dshdeck.chat.ui

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import com.meixu6693.dshdeck.chat.SharedDraftStore

/** 系统分享进来的内容:一段文字,或带附言的一个或多个文件;对不上、过长、非法的一律拒收。 */
internal sealed interface ShareContent {
    data class Text(val text: String) : ShareContent
    data class Files(
        val text: String,
        val uris: List<Uri>,
        val type: String?,
        val clipUris: Set<Uri>,
        val overLimit: Int = 0,
    ) : ShareContent
    data object Rejected : ShareContent
}

internal sealed interface ParsedShare<out U> {
    data class Text(val text: String) : ParsedShare<Nothing>
    data class Files<U>(
        val text: String,
        val uris: List<U>,
        val type: String?,
        val clipUris: Set<U>,
        val overLimit: Int = 0,
    ) : ParsedShare<U>
    data object Rejected : ParsedShare<Nothing>
}

internal fun isShareIntent(intent: Intent): Boolean =
    intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE ||
        intent.action == Intent.ACTION_VIEW

/**
 * EXTRA_STREAM 的形态因发送方而异:单个 URI、URI 列表、Parcelable 数组都见过。
 * 统一成列表;null 表示这个 extra 存在但内容看不懂,由调用方整单拒收。
 * 纯逻辑,单测里用字符串代替 URI。
 */
internal fun <U> normalizeStreamExtra(raw: Any?, asValue: (Any?) -> U?): List<U>? = when (raw) {
    null -> emptyList()
    is Array<*> -> raw.mapNotNull(asValue).takeIf { it.size == raw.size }
    is List<*> -> raw.mapNotNull(asValue).takeIf { it.size == raw.size }
    else -> asValue(raw)?.let { listOf(it) }
}

/** 纯逻辑解析分享字段,便于在 JVM 单测里覆盖单文件、多文件与各类异常输入。 */
internal fun <U> parseShareInput(
    multiple: Boolean,
    type: String?,
    text: String,
    streamUris: List<U>,
    clipUris: List<U>,
    clipItemCount: Int,
    malformedStream: Boolean,
    maxAttachments: Int = AttachTray.LIMIT,
): ParsedShare<U> {
    val normalizedType = type?.substringBefore(';')?.trim()?.lowercase()
    if (text.length > SharedDraftStore.MAX_TEXT_CHARS) return ParsedShare.Rejected
    if (malformedStream) return ParsedShare.Rejected
    // 发送方常把多个文件塞进 ACTION_SEND(EXTRA_STREAM 是列表),或把单个文件塞进 SEND_MULTIPLE。
    // 按实际内容判定单/多文件,不因为 action 写法不同就整单拒收。
    val multi = multiple || streamUris.size > 1 || clipUris.size > 1 || clipItemCount > 1
    if (!multi) {
        val stream = streamUris.singleOrNull()
        val clipUri = clipUris.singleOrNull()
        if (stream != null && clipUri != null && stream != clipUri) return ParsedShare.Rejected
        val uri = stream ?: clipUri
        if (uri == null) {
            return if (normalizedType != "text/plain" || text.isBlank()) ParsedShare.Rejected else ParsedShare.Text(text)
        }
        return ParsedShare.Files(text, listOf(uri), normalizedType, setOfNotNull(clipUri))
    }
    if (streamUris.isNotEmpty() && clipUris.isNotEmpty() && streamUris.toSet() != clipUris.toSet()) {
        return ParsedShare.Rejected
    }
    val allUris = (if (streamUris.isNotEmpty()) streamUris else clipUris).distinct()
    if (allUris.isEmpty()) {
        return if (normalizedType != "text/plain" || text.isBlank()) ParsedShare.Rejected else ParsedShare.Text(text)
    }
    val accepted = allUris.take(maxAttachments)
    val overLimit = (allUris.size - accepted.size).coerceAtLeast(0)
    return ParsedShare.Files(text, accepted, normalizedType, clipUris.toSet(), overLimit)
}

/** 读出分享/打开 intent 的内容;不是分享(ACTION_SEND/SEND_MULTIPLE/ACTION_VIEW)时为 null。 */
internal fun readShare(intent: Intent): ShareContent? {
    // “打开方式”把一个文件交给 Deck:和单文件分享同一条路,没有附言和剪贴内容。
    if (intent.action == Intent.ACTION_VIEW) {
        val uri = intent.data ?: return ShareContent.Rejected
        return ShareContent.Files(
            "", listOf(uri), intent.type?.substringBefore(';')?.trim()?.lowercase(), emptySet(),
        )
    }
    val multiple = when (intent.action) {
        Intent.ACTION_SEND -> false
        Intent.ACTION_SEND_MULTIPLE -> true
        else -> return null
    }
    val clip = intent.clipData
    val clipCount = clip?.itemCount ?: 0
    val clipUris = if (clip == null) emptyList() else (0 until clipCount).mapNotNull { clip.getItemAt(it).uri }
    val text = if (!multiple) {
        val item = clip?.takeIf { clipCount == 1 }?.getItemAt(0)
        (intent.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: item?.text)?.toString().orEmpty()
    } else {
        val direct = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT) }.getOrNull()?.toString()
        val list = if (direct == null) {
            runCatching { intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT) }.getOrNull()
                ?.mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }
                ?.takeIf { it.isNotEmpty() }
                ?.joinToString("\n")
        } else null
        val fromClip = if (direct == null && list == null && clip != null) {
            (0 until clipCount).mapNotNull { clip.getItemAt(it).text?.toString()?.takeIf(String::isNotBlank) }
                .takeIf { it.isNotEmpty() }
                ?.joinToString("\n")
        } else null
        direct ?: list ?: fromClip ?: ""
    }
    var malformedStream = false
    val streamUris: List<Uri> = if (!intent.hasExtra(Intent.EXTRA_STREAM)) {
        emptyList()
    } else {
        // 不按 action 猜形态:单个 Uri、Uri 列表、Parcelable 数组都收。
        val raw = runCatching { intent.extras?.get(Intent.EXTRA_STREAM) }.getOrNull()
        val parsed = raw?.let { normalizeStreamExtra(it) { value -> value as? Uri } }
        if (parsed == null) {
            malformedStream = true
            emptyList()
        } else parsed
    }
    return when (val parsed = parseShareInput(multiple, intent.type, text, streamUris, clipUris, clipCount, malformedStream)) {
        ParsedShare.Rejected -> ShareContent.Rejected
        is ParsedShare.Text -> ShareContent.Text(parsed.text)
        is ParsedShare.Files -> ShareContent.Files(parsed.text, parsed.uris, parsed.type, parsed.clipUris, parsed.overLimit)
    }
}

/** 检查分享方的读取权，避免用 Deck 的相册或文件夹权限代读任意 URI。 */
internal fun Activity.shareCanRead(intent: Intent, uri: Uri, clipUris: Set<Uri>): Boolean {
    if (uri.scheme != "content") return false
    val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    return runCatching {
        if (Build.VERSION.SDK_INT >= 35) {
            caller?.let { return@runCatching it.checkContentUriPermission(uri, read) == PackageManager.PERMISSION_GRANTED }
        }
        // 旧系统无法查询启动方，只接受带有读取标志、并且 Deck 确实有 URI 授权的内容。
        (intent.flags and read) != 0 && (uri in clipUris || intent.data == uri) &&
            checkUriPermission(uri, Process.myPid(), Process.myUid(), read) == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)
}
