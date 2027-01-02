package com.meixu6693.dshdeck.webshell

import android.content.Intent
import android.net.Uri
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient.FileChooserParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.MediaSource
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.FilePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PromptResponse

/** Ordinary JS dialogs, new windows and unknown permissions stay disabled. */
internal class GeckoPermissions(private val page: DshPage) : PromptDelegate, PermissionDelegate {
    override fun onTextPrompt(session: GeckoSession, prompt: PromptDelegate.TextPrompt): GeckoResult<PromptResponse>? {
        val token = prompt.message ?: return null
        val data = prompt.defaultValue?.takeIf { it.length <= 160_000 } ?: return null
        val host = page.messages.authenticated(token) ?: return null
        val result = GeckoResult<PromptResponse>()
        // The page waits for the original sync return value. Android's UI thread stays free.
        page.messages.scope.launch {
            val value = withContext(Dispatchers.IO) { host.call(data) }
            if (!prompt.isComplete) result.complete(
                if (value != null && page.messages.authenticated(token) === host) prompt.confirm(value)
                else prompt.dismiss()
            )
        }
        return result
    }

    override fun onFilePrompt(session: GeckoSession, prompt: FilePrompt): GeckoResult<PromptResponse>? {
        val client = page.webChromeClient ?: return null
        if (prompt.type == FilePrompt.Type.FOLDER) return null
        val params = object : FileChooserParams() {
            override fun getMode() = if (prompt.type == FilePrompt.Type.MULTIPLE) MODE_OPEN_MULTIPLE else MODE_OPEN
            override fun getAcceptTypes() = prompt.mimeTypes ?: emptyArray()
            override fun isCaptureEnabled() = prompt.capture != FilePrompt.Capture.NONE
            override fun getTitle() = prompt.title
            override fun getFilenameHint(): String? = null
            override fun createIntent() = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                val types = acceptTypes.filter { '/' in it }
                if (types.isNotEmpty()) putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
            }
        }
        val result = GeckoResult<PromptResponse>()
        val handled = client.onShowFileChooser(page, { uris ->
            if (!prompt.isComplete) result.complete(
                if (uris.isNullOrEmpty() || page.session !== session) prompt.dismiss()
                else prompt.confirm(page.context, uris)
            )
        }, params)
        return result.takeIf { handled }
    }

    override fun onAndroidPermissionsRequest(session: GeckoSession, permissions: Array<String>?, callback: PermissionDelegate.Callback) {
        // Gecko may need Android permission to enumerate devices *before* the media
        // callback. Only an active local document may bring up that platform dialog.
        // This step grants no web origin access. The actual requester is checked below.
        val origin = page.messages.bridge?.origin ?: return callback.reject()
        if (!page.messages.ready || permissions.isNullOrEmpty()) return callback.reject()
        val resources = permissions.map {
            when (it) {
                WebShellMediaPermission.CAMERA -> PermissionRequest.RESOURCE_VIDEO_CAPTURE
                WebShellMediaPermission.RECORD_AUDIO -> PermissionRequest.RESOURCE_AUDIO_CAPTURE
                else -> return callback.reject()
            }
        }
        request(session, origin, resources) { if (it) callback.grant() else callback.reject() }
    }

    override fun onMediaPermissionRequest(session: GeckoSession, uri: String, video: Array<MediaSource>?,
        audio: Array<MediaSource>?, callback: PermissionDelegate.MediaCallback) {
        val v = video?.firstOrNull { it.source == MediaSource.SOURCE_CAMERA }
        val a = audio?.firstOrNull { it.source == MediaSource.SOURCE_MICROPHONE }
        if ((v == null && a == null) ||
            (video != null && v == null) || (audio != null && a == null)) return callback.reject()
        request(session, uri, listOfNotNull(v?.let { PermissionRequest.RESOURCE_VIDEO_CAPTURE },
            a?.let { PermissionRequest.RESOURCE_AUDIO_CAPTURE })) {
            if (it) callback.grant(v, a) else callback.reject()
        }
    }

    private fun request(session: GeckoSession, uri: String, requested: List<String>, result: (Boolean) -> Unit) {
        val client = page.webChromeClient
        if (!page.local || page.session !== session || client == null) return result(false)
        // ShellChromeClient verifies the active document, origin, resources and Android permission.
        client.onPermissionRequest(object : PermissionRequest() {
            override fun getOrigin(): Uri = Uri.parse(uri)
            override fun getResources() = requested.toTypedArray()
            override fun grant(resources: Array<String>) {
                result(page.session === session && resources.toSet() == requested.toSet())
            }
            override fun deny() = result(false)
        })
    }
}
