package com.meixu6693.dshdeck.cap.phone.guest

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.device.guest.GuestCommand
import com.meixu6693.dshdeck.core.device.guest.GuestHello
import com.meixu6693.dshdeck.core.device.guest.GuestProtocol
import com.meixu6693.dshdeck.core.device.guest.GuestProtocol.receive
import com.meixu6693.dshdeck.core.device.guest.GuestProtocol.send
import com.meixu6693.dshdeck.core.device.guest.GuestReply
import com.meixu6693.dshdeck.core.device.guest.GuestWelcome
import java.util.UUID
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class GuestExecutionService : Service() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    @Volatile private var socket: SSLSocket? = null
    private var session: Job? = null
    private class PairingRejected : Exception()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val pairing = code(this)?.let(GuestPairing::parse)
        if (pairing == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL, getString(R.string.guest_mode_title), NotificationManager.IMPORTANCE_LOW)
        manager.createNotificationChannel(channel)
        startForeground(NOTIFICATION, Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.deck_launcher_art)
            .setContentTitle(getString(R.string.guest_mode_title))
            .setContentText(getString(R.string.guest_mode_running)).setOngoing(true).build())
        if (session?.isActive != true) session = scope.launch { runGuest(pairing) }
        return START_NOT_STICKY
    }

    private suspend fun runGuest(pairing: GuestPairing) {
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val instance = prefs.getString("instance", null) ?: UUID.randomUUID().toString().also {
            check(prefs.edit().putString("instance", it).commit())
        }
        val generation = UUID.randomUUID().toString()
        val device = GuestDevice()
        _running.value = true
        while (scope.isActive) {
            try {
                pairing.connect().use { connection ->
                    socket = connection
                    if (!scope.isActive) return
                    val channel = GuestProtocol.Channel(connection.inputStream, connection.outputStream)
                    channel.send(GuestHello(GuestProtocol.VERSION, pairing.secret, instance, generation))
                    if (!channel.receive<GuestWelcome>().accepted) throw PairingRejected()
                    connection.soTimeout = 0
                    _connected.value = true
                    device.reconnect()
                    while (scope.isActive) {
                        val command = channel.receive<GuestCommand>()
                        val reply = try { device.execute(command) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { GuestReply(error = "phone_unavailable") }
                        channel.send(reply)
                    }
                }
            } catch (_: PairingRejected) {
                break
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The app exposes status, without logging pairing data or screen traffic.
            } finally {
                socket = null
                _connected.value = false
            }
            delay(1500)
        }
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { socket?.close() }
        _connected.value = false
        _running.value = false
        super.onDestroy()
    }

    companion object {
        private const val PREFS = "deck-guest-execution"
        private const val CHANNEL = "deck-guest"
        private const val NOTIFICATION = 4810
        private val _connected = MutableStateFlow(false)
        val connected = _connected.asStateFlow()
        private val _running = MutableStateFlow(false)
        val running = _running.asStateFlow()

        fun code(context: Context): String? = context.getSharedPreferences(PREFS, MODE_PRIVATE).getString("pairing", null)

        fun start(context: Context, code: String) {
            requireNotNull(GuestPairing.parse(code))
            check(context.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("pairing", code).commit())
            context.startForegroundService(Intent(context, GuestExecutionService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GuestExecutionService::class.java))
        }
    }
}
