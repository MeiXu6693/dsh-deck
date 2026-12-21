package com.meixu6693.dshdeck.webshell

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Any HTTP status proves the loopback service is listening. Never follow redirects. */
internal object ShellProbe {
    private const val TIMEOUT_MS = 2_000

    suspend fun reachable(endpoint: ShellEndpoint): Boolean = withContext(Dispatchers.IO) {
        if (WebShellHostKeeper.current()?.exitCodeOrNull() != null) return@withContext false
        runCatching {
            val connection = URL(endpoint.origin + "/").openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                connection.instanceFollowRedirects = false
                connection.responseCode > 0
            } finally {
                connection.disconnect()
            }
        }.getOrDefault(false)
    }
}
