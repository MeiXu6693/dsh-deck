package com.meixu6693.dshdeck.cap.phone.guest

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.meixu6693.dshdeck.core.device.guest.GuestCommand
import com.meixu6693.dshdeck.core.device.guest.GuestHello
import com.meixu6693.dshdeck.core.device.guest.GuestProtocol
import com.meixu6693.dshdeck.core.device.guest.GuestProtocol.receive
import com.meixu6693.dshdeck.core.device.guest.GuestProtocol.send
import com.meixu6693.dshdeck.core.device.guest.GuestReply
import com.meixu6693.dshdeck.core.device.guest.GuestWelcome
import com.meixu6693.dshdeck.settings.PhoneTarget
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.UUID
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val KEY_ALIAS = "deck-guest-host"
private const val PAIRING_LIFETIME_MS = 5 * 60_000L
private const val HANDSHAKE_TIMEOUT_MS = 5_000
private const val REQUEST_TIMEOUT_MS = 8_000

internal class GuestPairing(
    val address: String,
    val port: Int,
    val fingerprint: String,
    val secret: String,
) {
    fun code(): String = "DECK1-$address-$port-$fingerprint-$secret"

    fun connect(): SSLSocket {
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
                throw CertificateException("Client certificates are unsupported")

            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val cert = chain.firstOrNull() ?: throw CertificateException("No host certificate")
                cert.checkValidity()
                if (!GuestProtocol.constantEquals(fingerprint, fingerprintOf(cert)))
                    throw CertificateException("Guest pairing certificate mismatch")
            }
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        val socket = tls.socketFactory.createSocket() as SSLSocket
        try {
            socket.enableSafeProtocols()
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            socket.connect(InetSocketAddress(address, port), HANDSHAKE_TIMEOUT_MS)
            socket.startHandshake()
            return socket
        } catch (e: Exception) {
            socket.close()
            throw e
        }
    }

    companion object {
        private val pattern = Regex("DECK1-([0-9.]{7,15})-([0-9]{1,5})-([0-9a-f]{64})-([a-zA-Z0-9_\\-]{43})")

        fun parse(input: String): GuestPairing? {
            val values = pattern.matchEntire(input.trim())?.groupValues ?: return null
            val port = values[2].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val address = values[1].takeIf(::isGuestAddress) ?: return null
            return GuestPairing(address, port, values[3], values[4])
        }
    }
}

internal fun isGuestAddress(value: String): Boolean {
    val parts = value.split('.')
    if (parts.size != 4 || parts.any { it.length !in 1..3 || it.any { ch -> ch !in '0'..'9' } || it.toInt() !in 0..255 }) return false
    return parts[0].toInt() in 1..223
}

internal fun guestAddresses(): List<String> =
    NetworkInterface.getNetworkInterfaces().toList().asSequence().flatMap { it.inetAddresses.toList().asSequence() }
        .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
        .mapNotNull { it.hostAddress?.takeIf(::isGuestAddress) }.distinct().toList()

private fun fingerprintOf(cert: X509Certificate): String =
    MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it.toInt() and 255) }

private fun SSLSocket.enableSafeProtocols() {
    enabledProtocols = supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
}

private class GuestHostTls {
    val fingerprint: String
    val context: SSLContext

    init {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias(KEY_ALIAS)) {
            val builder = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(java.security.spec.ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(builder.build())
            }.generateKeyPair()
        }
        fingerprint = fingerprintOf(store.getCertificate(KEY_ALIAS) as X509Certificate)
        val chain = store.getCertificateChain(KEY_ALIAS).map { it as X509Certificate }.toTypedArray()
        val key = store.getKey(KEY_ALIAS, null) as PrivateKey
        val manager = object : X509ExtendedKeyManager() {
            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = null
            override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = null
            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
                chooseServerAlias(keyType, issuers, null)?.let { arrayOf(it) }
            override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? =
                KEY_ALIAS.takeIf { keyType == "EC" || keyType?.startsWith("EC_") == true }
            override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?): String? =
                chooseServerAlias(keyType, issuers, null)
            override fun getCertificateChain(alias: String?) = chain.takeIf { alias == KEY_ALIAS }
            override fun getPrivateKey(alias: String?) = key.takeIf { alias == KEY_ALIAS }
        }
        context = SSLContext.getInstance("TLS").apply { init(arrayOf(manager), null, null) }
    }
}

internal class GuestPeer(
    private val socket: SSLSocket,
    private val channel: GuestProtocol.Channel,
    val instance: String,
    val generation: String,
    private val onClosed: (GuestPeer) -> Unit,
) : Closeable {
    private val lock = Mutex()

    suspend fun request(command: GuestCommand): GuestReply = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                channel.send(command)
                channel.receive<GuestReply>()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                close()
                throw IOException("Guest disconnected")
            }
        }
    }

    override fun close() {
        runCatching { socket.close() }
        onClosed(this)
    }
}

