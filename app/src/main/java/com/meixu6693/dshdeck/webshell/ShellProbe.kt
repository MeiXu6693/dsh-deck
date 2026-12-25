package com.meixu6693.dshdeck.webshell

import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Any HTTP status proves the loopback service is listening. Never follow redirects. */
internal object ShellProbe {
    private const val TIMEOUT_MS = 2_000

    suspend fun reachable(endpoint: ShellEndpoint): Boolean {
        val host = WebShellHostKeeper.current() ?: return false
        if (host.endpoint != endpoint.url || host.exitCodeOrNull() != null) return false
        return checkEndpoint(host.endpoint, TIMEOUT_MS).isSuccess
    }

    // Never consume the one-time login URL or route a loopback request through a proxy.
    suspend fun checkEndpoint(raw: String, timeout: Int): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint = requireNotNull(ShellEndpoint.parse(raw))
            val connection = URL(endpoint.origin + "/").openConnection(Proxy.NO_PROXY) as HttpURLConnection
            try {
                connection.requestMethod = "HEAD"
                connection.useCaches = false
                connection.connectTimeout = timeout
                connection.readTimeout = timeout
                connection.instanceFollowRedirects = false
                check(connection.responseCode > 0) { "探测没有拿到 HTTP 状态码" }
            } finally {
                connection.disconnect()
            }
        }
    }
}
