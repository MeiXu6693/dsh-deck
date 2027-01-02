package com.meixu6693.dshdeck.webshell

import java.util.UUID
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension

/**
 * Install the tab's subresource policy before navigating away from the packaged page.
 * Only the clean mount is sent to the extension background. A relay grant belongs to
 * the later, isolated bootstrap document and is never part of a navigation URI.
 */
internal class GeckoNavigation(
    private val root: String,
    private val target: String,
    private val grant: (() -> String?)?,
) : WebExtension.PortDelegate {
    var preparing = true
        private set
    val bootstrap = target.takeIf { grant != null }
    private val marker = UUID.randomUUID().toString()

    fun accepts(url: String) = url == bootstrap || url.substringBefore('#') == root

    fun bind(port: WebExtension.Port) {
        port.setDelegate(this)
        port.postMessage(JSONObject().put("op", "prepare").put("root", root)
            .put("relay", grant != null).put("marker", marker))
    }

    override fun onPortMessage(message: Any, port: WebExtension.Port) {
        if (!preparing || (message as? JSONObject)?.optString("op") != "prepared") return
        val session = port.sender.session ?: return
        if (!session.isOpen) return
        preparing = false
        session.loadUri(target)
    }

    fun handoff(url: String?, document: String): String? =
        if (url != null && url == bootstrap && document == marker) grant?.invoke() else null
}
