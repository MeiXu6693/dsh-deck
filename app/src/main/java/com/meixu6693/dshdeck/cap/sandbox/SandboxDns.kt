package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.util.Log
import com.meixu6693.dshdeck.core.sandbox.AppineRuntime
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/** Sandbox resolver configuration shared by launches and live network changes. */
internal object SandboxDns {
    private val writeLock = Any()

    /** Keep only addresses the guest can actually use; IPv4 first, then global IPv6. */
    internal fun usable(servers: List<InetAddress>): List<String> {
        val ipv4 = ArrayList<String>()
        val ipv6 = ArrayList<String>()
        for (server in servers) {
            if (server.isAnyLocalAddress || server.isLoopbackAddress || server.isLinkLocalAddress ||
                server.isMulticastAddress || (server is Inet6Address && server.isSiteLocalAddress)
            ) continue
            val host = server.hostAddress ?: continue
            // Scope IDs refer to Android's interface names, which do not exist in the guest.
            if (host.indexOf('%') >= 0) continue
            when (server) {
                is Inet4Address -> if (host !in ipv4) ipv4 += host
                is Inet6Address -> if (host !in ipv6) ipv6 += host
            }
        }
        return ipv4 + ipv6
    }

    internal fun servers(context: Context): List<String> {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        val lp = cm.getLinkProperties(cm.activeNetwork ?: return emptyList()) ?: return emptyList()
        return usable(lp.dnsServers)
    }

    internal fun resolvConf(servers: List<String>): ByteArray =
        servers.joinToString("") { "nameserver $it\n" }.toByteArray()

    internal fun resolvConfFor(context: Context): ByteArray =
        resolvConf(safeServers(context).ifEmpty { FALLBACK_DNS })

    private fun safeServers(context: Context): List<String> =
        runCatching { servers(context) }.getOrElse {
            Log.w("SandboxDns", "Cannot read active DNS", it)
            emptyList()
        }

    /** Rewrites /etc/resolv.conf in the live Appine store. */
    internal fun write(runtime: AppineRuntime, rootfs: File, content: ByteArray) {
        synchronized(writeLock) {
            runtime.writeFile(rootfs, "/etc/resolv.conf", content, 420, true)
        }
    }
}

/**
 * Long-lived sandbox host processes keep using the resolver written when they
 * started. Refresh /etc/resolv.conf whenever Android's default network changes.
 */
internal class SandboxNetworkObserver(
    context: Context,
    private val scope: CoroutineScope,
    private val runtime: AppineRuntime = SharedAppineRuntime,
) {
    private val appContext = context.applicationContext
    private val cm = appContext.getSystemService(ConnectivityManager::class.java)
    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refresh()
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = refresh()
        override fun onLost(network: Network) = refresh()
    }

    fun start() {
        if (registered || cm == null) return
        runCatching { cm.registerDefaultNetworkCallback(callback) }
            .onSuccess { registered = true }
            .onFailure { Log.w("SandboxDns", "Cannot observe network changes", it) }
    }

    private fun refresh() {
        scope.launch(Dispatchers.IO) {
            runCatching { sync() }.onFailure { Log.w("SandboxDns", "Cannot refresh sandbox DNS", it) }
        }
    }

    private fun sync() {
        val state = SandboxState.get(appContext)
        if (state.status.value !is SandboxStatus.Ready) return
        val dirs = SandboxDirs(appContext)
        if (!dirs.rootfs.isDirectory) return
        val content = when {
            !state.networkAllowed -> ByteArray(0)
            cm?.activeNetwork == null -> ByteArray(0)
            else -> SandboxDns.resolvConfFor(appContext)
        }
        SandboxDns.write(runtime, dirs.rootfs, content)
    }
}
