package com.meixu6693.dshdeck.webshell

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Base64
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.harness.DeckLog
import com.meixu6693.dshdeck.about.ui.Licenses
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Shared by the local and remote DSH settings. Files never become web file URLs.
 * Pickers, drafts and replies belong to one committed document. */
internal class DeckDevicePanel(private val activity: ComponentActivity, private val remote: Boolean) {
    private val directories by lazy { DeviceDirectories(activity.applicationContext) }
    private val uploader by lazy { FeedbackUploader() }
    private val resolver get() = activity.contentResolver
    private val attachments = linkedMapOf<String, Attachment>()
    private var draft: Draft? = null
    private var owner: WebView? = null
    private var current: Request? = null
    private var script: ScriptHandler? = null
    private var choosing: CompletableDeferred<List<Uri>>? = null

    private data class Draft(val message: String, val session: String, val ids: List<String>, val appLogs: Boolean, val configHash: String?, val key: UUID)
    private data class Attachment(val uri: Uri, val name: String, val size: Long?)
    private class Request(
        val id: Int,
        val action: String,
        val port: JavaScriptReplyProxy,
        val active: () -> Boolean,
    ) {
        var job: Job? = null
        val chunks = ArrayBlockingQueue<String>(1)
        fun reply(result: JSONObject) {
            if (active()) runCatching { port.postMessage(result.put("id", id).toString()) }
        }
    }

