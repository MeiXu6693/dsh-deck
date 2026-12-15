package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import com.meixu6693.dshdeck.core.net.NetProxy
import com.meixu6693.dshdeck.core.sandbox.AppineEnvironment
import com.meixu6693.dshdeck.core.sandbox.AppineRuntime
import com.meixu6693.dshdeck.harness.DshInstall
import com.meixu6693.dshdeck.settings.NetProxyStore
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** A truncated response is resumable. Invalid complete files are never imported. */
internal class AlpineArchive(private val part: File, private val size: Long, private val sha: String) {
    fun verified(): Boolean {
        if (part.length() < size) return false
        if (part.length() == size) {
            val digest = MessageDigest.getInstance("SHA-256")
            part.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } == sha) return true
        }
        part.delete()
        return false
    }

    fun receive(code: Int, range: String?, input: InputStream) {
        val offset = if (code == 206) part.length() else 0L
        if (code != 200 && (code != 206 || range != "bytes $offset-${size - 1}/$size")) {
            throw IOException("Alpine download failed (HTTP $code)")
        }
        java.io.FileOutputStream(part, offset > 0).use { output ->
            var count = offset
            val buf = ByteArray(65536)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                count += n
                if (count > size) {
                    part.delete()
                    throw IOException("Alpine download exceeded size limit")
                }
                output.write(buf, 0, n)
            }
        }
        if (!verified()) throw IOException("Alpine download incomplete or SHA-256 mismatch")
    }
}

/** Reads only the APK recipe. Never accepts a remote script, command line or mirror list. */
internal class AlpineBootstrap(private val context: Context) {
    private val manifest = JSONObject(context.assets.open(BundledRuntime.ASSET).bufferedReader().use { it.readText() })
    private fun strings(key: String): List<String> = manifest.getJSONArray(key).let { array ->
        List(array.length()) { array.getString(it) }.also { require(it.isNotEmpty()) }
    }
    private val mirrors = strings("mirrors").onEach { require(it.startsWith("https://")) }
    private val packages = strings("packages").onEach { require(it.matches(Regex("[a-z0-9][a-z0-9+~.-]*"))) }
    private val state = SandboxState.get(context)
    private val part = File(SandboxDirs(context).root, "alpine-${BundledRuntime.SHA256}.part")
    private val proxy get() = NetProxyStore.get(context).get()

    suspend fun open(): InputStream {
        check(state.networkAllowed)
        val archive = AlpineArchive(part, BundledRuntime.BYTES, BundledRuntime.SHA256)
        if (!archive.verified()) {
            val builder = OkHttpClient.Builder().followSslRedirects(false)
                .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(180, TimeUnit.SECONDS)
            val client = if (proxy.isBlank()) builder.build() else NetProxy.shared.client(builder)
            val path = manifest.getJSONObject("rootfs").getString("path")
            for (mirror in mirrors) {
                currentCoroutineContext().ensureActive()
                check(state.networkAllowed)
                val request = Request.Builder().url("$mirror/$path").header("Accept-Encoding", "identity")
                if (part.length() > 0) request.header("Range", "bytes=${part.length()}-")
                try {
                    client.newCall(request.build()).execute().use { response ->
                        archive.receive(response.code, response.header("Content-Range"),
                            checkNotNull(response.body).byteStream())
                    }
                    break
                } catch (e: IOException) {
                    if (mirror == mirrors.last()) throw e
                }
            }
        }
        currentCoroutineContext().ensureActive()
        return part.inputStream()
    }

    suspend fun initialize(store: File) {
        val guest = AppineRuntime()
        try {
            val dns = AndroidSandbox(context, state).harnessDns().joinToString("") { "nameserver $it\n" }
            guest.writeFile(store, "/etc/resolv.conf", dns.encodeToByteArray(), 420)
            guest.writeFile(store, "/etc/target/.deck", byteArrayOf(), 420)
            val script = context.assets.open(BundledRuntime.SCRIPT).use { it.readBytes() }
            guest.writeFile(store, "/opt/deck/init.sh", script, 420)
            for (mirror in mirrors) {
                currentCoroutineContext().ensureActive()
                check(state.networkAllowed)
                val env = AppineEnvironment.base(network = true, proxy = DshInstall.proxy(proxy, mirror))
                val result = guest.run(store, listOf("/bin/sh", "/opt/deck/init.sh", mirror) + packages,
                    "/", env, 900_000)
                val output = result.output.decodeToString()
                if (result.exitCode == 0 && "DECK_ALPINE_OK" in output) {
                    part.delete()
                    return
                }
                // Never include proxy URLs or raw console output in the report.
                val reason = when {
                    "certificate" in output.lowercase() -> "TLS certificate"
                    "temporary error" in output.lowercase() -> "network"
                    "no such package" in output -> "package index"
                    "DECK_APK_INSTALLED" in output -> "tools"
                    "DECK_APK_START" in output -> "apk"
                    else -> "shell"
                }
                val failure = "Alpine $reason (exit ${result.exitCode})"
                android.util.Log.w("DeckStart", failure)
                if (result.exitCode != 65 || mirror == mirrors.last()) throw IOException(failure)
            }
        } finally {
            guest.shutdownAll()
        }
    }
}
