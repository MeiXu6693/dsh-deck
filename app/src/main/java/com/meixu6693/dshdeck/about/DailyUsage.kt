package com.meixu6693.dshdeck.about

import android.content.Context
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.core.net.NetProxy
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.TimeUnit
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

    fun report(context: Context) {
        val day = LocalDate.now(ZoneOffset.UTC).toEpochDay()
        val prefs = context.getSharedPreferences("daily-usage", Context.MODE_PRIVATE)
        val version = BuildConfig.VERSION_NAME
        if (prefs.getLong("reported", -1L) == day && prefs.getString("version", null) == version) return
        val file = File(context.noBackupFilesDir, "usage-install-id")
        val id = if (file.exists()) runCatching { UUID.fromString(file.readText()) }.getOrNull() else null
        val installId = id ?: UUID.randomUUID().also { file.writeText(it.toString()) }
        val body = JSONObject().put("install_id", installId.toString())
            .put("version", version).toString()
        val request = Request.Builder().url(ENDPOINT)
            .post(body.toRequestBody("application/json".toMediaType())).build()
        client.newCall(request).execute().use {
            if (it.code == 204) prefs.edit().putLong("reported", day).putString("version", version).apply()
        }
    }
}