    private fun picked(result: List<Uri>) {
        val waiting = choosing
        choosing = null
        waiting?.complete(result)
    }
    private val pickTree = activity.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        picked(listOfNotNull(it))
    }
    private val pickFiles = activity.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        picked(it)
    }
    private val storageAccess = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        picked(emptyList())
    }

    private suspend fun choose(start: () -> Unit): List<Uri> {
        if (choosing != null) throw FeedbackError("请先完成上一次选择。")
        val result = CompletableDeferred<List<Uri>>()
        choosing = result
        try { start() } catch (_: Exception) {
            choosing = null
            throw FeedbackError("无法打开系统选择器。")
        }
        return result.await()
    }

    fun install(view: WebView, origin: String, active: () -> Boolean) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        owner?.let(::revoke)
        if (owner === view) script?.remove()
        owner = view
        script = installPort(view, origin, { this }, local = !remote, active = active)
    }

    fun bind(view: WebView) {
        if (owner !== view) {
            owner?.let(::detach)
            owner = view
        }
    }

    companion object {
        // A process-owned remote document retains the port, never the Activity
        // that happened to be attached when the document was created.
        fun installPort(view: WebView, origin: String, resolve: () -> DeckDevicePanel?, local: Boolean = false, active: () -> Boolean): ScriptHandler {
            val name = "DeckDevicePanelPort"
            val key = UUID.randomUUID().toString()
            WebViewCompat.removeWebMessageListener(view, name)
            WebViewCompat.addWebMessageListener(view, name, setOf(origin)) { source, msg, from, main, reply ->
                val panel = resolve() ?: return@addWebMessageListener
                if (source !== view || panel.owner !== view || !main || from.toString().trimEnd('/') != origin || !active()) {
                    return@addWebMessageListener
                }
                val raw = runCatching { msg.data }.getOrNull() ?: return@addWebMessageListener
                if (!raw.startsWith(key) || raw.length > 160_000) return@addWebMessageListener
                val request = runCatching { JSONObject(raw.substring(key.length)) }.getOrNull()
                    ?: return@addWebMessageListener
                panel.handle(view, request, reply, active)
            }
            val js = view.context.assets.open("webshell/device-panel.js").bufferedReader().use { it.readText() }
            val source = if (local) "local" else "remote"
            val script = js.replace("__DECK_PANEL_KEY__", key).replace("__DECK_CONFIG_SOURCE__", source)
            return WebViewCompat.addDocumentStartJavaScript(view, script, setOf(origin))
        }

    }

    private fun handle(view: WebView, request: JSONObject, reply: JavaScriptReplyProxy, active: () -> Boolean) {
        val id = request.optInt("id", -1)
        val action = request.optString("action")
        if (action == "chunk") {
            current?.takeIf { it.id == id && it.action == "submit" && it.port === reply }
                ?.chunks?.offer(request.optString("data", "!"))
            return
        }
        val next = Request(id, action, reply) { owner === view && active() }
        if (action == "discard") {
            discard()
            next.reply(JSONObject())
            return
        }
        if (current != null) {
            next.reply(JSONObject().put("error", "上次操作尚未完成。"))
            return
        }
        current = next
        next.job = activity.lifecycleScope.launch {
            try {
                val data = request.optJSONObject("data") ?: JSONObject()
                val value = perform(next, data)
                if (current === next) next.reply(JSONObject().put("value", value))
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                if (action in listOf("permission", "add", "edit", "directories", "submit", "pick")) {
                    DeckLog.event("panel $action failed ${failure.javaClass.simpleName}")
                }
                val error = when {
                    failure is FeedbackError -> failure.message
                    action == "about" -> "无法读取应用信息。"
                    action == "add" -> "请选择手机内部存储中尚未添加的子目录。"
                    action == "edit" -> "无法保存，请检查名称、存储权限和目录是否重叠。"
                    action == "submit" -> "无法打包反馈，请检查可用空间和附件。"
                    action == "pick" -> "无法读取文件，请重新选择。"
                    else -> "无法更新手机目录，请重试。"
                }
                if (current === next) next.reply(JSONObject().put("error", error))
            } finally {
                if (current === next) current = null
            }
        }
    }

    fun revoke(view: WebView) {
        if (view !== owner) return
        current?.job?.cancel()
        current = null
        attachments.clear()
        draft = null
    }

    fun detach(view: WebView) {
        if (owner !== view) return
        revoke(view)
        script?.remove()
        script = null
        owner = null
    }

    private fun discard() {
        val pending = current
        if (pending != null && pending.action in listOf("pick", "removeFile", "submit")) {
            pending.job?.cancel()
            current = null
            pending.reply(JSONObject().put("error", "已取消"))
        }
        attachments.clear()
        draft = null
    }

    private suspend fun perform(request: Request, data: JSONObject): JSONObject {
        when (request.action) {
            "submit" -> return submit(request, data)
            "about" -> return withContext(Dispatchers.IO) {
                val icon = activity.resources.openRawResource(R.drawable.deck_launcher_art).use { it.readBytes() }
                val entries = JSONArray()
                Licenses.ENTRIES.drop(1).forEach { entry ->
                    entries.put(JSONObject().put("name", entry.name).put("license", entry.license).put("note", entry.note))
                }
                // Only public build information. The installation ID stays outside WebView.
                JSONObject().put("logo", Base64.encodeToString(icon, Base64.NO_WRAP))
                    .put("commit", BuildConfig.GIT_HASH).put("changes", BuildConfig.DECK_CHANGES)
                    .put("license", Licenses.ENTRIES.first().license)
                    .put("licenseText", activity.assets.open("licenses/MPL-2.0.txt").bufferedReader().use { it.readText() })
                    .put("components", entries)
            }
            "removeFile" -> {
                attachments.remove(data.getString("id"))
                return selected()
            }
            "pick" -> {
                val uris = choose { pickFiles.launch(arrayOf("*/*")) }
                    .distinct().filterNot { uri -> attachments.values.any { it.uri == uri } }
                if (attachments.size + uris.size > 16) throw FeedbackError("一次最多添加 16 个文件。")
                val info = withContext(Dispatchers.IO) { uris.map(::attachment) }
                if (current === request) info.forEach { attachments[UUID.randomUUID().toString()] = it }
                return selected()
            }
            else -> Unit
        }
        // Feedback file picking is available on both hosts. Only local DSH manages mounts.
        if (remote) throw FeedbackError("远程连接不支持管理本地文件")
        when (request.action) {
            "permission" -> choose {
                try {
                    storageAccess.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.fromParts("package", activity.packageName, null)))
                } catch (_: ActivityNotFoundException) {
                    storageAccess.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
            "add" -> {
                if (!directories.hasAccess) throw FeedbackError("请先开启管理所有文件权限。")
                val uri = choose { pickTree.launch(null) }.singleOrNull()
                if (uri != null && current === request && request.active() && directories.hasAccess) {
                    withContext(Dispatchers.IO) { directories.add(uri) }
                }
            }
            "edit" -> withContext(Dispatchers.IO) { directories.edit(data) }
            "remove" -> withContext(Dispatchers.IO) { directories.remove(data.getString("path")) }
            "directories", "retry" -> Unit
            else -> throw IllegalArgumentException()
        }
        return withContext(Dispatchers.IO) { directories.state(request.action == "retry") }
    }

    private fun attachment(uri: Uri): Attachment {
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank() &&
            uri.authority?.substringAfterLast('@')?.startsWith(activity.packageName + ".") != true)
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        resolver.query(uri, columns, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val name = cursor.getColumnIndex(columns[0]).takeIf { it >= 0 }?.let(cursor::getString)
                val size = cursor.getColumnIndex(columns[1]).takeIf { it >= 0 && !cursor.isNull(it) }
                    ?.let(cursor::getLong)?.takeIf { it >= 0 }
                return Attachment(uri, FeedbackArchive.filename(name.orEmpty()), size)
            }
        }
        return Attachment(uri, "attachment", null)
    }

    private fun selected() = JSONObject().put("files", JSONArray().also { list ->
        attachments.forEach { (id, file) ->
            list.put(JSONObject().put("id", id).put("name", file.name).put("size", file.size))
        }
    })

    private suspend fun submit(request: Request, data: JSONObject): JSONObject {
        val message = data.getString("message")
        val session = data.optString("session")
        require(message.isNotBlank() && message.length <= 12000 && session.length <= 512)
        val ids = data.getJSONArray("files").let { files -> (0 until files.length()).map(files::getString) }
        require(ids.distinct() == ids && ids.size <= 16)
        val files = ids.map { id ->
            val entry = attachments[id] ?: throw FeedbackError("附件已失效，请重新选择。")
            FeedbackFile(entry.name) { resolver.openInputStream(entry.uri) ?: throw IOException() }
        }
        // Old plugins have no disclosure or switch. Only a checked control includes diagnostics.
        val appLogs = data.opt("appLogs") == true
        // An older plugin has no disclosure. A remote page cannot request the local profile.
        val source = data.optString("configSource")
        val config = when {
            source.isEmpty() -> null
            source == "local" && !remote -> try {
                withContext(Dispatchers.IO) { WebSettingsDocument.export(activity.applicationContext).decodeToString() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                throw FeedbackError("无法读取 cordis.patch.yml，请重试或取消附加 DSH 配置摘要。")
            }
            source == "remote" && remote -> data.getString("remoteConfig")
            else -> throw FeedbackError("配置来源已变化，请重新打开反馈。")
        }
        if (request !== current || !request.active()) throw CancellationException()
        val configHash = config?.let {
            Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(it.encodeToByteArray()), Base64.NO_WRAP)
        }
        val input = draft?.takeIf {
            it.message == message && it.session == session && it.ids == ids &&
                it.appLogs == appLogs && it.configHash == configHash
        } ?: Draft(message, session, ids, appLogs, configHash, UUID.randomUUID()).also { draft = it }
        val output = File.createTempFile("deck-report-", ".zip", activity.cacheDir)
        try {
            val stream = if (session.isNotEmpty()) ExportStream(request) else null
            runInterruptible(Dispatchers.IO) {
                val diagnostics = if (appLogs) buildString {
                    append(DeckLog.feedback(activity.applicationContext))
                    val errors = data.optJSONArray("webErrors") ?: return@buildString
                    for (index in 0 until minOf(errors.length(), 24)) {
                        val row = errors.optJSONObject(index) ?: continue
                        FeedbackArchive.webEvent(row.optLong("ms", -1), row.optString("entry"))?.let { appendLine(it) }
                    }
                } else null
                FeedbackArchive.write(output, message, BuildConfig.VERSION_NAME, remote, stream, files, session, diagnostics, config)
            }
            if (request !== current || !request.active()) throw CancellationException()
            request.reply(JSONObject().put("packed", true))
            val id = uploader.send(output, input.key)
            attachments.clear()
            draft = null
            return JSONObject().put("id", id)
        } finally {
            output.delete()
        }
    }

    private inner class ExportStream(private val request: Request) : InputStream() {
        private var bytes = ByteArray(0)
        private var offset = 0
        private val one = ByteArray(1)
        override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255

        override fun read(dest: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (offset == bytes.size) {
                activity.runOnUiThread {
                    if (current === request && request.active()) request.reply(JSONObject().put("pull", true))
                    else request.chunks.offer("!")
                }
                val next = request.chunks.poll(60, TimeUnit.SECONDS) ?: throw IOException()
                if (next.isEmpty()) return -1
                if (next == "!" || next.length > 65536) throw IOException()
                bytes = Base64.decode(next, Base64.NO_WRAP)
                if (bytes.isEmpty()) throw IOException()
                offset = 0
            }
            val amount = minOf(len, bytes.size - offset)
            bytes.copyInto(dest, off, offset, offset + amount)
            offset += amount
            return amount
        }
    }
}
