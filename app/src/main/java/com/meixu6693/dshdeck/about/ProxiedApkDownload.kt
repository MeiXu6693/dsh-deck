package com.meixu6693.dshdeck.about

import android.net.Network
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import com.meixu6693.dshdeck.net.MirrorDownload
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import javax.net.SocketFactory

/** Wi-Fi binding, proxy policy and publication of verified APKs stay local to the updater. */
class ProxiedApkDownload(
    private val http: OkHttpClient,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val rank: (suspend (OkHttpClient, List<String>) -> List<String>)? = null,
) {
    @Volatile private var job: Job? = null
    @Volatile private var call: Call? = null
    @Volatile private var target: File? = null
    private var progress = ApkDownloadState()

    @Synchronized
    fun start(
        sources: List<String>,
        file: File,
        wifi: Network? = null,
        pinnedSize: Long? = null,
        verify: (File) -> Unit = {},
    ) {
        require(sources.isNotEmpty()) { "no download source" }
        cancel()
        target = file
        val offset = partial(file).length().takeIf { pinnedSize != null && it <= pinnedSize } ?: 0L
        progress = ApkDownloadState(DownloadPhase.Downloading, bytes = offset, total = pinnedSize ?: -1,
            source = if (sources.size > 1) "正在测速" else "")
        // 使用 Wi-Fi 自己的 DNS 和 socket，断开后连接失败，不会切到移动数据继续下载。
        val client = wifi?.let { network ->
            wifiBoundClient(http, network.socketFactory, object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = network.getAllByName(hostname).toList()
            })
        } ?: http
        val download = scope.launch(start = CoroutineStart.LAZY) {
            val current = coroutineContext[Job]!!
            try {
                val ordered = if (offset == pinnedSize) sources else rank?.invoke(client, sources)
                    ?: MirrorDownload.rankApk(client, sources, AGENT, offset, pinnedSize)
                fetch(
                    client, ordered, file, pinnedSize, verify,
                    onCall = { next ->
                        synchronized(this@ProxiedApkDownload) {
                            if (job === current && current.isActive) call = next else next.cancel()
                        }
                    },
                    publish = { part ->
                        synchronized(this@ProxiedApkDownload) {
                            current.ensureActive()
                            part.renameTo(file)
                        }
                    },
                ) { sample ->
                    synchronized(this@ProxiedApkDownload) {
                        if (job === current) progress = ApkDownloadState(
                            DownloadPhase.Downloading, sample.bytes, sample.total, sample.host, sample.speed,
                        )
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // No published file means Failed. Only a pinned partial can be resumed.
                if (pinnedSize == null) partial(file).delete()
            }
        }
        job = download
        download.start()
    }

    /** [file] 这一份的状态:正在下、下好了,或失败(没在下、也没有完整的文件)。 */
    @Synchronized
    fun state(file: File): ApkDownloadState = when {
        job?.isActive == true && target == file -> progress
        file.isFile -> ApkDownloadState(DownloadPhase.Ready, file.length(), file.length())
        else -> ApkDownloadState(DownloadPhase.Failed)
    }

    @Synchronized
    fun cancel() {
        if (job?.isActive == true) target?.let { partial(it).delete() }
        job?.cancel()
        // 连带掐断连接,不等读完这一块
        call?.cancel()
        job = null
        call = null
        target = null
    }

    companion object {
        private const val AGENT = "DSH-Deck"
        internal fun partial(file: File) = File(file.path + ".part.apk")

        /** 每次路由（包括重定向）都按目标选代理，禁止绕过 Wi-Fi socket factory 的 SOCKS。 */
        internal fun wifiBoundClient(http: OkHttpClient, sockets: SocketFactory, dns: Dns): OkHttpClient {
            val delegate = http.proxySelector
            val selector = object : ProxySelector() {
                override fun select(uri: URI): List<Proxy> {
                    val proxies = http.proxy?.let { listOf(it) } ?: delegate.select(uri)
                    if (proxies.any { it.type() == Proxy.Type.SOCKS }) {
                        // IOException is retried by OkHttp during route selection, so fail without retrying.
                        throw IllegalStateException("SOCKS proxy cannot be bound to Wi-Fi")
                    }
                    return proxies
                }

                override fun connectFailed(uri: URI, address: SocketAddress, error: IOException) {
                    delegate.connectFailed(uri, address, error)
                }
            }
            return http.newBuilder().proxy(null).proxySelector(selector).socketFactory(sockets).dns(dns)
                .connectionPool(ConnectionPool()).build()
        }

        internal suspend fun fetch(
            http: OkHttpClient, urls: List<String>, file: File, pinnedSize: Long? = null,
            verify: (File) -> Unit = {}, onCall: (Call) -> Unit = {},
            publish: (File) -> Boolean = { it.renameTo(file) },
            progress: (MirrorDownload.Progress) -> Unit,
        ) {
            val part = partial(file)
            // Process death can leave a complete APK between the final write and publication.
            currentCoroutineContext().ensureActive()
            val complete = pinnedSize != null && part.length() == pinnedSize && try {
                verify(part)
                true
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                false
            }
            if (!complete) MirrorDownload.transfer(
                http, urls, AGENT, target = { MirrorDownload.Target(part, pinnedSize) },
                verify = { verify(part) }, onCall = onCall, apk = true, progress = progress,
            )
            currentCoroutineContext().ensureActive()
            if (!publish(part)) throw IOException("Cannot publish verified APK")
        }
    }
}
