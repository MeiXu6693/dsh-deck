package com.meixu6693.dshdeck.about

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import android.util.Log
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.harness.DeckLog
import com.meixu6693.dshdeck.core.net.NetProxy
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** Called serially by the foreground collector on Dispatchers.IO. The Worker deduplicates by UTC day. */
internal object DailyUsage {
    private const val ENDPOINT = "https://dsh-deck-stats.meixu6693.workers.dev/v1/heartbeat"
    private val client by lazy {
        NetProxy.shared.client(OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(10, TimeUnit.SECONDS))
    }

    // Android 8+ scopes this value to the signing key, Android user and device. Separate
    // the stable and development packages too. Never persist or transmit the system value.
    @SuppressLint("HardwareIds")
    private fun deviceId(context: Context): UUID? = runCatching {
        val id = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            ?.trim()?.lowercase() ?: return null
        if (!id.matches(Regex("[0-9a-f]{1,16}")) || id.all { it == '0' } || id == "9774d56d682e549c") return null
        val input = "dsh-deck:device:v1\u0000${context.packageName}\u0000$id"
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        // UUIDv8, RFC 9562 variant. The remaining bits come from the digest.
        bytes[6] = (bytes[6].toInt() and 0x0f or 0x80).toByte()
        bytes[8] = (bytes[8].toInt() and 0x3f or 0x80).toByte()
        val buffer = ByteBuffer.wrap(bytes)
        UUID(buffer.long, buffer.long)
    }.getOrNull()

    /** True only when a single retry during this foreground visit can help. */
    fun report(context: Context): Boolean {
        val version = BuildConfig.VERSION_NAME
        val status = try {
            send(context, version) ?: return false
        } catch (_: UnknownHostException) {
            "dns"
        } catch (_: InterruptedIOException) {
            "timeout"
        } catch (_: SSLException) {
            "tls"
        } catch (_: IOException) {
            "io"
        } catch (_: Exception) {
            "local"
        }
        DeckLog.event("usage status=$status")
        Log.i("DeckUsage", "version=$version status=$status")
        return status in setOf("dns", "timeout", "io", "http_408") || status.startsWith("http_5")
    }

    private fun send(context: Context, version: String): String? {
        val day = LocalDate.now(ZoneOffset.UTC).toEpochDay()
        val prefs = context.getSharedPreferences("daily-usage", Context.MODE_PRIVATE)
        val file = File(context.noBackupFilesDir, "usage-install-id")
        if (file.isFile && prefs.getLong("reported", -1L) == day && prefs.getString("version", null) == version) return null
        val id = if (file.exists()) try { UUID.fromString(file.readText()) } catch (_: IllegalArgumentException) { null } else null
        val installId = id ?: UUID.randomUUID().also { file.writeText(it.toString()) }
        val channel = when (AppUpdateChannelRule.of(context.packageName, BuildConfig.BUILD_TYPE, version)) {
            AppUpdateChannel.Dev -> "dev"
            AppUpdateChannel.Stable -> "stable"
            AppUpdateChannel.None -> "unknown"
        }
        val body = JSONObject().put("install_id", installId.toString())
            .put("device_id", deviceId(context)?.toString())
            .put("version", version).put("channel", channel).toString()
        val request = Request.Builder().url(ENDPOINT)
            .post(body.toRequestBody("application/json".toMediaType())).build()
        return client.newCall(request).execute().use {
            if (it.code == 204) prefs.edit().putLong("reported", day).putString("version", version).apply()
            "http_${it.code}"
        }
    }
}
