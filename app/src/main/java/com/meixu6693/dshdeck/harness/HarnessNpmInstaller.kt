package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.about.MirrorRoute
import com.meixu6693.dshdeck.cap.sandbox.BundledRuntime
import com.meixu6693.dshdeck.cap.sandbox.RuntimePreparer
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Proxy
import org.json.JSONObject

/**
 * Network metadata lookup for plugin versions. The Node/DSH runtime itself is fixed in the
 * single APK (Node 26.15.0, DSH 0.2.2-rc.5, Koffi 3.1.3); replacing the whole runtime via
 * npm is deliberately disabled instead of silently installing another Node.
 */
internal class HarnessNpmInstaller(private val context: Context) {
    enum class Phase { Preparing, Installing, Done }

    suspend fun resolveVersion(channel: HarnessChannel): String = resolveTaggedVersion(PACKUMENT, channel.tag)

    suspend fun resolvePluginVersion(name: String): String {
        require(name in HarnessPluginBootstrap.names)
        return resolveTaggedVersion("${MirrorRoute.NPM_OFFICIAL}/$name", "latest")
    }

    private suspend fun resolveTaggedVersion(packument: String, tag: String): String = withContext(Dispatchers.IO) {
        MirrorRoute.first(MirrorRoute.candidates(packument, policy = MirrorRoute.Policy.Npm)) { url ->
            openSmall(url).use { response ->
                check(response.isSuccessful) { "npm registry HTTP " + response.code }
                val body = checkNotNull(response.body).string()
                val version = JSONObject(body).getJSONObject("dist-tags").getString(tag)
                check(VERSION.matches(version)) { "Invalid npm dist-tag version" }
                android.util.Log.i(TAG, "npm metadata source=${response.request.url.host}, version=$version")
                version
            }
        }
    }

    suspend fun install(channel: HarnessChannel, onPhase: (Phase, NpmInstallProgress) -> Unit): String =
        install(channel, resolveVersion(channel), onPhase = onPhase)

    suspend fun install(
        channel: HarnessChannel,
        version: String,
        onPhase: (Phase, NpmInstallProgress) -> Unit,
    ): String {
        check(VERSION.matches(version)) { "Invalid npm install version" }
        RuntimePreparer.ensure(context, retryFailed = true)?.join()
        throw IllegalStateException(
            "This single-APK build bundles Node ${BundledRuntime.NODE_VERSION} / DSH ${BundledRuntime.DSH_VERSION}; " +
                "runtime channel replacement is disabled. Use DSH's plugin page for plugin changes.",
        )
    }

    /**
     * Stage one plugin with the bundled pnpm through the Appine guest runtime, then let the
     * existing host bootstrap place it into the active runtime and Web profile.
     */
    suspend fun updatePlugin(
        runtime: File,
        name: String,
        version: String,
        onPhase: (Phase, NpmInstallProgress) -> Unit,
    ) {
        require(name in HarnessPluginBootstrap.names && VERSION.matches(version))
        RuntimePreparer.ensure(context, retryFailed = true)?.join()
        throw IllegalStateException(
            "Plugin package installation must run through the DSH plugin page inside the Appine guest; " +
                "the fixed single-APK runtime is not mutated from the Android host.",
        )
    }

    private val httpDirect by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .proxy(Proxy.NO_PROXY)
            .build()
    }

    @Volatile
    private var proxyBroken = false

    private fun request(url: String) = Request.Builder().url(url).header("Accept", "application/json").build()

    private fun openSmall(url: String): okhttp3.Response = openSmall(request(url))

    private fun openSmall(request: Request): okhttp3.Response {
        if (!proxyBroken) {
            val call = http.newCall(request)
            try {
                call.timeout().timeout(8, TimeUnit.SECONDS)
                return call.execute()
            } catch (failure: java.io.IOException) {
                proxyBroken = true
                deckInstallLog(context, "proxy failed, direct from now: " + failure.message)
            }
        }
        return httpDirect.newCall(request).execute()
    }

    private companion object {
        val VERSION = Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9.-]+)?")
        const val PACKUMENT = MirrorRoute.NPM_OFFICIAL + "/@deepseek-ai%2Fdsh"
        const val TAG = "DeckNpmRuntime"
        val http by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build()
        }
    }
}
