package com.meixu6693.dshdeck.harness

import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.cap.phone.setup.RootShell
import com.meixu6693.dshdeck.cap.phone.shell.ShellTerminal
import com.meixu6693.dshdeck.core.device.shell.HelperSource
import com.meixu6693.dshdeck.shell.IDeckShell
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    private val phone by lazy { PhoneServices.of(context) }
    private val hub get() = phone.hub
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

    private class Route(
        val fd: ParcelFileDescriptor, val label: String, val uid: Int, val helper: IDeckShell? = null,
    )

    private class Unavailable(val reason: String) : Exception()

    /** Only creating an empty shell may fail over. Once a descriptor exists no
     * input, including an incomplete line, is ever copied to a second shell. */
    private suspend fun open(mode: String): Route {
        val manager = phone.shellManager
        if (mode == "root") {
            if (!manager.root.state.value.enabled) throw Unavailable("root_disabled")
            val su = RootShell.su() ?: run {
                manager.root.suGone()
                throw Unavailable("root_unavailable")
            }
            return Route(root.open(su), "Root", 0)
        }
        if (mode != "helper") throw Unavailable("disabled")
        var rejected: IDeckShell? = null
        repeat(2) {
            val helper = manager.readyHelper(rejected) ?: throw Unavailable("helper_unavailable")
            currentCoroutineContext().ensureActive()
            if (settings.terminal.value != mode) throw Unavailable("changed")
            val source = hub.sourceOf(helper) ?: throw Unavailable("changed")
            val label = when (source) {
                HelperSource.Shizuku -> "Shizuku"
                HelperSource.WirelessDebugging -> "ADB"
                HelperSource.Root -> "Root (shell)"
                HelperSource.Legacy -> "Android shell"
            }
            try {
                val uid = helper.identity().firstOrNull()
                if (uid == null || !(uid == 2000 || uid == 0 && source == HelperSource.Shizuku)) {
                    throw Unavailable("identity")
                }
                if (!manager.sourceEnabled(source) || hub.shell.value !== helper) throw Unavailable("changed")
                return Route(helper.openTerminal(), label, uid, helper)
            } catch (_: android.os.RemoteException) {
                rejected = helper
            }
        }
        throw Unavailable("helper_unavailable")
    }

    private suspend fun serve(socket: Socket) = coroutineScope {
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        fun reply(message: String) = output.write((message + "\n").toByteArray())
        socket.soTimeout = 3000
        for (c in authorization + "\n") if (input.read() != c.code) return@coroutineScope
        socket.soTimeout = 0
        val mode = settings.terminal.value
        val route = try {
            open(mode)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Unavailable) {
            return@coroutineScope reply("ERR " + e.reason)
        } catch (_: Exception) {
            return@coroutineScope reply(if (mode == "root") "ERR root_unavailable" else "ERR helper_unavailable")
        }
        val fd = route.fd
        val helper = route.helper
        fd.use {
            fun disconnect() {
                runCatching { Os.shutdown(fd.fileDescriptor, OsConstants.SHUT_RDWR) }
                socket.close()
            }
            val revoke = launch {
                try {
                    combine(settings.terminal, hub.shell, phone.shellManager.root.state) { selected, connected, direct ->
                        selected != mode || helper != null && helper !== connected || mode == "root" && !direct.enabled
                    }.first { it }
                } finally {
                    disconnect()
                }
            }
            try {
                val stdout = FileInputStream(fd.fileDescriptor)
                // id -u is emitted by the new process itself, before its shell reads any input.
                val poll = android.system.StructPollfd().apply {
                    this.fd = route.fd.fileDescriptor
                    events = OsConstants.POLLIN.toShort()
                }
                for (c in "${route.uid}\n") {
                    if (Os.poll(arrayOf(poll), if (mode == "root") 60_000 else 5_000) == 0)
                        return@coroutineScope reply("ERR timeout")
                    if (stdout.read() != c.code)
                        return@coroutineScope reply(if (mode == "root") "ERR root_unavailable" else "ERR identity")
                }
                currentCoroutineContext().ensureActive()
                if (settings.terminal.value != mode || helper != null && !phone.shellManager.isResponsive(helper) ||
                    mode == "root" && !phone.shellManager.root.state.value.enabled) {
                    return@coroutineScope reply("ERR changed")
                }
                if (helper != null) phone.shellManager.recordWorking(helper)
                reply("OK ${route.label} (uid=${route.uid})")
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
