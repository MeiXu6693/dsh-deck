package com.meixu6693.dshdeck.harness

import android.app.AlertDialog
import android.content.Context
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.system.Os
import android.system.OsConstants
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.cap.phone.setup.RootShell
import com.meixu6693.dshdeck.cap.phone.shell.ShellTerminal
import com.meixu6693.dshdeck.core.device.shell.HelperSource
import com.meixu6693.dshdeck.shell.IDeckShell
import com.meixu6693.dshdeck.task.WebPhoneTurns
import com.meixu6693.dshdeck.webshell.WebShellActivity
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Web only. An authenticated host can request consent, never select its own privilege level. */
internal class AndroidTerminals(context: Context, private val hostId: String) : AutoCloseable {
    private val settings = PhoneControlSettings.get(context)
    private val hub by lazy { PhoneServices.of(context).hub }
    private val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
    private val authorization = UUID.randomUUID().toString()
    val channel = mapOf("port" to server.localPort, "authorization" to authorization)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var client: Socket? = null

    init {
        scope.launch {
            while (isActive) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                if (client != null || !isActive) {
                    socket.close()
                    continue
                }
                client = socket
                launch {
                    try {
                        socket.use { runCatching { serve(it) } } // Never log terminal data.
                    } finally {
                        client = null
                    }
                }
            }
        }
    }

    private data class Route(val label: String, val uid: Int, val shell: IDeckShell? = null, val su: String? = null)

    private fun InputStream.line(max: Int): String = buildString {
        while (true) {
            val byte = read()
            if (byte == 10) break
            check(byte in 32..126 && length < max)
            append(byte.toChar())
        }
    }

    private suspend fun serve(socket: Socket) = coroutineScope {
        socket.soTimeout = 3000
        val input = socket.getInputStream()
        if (input.line(64) != authorization) return@coroutineScope
        val session = input.line(128)
        require(session.matches(Regex("[a-zA-Z0-9_-]{1,128}")))
        val output = socket.getOutputStream()
        fun reply(message: String) = output.write((message + "\n").toByteArray())
        val epoch = settings.terminalGeneration() ?: return@coroutineScope reply("Android terminal is disabled in Deck settings")
        val wire = "$hostId.$session"
        val activity = foreground ?: return@coroutineScope reply("Open this conversation in Deck")
        fun current() = foreground === activity && activity.phoneWire() == wire &&
            settings.terminalGeneration() == epoch && WebPhoneTurns.previewOwner.value == null &&
            WebPhoneTurns.takeoverId(wire) == null
        val routes = buildList {
            hub.shell.value?.let { shell ->
                val source = hub.sourceOf(shell) ?: return@let
                val uid = runCatching { shell.identity().first() }.getOrNull() ?: return@let
                if (uid == 2000 || (uid == 0 && source == HelperSource.Shizuku)) {
                    val name = when (source) {
                        HelperSource.Shizuku -> "Shizuku"
                        HelperSource.WirelessDebugging -> "ADB"
                        else -> "Android shell"
                    }
                    add(Route("$name · ${if (uid == 0) "ROOT" else "shell"} (uid=$uid)", uid, shell))
                }
            }
            RootShell.su()?.let { add(Route("Root · su (uid=0)", 0, su = it)) }
        }
        if (routes.isEmpty()) return@coroutineScope reply("Connect ADB or Shizuku, or authorize Root on this phone")
        val route = withContext(Dispatchers.Main) {
            if (current()) withTimeoutOrNull(60_000) { confirm(activity, routes) } else null
        } ?: return@coroutineScope reply("Android terminal not authorized in the foreground chat")
        val openedAt = withContext(Dispatchers.Main) {
            withTimeout(1500) { while (foreground == null) delay(50) }
            activity.terminalEpoch
        }
        fun valid() = openedAt == activity.terminalEpoch && current() && (route.shell == null || hub.shell.value === route.shell && route.shell.asBinder().isBinderAlive)
        if (!withContext(Dispatchers.Main) { valid() }) return@coroutineScope
        val lease = WebPhoneTurns.claimPhone(wire) ?: return@coroutineScope reply("Phone is busy")
        lease.use { relay(socket, route, ::valid) }
    }

    private suspend fun relay(socket: Socket, route: Route, valid: () -> Boolean) = coroutineScope {
        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        fun reply(message: String) = output.write((message + "\n").toByteArray())
        val fd = if (route.shell != null) route.shell.openTerminal() else ShellTerminal().open(checkNotNull(route.su))
        fd.use {
            fun disconnect() {
                runCatching { Os.shutdown(fd.fileDescriptor, OsConstants.SHUT_RDWR) }
                socket.close()
            }
            val monitor = launch(Dispatchers.Main) {
                try {
                    for (tick in 1..1200) {
                        delay(250)
                        if (!valid()) break
                    }
                } finally {
                    disconnect()
                }
            }
            try {
                val stdout = FileInputStream(fd.fileDescriptor)
                val stdin = FileOutputStream(fd.fileDescriptor)
                if (stdout.line(16) != route.uid.toString() || !withContext(Dispatchers.Main) { valid() })
                    return@coroutineScope reply("Android terminal identity not confirmed")
                reply("OK ${route.label}")
                socket.soTimeout = 120_000
                launch(Dispatchers.IO) {
                    try { stdout.copyTo(output) } catch (_: Exception) { } finally { socket.close() }
                }
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0 || !withContext(Dispatchers.Main) { valid() }) break
                    stdin.write(buffer, 0, n)
                }
            } finally {
                monitor.cancel()
                disconnect()
            }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun confirm(activity: WebShellActivity, routes: List<Route>): Route? {
        val choice = CompletableDeferred<Route?>()
        val signal = CancellationSignal()
        val title = activity.getString(R.string.android_terminal_title)
        val dialog = AlertDialog.Builder(activity).setTitle(title)
            .setItems(routes.map { it.label }.toTypedArray()) { _, index ->
                if (choice.isCompleted || signal.isCanceled) return@setItems
                val route = routes[index]
                val prompt = BiometricPrompt.Builder(activity).setTitle(route.label)
                    .setDescription(activity.getString(R.string.android_terminal_warning, route.label))
                    .setDeviceCredentialAllowed(true).build()
                runCatching {
                    prompt.authenticate(signal, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                            choice.complete(route)
                        }
                        override fun onAuthenticationError(code: Int, message: CharSequence) { choice.complete(null) }
                    })
                }.onFailure { choice.complete(null) }
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> choice.complete(null) }
            .setOnCancelListener { choice.complete(null) }.show()
        return try { choice.await() } finally { signal.cancel(); dialog.dismiss() }
    }

    override fun close() {
        scope.cancel()
        server.close()
        client?.close()
    }

    companion object {
        @Volatile var foreground: WebShellActivity? = null
        fun background(activity: WebShellActivity) {
            if (foreground === activity) foreground = null
        }
    }
}
