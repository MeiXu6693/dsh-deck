package com.meixu6693.dshdeck.remote

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Base64
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.lifecycleScope
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.chat.ui.AttachFiles
import com.meixu6693.dshdeck.ui.components.DeckDialog
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** One visible document owns the picker result. No paths or persisted grants cross the bridge. */
internal class RemoteFiles(private val activity: RemoteActivity) {
    private class Upload(val owner: RemoteDshWeb, val callback: ValueCallback<Array<Uri>>,
        val types: Array<String>, val multiple: Boolean, val camera: Boolean)
    private class Download(val owner: RemoteDshWeb, val port: JavaScriptReplyProxy, val name: String) {
        var job: Job? = null
        var pull: CompletableDeferred<String>? = null
        fun reply(text: String) { runCatching { port.postMessage(text) } }
    }
    private var awaitingPicker = false
    private var upload by mutableStateOf<Upload?>(null)
    private var choosing by mutableStateOf(false)
    private var cameraUri: Uri? = null
    private val photos = mutableListOf<Uri>()
    private var download: Download? = null
    private fun busy() = awaitingPicker || upload != null || download != null
    private fun error() = activity.toast(activity.getString(R.string.remote_file_error))

    private val choose = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        awaitingPicker = false
        val current = upload ?: return@registerForActivityResult
        val data = result.data
        if (result.resultCode != android.app.Activity.RESULT_OK || data == null) finish(null)
        else {
            val items = buildList {
                data.data?.let { add(it) }
                data.clipData?.let { clip ->
                    for (i in 0 until minOf(clip.itemCount, 17)) clip.getItemAt(i).uri?.let { add(it) }
                }
            }.distinct()
            when {
                items.size > (if (current.multiple) 16 else 1) -> {
                    activity.toast(activity.getString(R.string.remote_file_limit))
                    finish(null)
                }
                items.isEmpty() || items.any { !document(it) } -> { error(); finish(null) }
                else -> finish(items.toTypedArray())
            }
        }
    }
    private val picture = activity.registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        awaitingPicker = false
        val uri = cameraUri
        cameraUri = null
        if (ok && uri != null && upload?.owner?.let(activity::activeWeb) == true) {
            photos.add(uri)
            finish(arrayOf(uri))
        } else {
            uri?.let { AttachFiles.discardCamera(activity, it) }
            finish(null)
        }
    }
    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        awaitingPicker = false
        if (it && upload != null) launchPicker(true) else finish(null)
    }
    private val save = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        awaitingPicker = false
        val item = download ?: return@registerForActivityResult
        if (uri == null || !document(uri) || !activity.activeWeb(item.owner)) {
            item.reply("cancel")
            download = null
        } else write(item, uri)
    }

    private fun document(uri: Uri) = uri.scheme == "content" && !uri.authority.isNullOrBlank() &&
        uri.authority?.substringAfterLast('@')?.startsWith(activity.packageName + ".") != true

    private fun finish(uris: Array<Uri>?) {
        val current = upload ?: return
        upload = null
        choosing = false
        current.callback.onReceiveValue(uris?.takeIf { activity.activeWeb(current.owner) })
    }

    private fun launchPicker(camera: Boolean) {
        val current = upload ?: return
        if (!activity.activeWeb(current.owner)) return finish(null)
        choosing = false
        awaitingPicker = true
        try {
            if (!camera) {
                choose.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = current.types.singleOrNull() ?: "*/*"
                    if (current.types.size > 1) putExtra(Intent.EXTRA_MIME_TYPES, current.types)
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, current.multiple)
                })
            } else if (activity.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                permission.launch(Manifest.permission.CAMERA)
            } else {
                val uri = AttachFiles.newCameraUri(activity)
                cameraUri = uri
                picture.launch(uri)
            }
        } catch (_: Exception) {
            awaitingPicker = false
            cameraUri?.let { AttachFiles.discardCamera(activity, it) }
            cameraUri = null
            error()
            finish(null)
        }
    }

    @Composable
    fun Dialogs() {
        val item = upload ?: return
        if (!choosing) return
        DeckDialog(
            onDismissRequest = { finish(null) },
            title = { Text(stringResource(R.string.remote_file_choose)) },
            text = { Column {
                Text(stringResource(R.string.remote_file_send, item.owner.name))
                if (item.camera) TextButton({ launchPicker(true) }) { Text(stringResource(R.string.remote_file_camera)) }
            } },
            confirmButton = { TextButton({ launchPicker(false) }) { Text(stringResource(R.string.remote_file_choose)) } },
            dismissButton = { TextButton({ finish(null) }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }

    fun attach(owner: RemoteDshWeb, origin: String) {
        val view = owner.view
        view.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(webView: WebView, callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams): Boolean {
                if (webView !== view || !activity.activeWeb(owner) || busy() ||
                    params.mode !in listOf(FileChooserParams.MODE_OPEN, FileChooserParams.MODE_OPEN_MULTIPLE)) return false
                val types = params.acceptTypes.orEmpty().flatMap { it.split(',') }.map { it.trim() }
                    .filter { it.matches(Regex("[a-zA-Z0-9*.+_-]+/[a-zA-Z0-9*.+_-]+")) }.take(32).toTypedArray()
                upload = Upload(owner, callback, types, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE,
                    types.isEmpty() || types.any { it.startsWith("image/") || it == "*/*" })
                choosing = true
                return true
            }
        }
        // Use the WebView's own same-origin fetch. The app never exports cookies.
        WebViewCompat.addWebMessageListener(view, "DeckSave", setOf(origin)) { source, msg, from, main, reply ->
            if (source !== view || !main || from.toString().trimEnd('/') != origin ||
                !activity.activeWeb(owner)) return@addWebMessageListener
            val data = runCatching { msg.data }.getOrNull() ?: return@addWebMessageListener
            val item = download
            if (data.startsWith("save:") && data.length <= 512) {
                if (busy()) {
                    if (download == null) runCatching { reply.postMessage("cancel") }
                    activity.toast(activity.getString(R.string.remote_file_busy))
                    return@addWebMessageListener
                }
                val name = activity.label(data.drop(5)).replace(Regex("[^\\p{L}\\p{N}._ -]"), "_")
                    .trim(' ', '.').ifBlank { "download" }
                val next = Download(owner, reply, name)
                download = next
                activity.lifecycleScope.launch {
                    if (!activity.confirm(activity.getString(R.string.remote_file_save), name) ||
                        next !== download || !activity.activeWeb(owner)) {
                        if (next === download) download = null
                        next.reply("cancel")
                        return@launch
                    }
                    awaitingPicker = true
                    try { save.launch(name) } catch (_: Exception) {
                        awaitingPicker = false
                        download = null
                        next.reply("cancel")
                        error()
                    }
                }
            } else if (item?.owner === owner && item.port === reply) {
                item.pull?.complete(if (data.length <= 65537) data else "error")
            }
        }
        WebViewCompat.addDocumentStartJavaScript(view, DOWNLOAD, setOf(origin))
        fun request(url: String, name: String) {
            if (url.length > 8192 || !activity.activeWeb(owner) || !(url.startsWith("$origin/") || url.startsWith("blob:$origin/"))) return
            view.evaluateJavascript("window.deckSaveFile?.(${JSONObject.quote(url)},${JSONObject.quote(name)})", null)
        }
        view.setDownloadListener { url, _, disposition, type, _ ->
            request(url, URLUtil.guessFileName(url, disposition, type))
        }
        view.setOnLongClickListener {
            val hit = view.hitTestResult
            val url = hit.extra
            if (url == null || hit.type !in listOf(WebView.HitTestResult.IMAGE_TYPE, WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE)) false
            else if (url.startsWith("$origin/") || url.startsWith("blob:$origin/")) {
                request(url, URLUtil.guessFileName(url, null, "image/png"))
                true
            } else false
        }
    }

    private fun write(item: Download, destination: Uri) {
        item.job = activity.lifecycleScope.launch {
            var total = 0L
            var temp: File? = null
            try {
                val file = File.createTempFile("remote-", ".part", activity.cacheDir)
                temp = file
                file.outputStream().buffered().use { out ->
                    while (true) {
                        val part = CompletableDeferred<String>()
                        item.pull = part
                        item.reply("pull")
                        val data = withTimeout(30000L) { part.await() }
                        item.pull = null
                        if (data == "end") break
                        require(data.startsWith("+") && data.length > 1)
                        withContext(Dispatchers.IO) {
                            val bytes = Base64.decode(data.substring(1), Base64.NO_WRAP)
                            total += bytes.size
                            require(total <= LIMIT)
                            out.write(bytes)
                        }
                    }
                }
                withContext(Dispatchers.IO) {
                    file.inputStream().use { input ->
                        requireNotNull(activity.contentResolver.openOutputStream(destination, "wt")).use { output ->
                            val buffer = ByteArray(65536)
                            while (true) {
                                ensureActive()
                                val n = input.read(buffer)
                                if (n < 0) break
                                output.write(buffer, 0, n)
                            }
                        }
                    }
                }
                activity.toast(activity.getString(R.string.remote_file_saved))
            } catch (_: Exception) {
                if (download === item) {
                    if (total > LIMIT) activity.toast(activity.getString(R.string.remote_file_limit)) else error()
                }
            } finally {
                temp?.delete()
                if (download === item) download = null
                item.reply("cancel")
            }
        }
    }

    fun cancel(owner: RemoteDshWeb) {
        if (upload?.owner === owner) finish(null)
        photos.forEach { AttachFiles.discardCamera(activity, it) }
        photos.clear()
        download?.takeIf { it.owner === owner }?.let {
            download = null
            it.job?.cancel()
            it.reply("cancel")
        }
    }

    fun external(owner: RemoteDshWeb, value: String) {
        if (value.length > 8192) return
        val uri = value.toHttpUrlOrNull() ?: return
        if (!uri.isHttps || uri.username.isNotEmpty() || uri.password.isNotEmpty()) return
        activity.lifecycleScope.launch {
            if (activity.activeWeb(owner) && activity.confirm(activity.getString(R.string.remote_external, uri.host),
                    uri.encodedPath.take(100)) && activity.activeWeb(owner)) {
                runCatching {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri.toString())).addCategory(Intent.CATEGORY_BROWSABLE))
                }.onFailure { activity.toast(activity.getString(R.string.remote_no_browser)) }
            }
        }
    }

    private companion object {
        const val LIMIT = 256L * 1024 * 1024
        // Capture blob URLs before the page revokes them. Pull one bounded chunk
        // per completed write. Native responses carry no paths or file contents.
        const val DOWNLOAD = """
        if (window === top && window.DeckSave) (() => {
          const port = window.DeckSave;
          let job;
          window.deckSaveFile = (url, name) => {
            const target = new URL(url, location.href);
            if (job || target.origin !== location.origin || !['https:', 'blob:'].includes(target.protocol)) return;
            const blob = target.protocol === 'blob:';
            job = { target, pending: blob ? fetch(target).catch(() => null) : null };
            port.postMessage('save:' + (name || 'download').slice(0, 180));
          };
          window.addEventListener('click', event => {
            const a = event.target.closest?.('a[download]');
            if (!a || !a.href || new URL(a.href).origin !== location.origin) return;
            event.preventDefault();
            window.deckSaveFile(a.href, a.download || a.pathname.split('/').pop());
          }, true);
          port.onmessage = async event => {
            const j = job;
            if (!j) return;
            if (event.data === 'cancel') {
              job = null;
              j.reader?.cancel().catch(() => {});
              return;
            }
            try {
              if (!j.reader) {
                const r = await (j.pending || fetch(j.target, {redirect: 'error', mode: 'same-origin'}));
                if (!r?.ok) throw Error();
                j.reader = r.body.getReader();
              }
              if (!j.chunk?.length) {
                const part = await j.reader.read();
                if (job !== j) return;
                if (part.done) { port.postMessage('end'); return; }
                j.chunk = part.value;
              }
              const bytes = j.chunk.subarray(0, 49152);
              j.chunk = j.chunk.subarray(bytes.length);
              if (job === j) port.postMessage('+' + btoa(String.fromCharCode(...bytes)));
            } catch { if (job === j) port.postMessage('error'); }
          };
        })();
        """
    }
}
