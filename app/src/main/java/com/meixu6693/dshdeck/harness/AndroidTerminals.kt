package com.meixu6693.dshdeck.harness

import android.content.Context
import android.system.Os
import android.system.OsConstants
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.cap.phone.setup.RootShell
import com.meixu6693.dshdeck.cap.phone.shell.ShellTerminal
import com.meixu6693.dshdeck.core.device.shell.HelperSource
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** One authenticated stream per DSH terminal. DSH owns session identity and lifetime. */
internal class AndroidTerminals(context: Context) : AutoCloseable {
    private val settings = PhoneControlSettings.get(context)
    private val hub by lazy { PhoneServices.of(context).hub }
    private val root = ShellTerminal()
    private val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
    private val authorization = UUID.randomUUID().toString()
    val channel = mapOf("port" to server.localPort, "authorization" to authorization)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        scope.launch {
            while (isActive) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                launch {
                    socket.use { runCatching { serve(it) } }
                }
            }
        }
    }

    private suspend fun serve(socket: Socket) = coroutineScope {
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        fun reply(message: String) = output.write((message + "\n").toByteArray())
        socket.soTimeout = 3000
        for (c in authorization + "\n") if (input.read() != c.code) return@coroutineScope
        socket.soTimeout = 0
        val mode = settings.terminal.value
        if (!settings.enabled.value || mode == "off") return@coroutineScope reply("Android terminal disabled")
        val helper = hub.shell.value.takeIf { mode == "helper" }
        val label: String
        val uid: Int
        val fd = if (mode == "root") {
            val su = RootShell.su() ?: return@coroutineScope reply("Root unavailable")
            label = "Root"
            uid = 0
            root.open(su)
        } else {
            if (helper == null) return@coroutineScope reply("Connect ADB or Shizuku first")
            val source = hub.sourceOf(helper)
            label = when (source) {
                HelperSource.Shizuku -> "Shizuku"
                HelperSource.WirelessDebugging -> "ADB"
                HelperSource.Legacy -> "Android shell"
                null -> return@coroutineScope reply("Android helper disconnected")
            }
            uid = helper.identity().first()
            check(uid == 2000 || uid == 0 && source == HelperSource.Shizuku)
            helper.openTerminal()
        }
        fd.use {
            fun disconnect() {
                runCatching { Os.shutdown(fd.fileDescriptor, OsConstants.SHUT_RDWR) }
                socket.close()
            }
            val revoke = launch {
                try {
                    combine(settings.terminal, hub.shell) { selected, connected ->
                        selected != mode || helper != null && helper !== connected
                    }.first { it }
                } finally {
                    disconnect()
                }
            }
            try {
                val stdout = FileInputStream(fd.fileDescriptor)
                for (c in "$uid\n") if (stdout.read() != c.code) return@coroutineScope reply("Android shell identity mismatch")
                reply("OK $label (uid=$uid)")
                launch {
                    try { stdout.copyTo(output) } catch (_: Exception) { } finally { socket.close() }
                }
                input.copyTo(FileOutputStream(fd.fileDescriptor))
            } finally {
                revoke.cancel()
                disconnect()
            }
        }
    }

    override fun close() {
        server.close()
        scope.cancel()
        root.close()
    }
}
