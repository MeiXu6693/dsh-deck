package com.meixu6693.dshdeck.harness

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
import com.meixu6693.dshdeck.settings.ProviderStore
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
        WebHostForegroundService.start(this)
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
            Log.i(TAG, "runtime=" + access.configuration.runtime.absolutePath + " base=" + java.io.File(access.configuration.runtime, "node_modules/@deepseek-ai/dsh-base/package.json").isFile)
            val process = runCatching {
                withContext(Dispatchers.IO) {
                    HarnessHost(this@WebVerifyActivity, access.sandbox, access.configuration.runtime).open(
                        workspace = "c:harness-host",
                        cwd = "/workspace",
                        environment = access.configuration.credentials + mapOf(
                            "DECK_SKIP_PROVIDER_SEED" to "1",
                        ),
                        profile = HarnessHost.Profile.Web,
                        sharedWorkspaces = true,
                    )
                }
            }.getOrElse { failure ->
                status.text = "host failed: " + failure.message
                Log.e(TAG, "Host start failed", failure)
                return@launch
            }
            host = process
            status.text = "waiting for dsh web endpoint…"
            // seedProvider(access, process) — x86 control socket blocks; validate DSH web first.
            status.text = "waiting for dsh web endpoint…"
            val endpoint = runCatching { withContext(Dispatchers.IO) { readEndpoint(process) } }
                .getOrElse { failure ->
                    status.text = "endpoint failed: " + failure.message
                    Log.e(TAG, "Endpoint failed", failure)
                    return@launch
                }
            status.text = "loading " + endpoint.substringBefore('?')
            web?.loadUrl(endpoint)
            thread(name = "web-host-exit") { Log.e(TAG, "host exited " + process.awaitExit()) }
            // Provider is seeded before the host starts; writing profile config here
            // races the turn and HMR, so do not seed while the Web host is serving.
            Log.i(TAG, "provider seed skipped; using persisted profile")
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
        thread(name = "web-host-stderr", isDaemon = true) {
            runCatching {
                BufferedReader(InputStreamReader(process.stderr)).forEachLine { line ->
                    Log.e(TAG, "stderr: " + line.replace(Regex("token=[^&\\s]+"), "token=***"))
                }
            }
        }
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
        Log.e(TAG, "activity destroyed; keeping host alive in the foreground service\n" + Log.getStackTraceString(Throwable()))
        web?.destroy()
        web = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "WebVerify"

        private val GUARD_SCRIPT = """
// Debug-only: loaded into the DSH host through NODE_OPTIONS=--require.
const fs = require('node:fs')
const log = (...parts) => { try { fs.writeSync(2, '[guard] ' + parts.join(' ') + '\n') } catch {} }
log('installed pid=' + process.pid)
const cp = require('node:child_process')
for (const name of ['spawn', 'spawnSync', 'exec', 'execSync', 'execFile', 'execFileSync', 'fork']) {
  const original = cp[name]
  if (typeof original !== 'function') continue
  cp[name] = function patched (...args) {
    const stack = String(new Error().stack || '').split('\n').slice(2, 7).map(s => s.trim()).join(' | ')
    log('child_process.' + name, JSON.stringify(args[0] === undefined ? null : args[0]).slice(0, 200), 'at', stack.slice(0, 360))
    if (process.env.DECK_DEBUG_GUARD === 'block') {
      const error = new Error('[guard] blocked child_process.' + name)
      if (name.endsWith('Sync')) throw error
      const callback = args[args.length - 1]
      if (typeof callback === 'function') queueMicrotask(() => callback(error))
      return { on() {}, once() {}, kill() {}, unref() {}, stdout: null, stderr: null, stdin: null, pid: -1, exitCode: null }
    }
    return original.apply(this, args)
  }
}
const logFetch = (label, url) => log(label, String(url).slice(0, 200))
const realFetch = globalThis.fetch
if (typeof realFetch === 'function') {
  globalThis.fetch = function patchedFetch (...args) {
    const url = typeof args[0] === 'string' ? args[0] : (args[0] && args[0].url) || '?'
    logFetch('fetch start', url)
    let promise
    try { promise = realFetch.apply(this, args) } catch (error) { logFetch('fetch threw', url + ' ' + String(error && error.message || error)); throw error }
    return promise.then(result => { logFetch('fetch response ' + (result && result.status), url); return result }, error => { logFetch('fetch error', url + ' ' + String(error && error.message || error)); throw error })
  }
}
try {
  const httpsModule = require('node:https')
  const realHttpsRequest = httpsModule.request
  httpsModule.request = function patchedHttpsRequest (...args) {
    const target = typeof args[0] === 'string' ? args[0] : (args[0] && (args[0].hostname || args[0].host) || '?') + ':' + ((args[0] && args[0].port) || 443)
    logFetch('https.request', target)
    return realHttpsRequest.apply(this, args)
  }
  const netModule = require('node:net')
  const realConnect = netModule.Socket.prototype.connect
  netModule.Socket.prototype.connect = function patchedConnect (...args) {
    try {
      const options = args[0]
      const port = options && typeof options === 'object' ? options.port : (typeof args[0] === 'number' ? args[0] : undefined)
      if (port === 443 || port === 80) log('net.connect port=' + String(port) + ' host=' + String((options && typeof options === 'object' && (options.host || options.hostname)) || ''))
    } catch {}
    return realConnect.apply(this, args)
  }
} catch (error) { log('network hooks failed', String(error && error.message || error)) }

const realExit = process.exit.bind(process)
process.exit = function patchedExit (code) {
  log('process.exit(' + String(code) + ') at ' + String(new Error().stack || '').split('\n').slice(2, 9).map(s => s.trim()).join(' | ').slice(0, 700))
  return realExit(code)
}
const realKill = process.kill.bind(process)
process.kill = function patchedKill (pid, signal) {
  if (pid === process.pid) log('process.kill(self, ' + String(signal) + ') at ' + String(new Error().stack || '').split('\n').slice(2, 8).map(s => s.trim()).join(' | ').slice(0, 600))
  return realKill(pid, signal)
}
process.on('beforeExit', code => log('beforeExit code=' + String(code) + ' handles=' + (typeof process._getActiveHandles === 'function' ? process._getActiveHandles().length : -1) + ' requests=' + (typeof process._getActiveRequests === 'function' ? process._getActiveRequests().length : -1)))
process.on('uncaughtException', error => log('uncaughtException', String(error && error.stack || error)))
process.on('unhandledRejection', error => log('unhandledRejection', String(error && error.stack || error)))
process.on('exit', code => log('exit code=' + String(code)))
for (const signal of ['SIGTERM', 'SIGINT', 'SIGHUP', 'SIGABRT', 'SIGQUIT']) process.on(signal, () => log('signal ' + signal))
const guardWatchdog = setInterval(() => {
  try { log('alive handles=' + process._getActiveHandles().length + ' requests=' + process._getActiveRequests().length) } catch {}
}, 10000)
guardWatchdog.unref()
"""
    }
}