/** Each explicitly paired target gets one listener, one peer and an immutable identity after first use. */
internal class GuestConnections private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("deck-guest-pairing", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val tls by lazy { GuestHostTls() }
    private val twoYi = Slot(PhoneTarget.TwoYi)
    private val otherGuest = Slot(PhoneTarget.OtherGuest)

    fun slot(target: PhoneTarget): Slot = when (target) {
        PhoneTarget.TwoYi -> twoYi
        PhoneTarget.OtherGuest -> otherGuest
        PhoneTarget.Android -> error("Native Android does not use guest pairing")
    }

    internal inner class Slot(private val target: PhoneTarget) {
        private val prefix = target.name + "."
        private val _peer = MutableStateFlow<GuestPeer?>(null)
        val peer = _peer.asStateFlow()
        private var listener: SSLServerSocket? = null
        private var owner: String? = null

        @Synchronized
        fun claim(runId: String): Boolean {
            if (owner != null && owner != runId) return false
            owner = runId
            return true
        }

        @Synchronized
        fun release(runId: String) {
            if (owner == runId) owner = null
        }

        fun identity(): String? = prefs.getString(prefix + "instance", null)

        fun address(): String? = prefs.getString(prefix + "address", null)

        @Synchronized
        fun pair(address: String): GuestPairing {
            require(isGuestAddress(address))
            require(owner == null) { "Guest is in use" }
            val bind = InetAddress.getByName(address)
            return bindListener(bind, 0) { port ->
                val secret = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))
                check(prefs.edit().putString(prefix + "address", address).putInt(prefix + "port", port)
                    .putString(prefix + "secret", secret).putLong(prefix + "deadline", System.currentTimeMillis() + PAIRING_LIFETIME_MS)
                    .remove(prefix + "instance").commit())
                GuestPairing(address, port, tls.fingerprint, secret)
            }
        }

        @Synchronized
        fun resume() {
            if (listener != null || identity() == null) return
            val address = address() ?: return
            val port = prefs.getInt(prefix + "port", 0).takeIf { it in 1..65535 } ?: return
            bindListener(InetAddress.getByName(address), port) {}
        }

        @Synchronized
        fun forget() {
            require(owner == null) { "Guest is in use" }
            closeListener()
            check(prefs.edit().remove(prefix + "address").remove(prefix + "port").remove(prefix + "secret")
                .remove(prefix + "deadline").remove(prefix + "instance").commit())
        }

        @Synchronized
        fun suspendListener() {
            closeListener()
        }

        private fun closeListener() {
            listener?.let { runCatching { it.close() } }
            listener = null
            _peer.value?.close()
        }

        private fun <T> bindListener(address: InetAddress, port: Int, prepare: (Int) -> T): T {
            closeListener()
            val server = tls.context.serverSocketFactory.createServerSocket() as SSLServerSocket
            try {
                server.reuseAddress = true
                server.enabledProtocols = server.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
                server.bind(InetSocketAddress(address, port), 4)
                val result = prepare(server.localPort)
                listener = server
                scope.launch {
                    while (isActive && !server.isClosed) {
                        val socket = runCatching { server.accept() as SSLSocket }.getOrNull() ?: break
                        var accepted = false
                        try {
                            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
                            socket.startHandshake()
                            val channel = GuestProtocol.Channel(socket.inputStream, socket.outputStream)
                            val hello = channel.receive<GuestHello>()
                            accepted = accept(server, socket, channel, hello)
                        } catch (e: Exception) {
                            if (com.meixu6693.dshdeck.BuildConfig.DEBUG && e is SSLException)
                                Log.d("DeckGuest", "Guest TLS handshake failed: ${e.message?.take(160).orEmpty()}")
                        } finally {
                            if (!accepted) runCatching { socket.close() }
                        }
                    }
                }
                return result
            } catch (error: Exception) {
                runCatching { server.close() }
                throw error
            }
        }

        @Synchronized
        private fun accept(server: SSLServerSocket, socket: SSLSocket, channel: GuestProtocol.Channel, hello: GuestHello): Boolean {
            if (listener !== server || hello.version != GuestProtocol.VERSION || !isUuid(hello.instance) || !isUuid(hello.generation) ||
                hello.secret.length != 43) return false
            val secret = prefs.getString(prefix + "secret", null) ?: return false
            val instance = identity()
            if (!GuestProtocol.constantEquals(secret, hello.secret) ||
                (instance != null && hello.instance != instance) ||
                (instance == null && System.currentTimeMillis() > prefs.getLong(prefix + "deadline", 0))
            ) {
                channel.send(GuestWelcome(false))
                return false
            }
            if (instance == null && !prefs.edit().putString(prefix + "instance", hello.instance).remove(prefix + "deadline").commit()) return false
            channel.send(GuestWelcome(true))
            socket.soTimeout = REQUEST_TIMEOUT_MS
            _peer.value?.close()
            _peer.value = GuestPeer(socket, channel, hello.instance, hello.generation) { _peer.compareAndSet(it, null) }
            return true
        }
    }

    companion object {
        @Volatile private var instance: GuestConnections? = null
        fun get(context: Context): GuestConnections = instance ?: synchronized(this) {
            instance ?: GuestConnections(context.applicationContext).also { instance = it }
        }
    }
}

private fun isUuid(value: String): Boolean =
    value.length == 36 && runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
