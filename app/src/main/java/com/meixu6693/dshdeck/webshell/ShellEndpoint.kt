package com.meixu6693.dshdeck.webshell

import android.net.Uri

/** Check both URI parsers before the first WebView navigation. */
internal class ShellEndpoint private constructor(private val target: ShellOrigin) {
    val url get() = target.url
    val origin get() = target.origin
    val port get() = target.port

    fun matches(uri: Uri): Boolean =
        uri.scheme == "http" && uri.encodedAuthority == "127.0.0.1:$port" &&
            uri.host == "127.0.0.1" && uri.port == port

    companion object {
        fun parse(raw: String?): ShellEndpoint? {
            val endpoint = ShellEndpoint(ShellOrigin.parse(raw) ?: return null)
            return endpoint.takeIf { it.matches(Uri.parse(it.url)) }
        }
    }
}
