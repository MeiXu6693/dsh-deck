package com.meixu6693.dshdeck.remote

import android.content.Context
import android.util.Base64
import com.meixu6693.dshdeck.harness.AndroidTerminals
import com.meixu6693.dshdeck.harness.PhoneControlSettings
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Adapter between the current phone stream and the same backend as local DSH. */
internal class RemoteTerminals(private val context: Context) : AutoCloseable {
    private val settings = PhoneControlSettings.get(context)
    private val sockets = ConcurrentHashMap<String, Socket>()
    private var backend: AndroidTerminals? = null
    @Volatile private var closed = false

    @Synchronized override fun close() {
        closed = true
        sockets.values.forEach { runCatching { it.close() } }
        sockets.clear()
        backend?.close()
        backend = null
    }

    @Synchronized private fun connect(id: String): Socket {
        check(!closed && sockets.size < 4 && !sockets.containsKey(id))
        val engine = backend ?: AndroidTerminals(context).also { backend = it }
        val socket = Socket(InetAddress.getByName("127.0.0.1"), engine.channel.getValue("port") as Int)
        sockets[id] = socket
        try {
            socket.getOutputStream().write((engine.channel.getValue("authorization").toString() + "\n").toByteArray())
            return socket
        } catch (e: Exception) {
            sockets.remove(id)?.close()
            throw e
        }
    }

    suspend fun handle(method: String, params: JSONObject) = withContext(Dispatchers.IO) {
        val terminal = params.getString("terminal")
        require(terminal.matches(Regex("[0-9a-f-]{36}")))
        // Shared channel, per-Session sockets. A terminal ID alone gives no access.
        val id = params.getString("session") + "." + terminal
        val result = JSONObject()
        if (method == "terminal/close") {
            sockets.remove(id)?.close()
            return@withContext result
        }
        if (method == "terminal/open") {
            if (settings.terminal.value == "off") return@withContext result.put("issue", "disabled")
            if (sockets.size >= 4) return@withContext result.put("issue", "limit")
        }
        check(!closed && settings.terminal.value != "off")
        val socket = if (method == "terminal/open") connect(id) else requireNotNull(sockets[id])
        try {
            when (method) {
                "terminal/open" -> {
                    socket.soTimeout = 90000
                    val input = socket.getInputStream()
                    val header = StringBuilder()
                    while (true) {
                        val char = input.read()
                        if (char == 10) break
                        check(char >= 0 && header.length < 256)
                        header.append(char.toChar())
                    }
                    if (!header.startsWith("OK ")) {
                        sockets.remove(id, socket)
                        socket.close()
                        val reason = header.toString().removePrefix("ERR ")
                        return@withContext result.put("issue", reason.takeIf {
                            it.matches(Regex("[a-z_]{1,32}"))
                        } ?: "changed")
                    }
                    socket.soTimeout = 15000
                    result.put("route", header.substring(3))
                }
                "terminal/read" -> {
                    val bytes = ByteArray(32768)
                    val count = try { socket.getInputStream().read(bytes) } catch (_: SocketTimeoutException) { 0 }
                    if (count < 0) {
                        sockets.remove(id, socket)
                        socket.close()
                        result.put("closed", true)
                    } else result.put("data", Base64.encodeToString(bytes, 0, count, Base64.NO_WRAP))
                }
                "terminal/write" -> {
                    val text = params.getString("text")
                    val bytes = text.toByteArray()
                    require(bytes.size <= 16385 && '\u0000' !in text)
                    socket.getOutputStream().write(bytes)
                }
                else -> error("Unknown terminal operation")
            }
            result
        } catch (e: Exception) {
            sockets.remove(id, socket)
            socket.close()
            if (method == "terminal/open" && e is SocketTimeoutException)
                return@withContext result.put("issue", "timeout")
            throw e
        }
    }
}
