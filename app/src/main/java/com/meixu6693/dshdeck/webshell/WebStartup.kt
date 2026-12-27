package com.meixu6693.dshdeck.webshell

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Printing a URL and answering HTTP can both be delayed by plugin initialization. */
internal suspend fun awaitWebReady(
    url: Deferred<String>,
    alive: () -> Boolean,
    onSlow: () -> Unit,
    probe: suspend (String) -> Boolean,
): String = coroutineScope {
    val reminder = launch {
        delay(45_000)
        onSlow()
    }
    try {
        var endpoint: String? = null
        while (alive()) {
            val target = endpoint ?: withTimeoutOrNull(1_000L) { url.await() } ?: continue
            endpoint = target
            if (probe(target)) return@coroutineScope target
            delay(1_000)
        }
        error("DSH 在 Web 服务就绪前退出")
    } finally {
        reminder.cancel()
    }
}
