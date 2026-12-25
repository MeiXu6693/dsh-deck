package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.cap.phone.shell.HelperHub
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlin.concurrent.thread

/** One private file channel per Web host. A disconnected helper never serves an old directory snapshot. */
internal class PhoneStorage(resolveHub: () -> HelperHub) : AutoCloseable {
    private val hub by lazy(resolveHub)
    private val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
    private val authorization = UUID.randomUUID().toString()
    val channel = mapOf("port" to server.localPort, "authorization" to authorization)
    @Volatile private var client: Socket? = null

    init {
        thread(name = "Deck phone storage", isDaemon = true) {
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        client = socket
                        if (server.isClosed) return@use
                        socket.soTimeout = 3000
                        socket.tcpNoDelay = true
                        val input = DataInputStream(socket.getInputStream())
                        val output = DataOutputStream(socket.getOutputStream().buffered())
                        val token = ByteArray(36)
                        input.readFully(token)
                        if (token.decodeToString() != authorization) return@use
                        socket.soTimeout = 0
                        var used = false
                        try {
                            while (!server.isClosed) {
                                val message = ByteArray(input.readInt().also { require(it in 1..131072) })
                                input.readFully(message)
                                used = true
                                val answer = try {
                                    hub.workspaceFile(message.decodeToString(throwOnInvalidSequence = true))
                                } catch (_: Exception) {
                                    """{"error":5}"""
                                }.toByteArray()
                                output.writeInt(answer.size)
                                output.write(answer)
                                output.flush()
                            }
                        } finally {
                            if (used) runCatching { hub.workspaceFile("""{"op":"resetdirs","path":"/"}""") }
                        }
                    }
                } catch (_: Exception) {
                    // A dead client may reconnect. Never retry a mutation here.
                } finally {
                    client = null
                }
            }
        }
    }

    override fun close() {
        server.close()
        runCatching { client?.close() }
    }
}
