package com.wangzan101.mika.harness

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.wangzan101.mika.settings.ProviderStore
import androidx.lifecycle.lifecycleScope
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

/** Debug-only WebView probe for the web-profile migration. Not part of the product UI. */
class WebVerifyActivity : ComponentActivity() {
    private var host: HarnessHost.Process? = null
    private var web: WebView? = null
    private lateinit var status: TextView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        status = TextView(this).apply {
            text = "starting web profile…"
            setPadding(32, 32, 32, 16)
            textSize = 13f
        }
        val view = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.builtInZoomControls = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                    val uri = Uri.parse(url)
                    if (uri.host == "127.0.0.1" && uri.scheme == "http") return false
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    return true
                }
                override fun onPageFinished(view: WebView, url: String) {
                    status.text = "loaded: " + url.substringBefore('?')
                }
            }
            webChromeClient = WebChromeClient()
        }
        web = view
        root.addView(status)
        root.addView(view)
        setContentView(root)
        WebView.setWebContentsDebuggingEnabled(true)

        lifecycleScope.launch {
            val access = runCatching { withContext(Dispatchers.IO) { HarnessAccess.open(this@WebVerifyActivity) } }
                .getOrElse { failure ->
                    status.text = "start failed: " + failure.message
                    Log.e(TAG, "Harness access failed", failure)
                    return@launch
                }
            val process = runCatching {
                withContext(Dispatchers.IO) {
                    HarnessHost(this@WebVerifyActivity, access.sandbox, access.configuration.runtime).open(
                        workspace = "c:harness-host",
                        cwd = "/workspace",
                        environment = access.configuration.credentials,
                        profile = HarnessHost.Profile.WebMin,
                        sharedWorkspaces = true,
                    )
                }
            }.getOrElse { failure ->
                status.text = "host failed: " + failure.message
                Log.e(TAG, "Host start failed", failure)
                return@launch
            }
            host = process
            status.text = "seeding provider…"
            seedProvider(access, process)
            status.text = "waiting for dsh web endpoint…"
            val endpoint = runCatching { withContext(Dispatchers.IO) { readEndpoint(process) } }
                .getOrElse { failure ->
                    status.text = "endpoint failed: " + failure.message
                    Log.e(TAG, "Endpoint failed", failure)
                    return@launch
                }
            status.text = "loading " + endpoint.substringBefore('?')
            web?.loadUrl(endpoint)
        }
    }

    private suspend fun seedProvider(access: HarnessAccess, process: HarnessHost.Process) {
        val provider = access.configuration.provider
        if (provider == HarnessProvider.Auto) return
        val store = ProviderStore.get(this)
        val providerId = provider.providerId(store) ?: return
        val baseUrl = store.providers.value.firstOrNull { it.id == providerId }?.baseUrl ?: return
        val key = access.configuration.credentials[provider.envKey] ?: return
        val model = access.configuration.model ?: provider.selectedModel(store)
        val control = process.control ?: return
        repeat(20) {
            val result = runCatching {
                control.addProvider(
                    provider = provider.route,
                    apiKey = key,
                    baseURL = baseUrl,
                    model = model,
                    setDefault = model != null,
                )
            }
            if (result.isSuccess) {
                val route = result.getOrNull()?.get("route")
                Log.i(TAG, "provider seeded: " + (route ?: "unknown"))
                return
            }
            kotlinx.coroutines.delay(500)
        }
        Log.w(TAG, "provider seed did not become ready")
    }

    private fun readEndpoint(process: HarnessHost.Process): String {
        val reader = BufferedReader(InputStreamReader(process.stdout))
        val deadline = System.currentTimeMillis() + 45_000
        while (System.currentTimeMillis() < deadline) {
            val line = reader.readLine() ?: break
            Log.i(TAG, line.replace(Regex("token=[^&\\s]+"), "token=***"))
            Regex("dsh web:\\s*(http://127\\.0\\.0\\.1:\\d+/\\?token=\\S+)").find(line)?.let {
                thread(name = "web-host-stdout", isDaemon = true) {
                    runCatching {
                        while (true) {
                            val next = reader.readLine() ?: break
                            Log.i(TAG, next.replace(Regex("token=[^&\\s]+"), "token=***"))
                        }
                    }
                }
                return it.groupValues[1]
            }
        }
        error("dsh web did not print a launch URL")
    }

    override fun onDestroy() {
        web?.destroy()
        web = null
        host?.close()
        host = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "WebVerify"
    }
}
