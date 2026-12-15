package com.meixu6693.dshdeck.webshell

import java.net.URI

/** The exact loopback authority is the only origin that may own the Web bridge. */
class ShellOrigin private constructor(val url: String, val port: Int) {
    val origin: String get() = "http://127.0.0.1:$port"

    companion object {
        fun parse(raw: String?): ShellOrigin? {
            val text = raw?.trim().orEmpty()
            val uri = runCatching { URI(text) }.getOrNull() ?: return null
            if (!uri.scheme.equals("http", ignoreCase = true) || uri.host != "127.0.0.1") return null
            if (uri.rawUserInfo != null || uri.port !in 1..65535) return null
            if (uri.rawAuthority != "127.0.0.1:" + uri.port) return null
            return ShellOrigin(text, uri.port)
        }
    }
}
