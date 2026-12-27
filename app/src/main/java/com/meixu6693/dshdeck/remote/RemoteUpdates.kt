package com.meixu6693.dshdeck.remote

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.about.ReleaseInfo
import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator
import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.Item
import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.Phase
import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.Row
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** One DSH document. Never share jobs or the local runtime's selection between hosts. */
internal class RemoteUpdates(private val activity: RemoteActivity, private val page: RemoteDshWeb) {
    private val app get() = activity.application as DeckApp
    private var apk = Row(current = BuildConfig.VERSION_NAME)
    private var plugin = Row()
    private var release: ReleaseInfo? = null
    private var task: Job? = null
    private var pending: Pair<String, CompletableDeferred<Boolean?>>? = null
    private var lastCheck = 0L

    fun snapshot() = JSONObject().put("channel", "latest").put("rows",
        JSONObject().put("apk", apk.snapshot()).put("plugin", plugin.snapshot()))

    private fun publish() = page.deviceSettings.refresh()

    fun reset() {
        task?.cancel()
        task = null
        pending = null
        release = null
        plugin = Row()
        apk = Row(current = BuildConfig.VERSION_NAME)
        lastCheck = 0L
    }

    fun check() {
        if (task?.isActive == true) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastCheck != 0L && now - lastCheck < 1000) return
        lastCheck = now
        plugin = Row(phase = Phase.Checking)
        if (!apk.phase.pendingInstall) {
            apk = Row(current = BuildConfig.VERSION_NAME, phase = Phase.Checking)
            release = null
        }
        publish()
        task = activity.lifecycleScope.launch {
            launch {
                try {
                    val reply = withTimeoutOrNull(55000L) { page.checkPlugin() } ?: error("timeout")
                    plugin = when {
                        !reply.optBoolean("ok") -> {
                            val message = when (reply.optString("state")) {
                                "disabled" -> R.string.remote_plugin_enable
                                "missing" -> R.string.remote_plugin_install
                                "readonly" -> R.string.remote_plugin_manual
                                "versions" -> R.string.remote_plugin_versions
                                else -> R.string.remote_plugin_check
                            }
                            Row(phase = Phase.CheckFailed, message = activity.getString(message))
                        }
                        else -> {
                            val installed = reply.getString("installed")
                            val target = reply.getString("target")
                            val version = Regex("""\d+\.\d+\.\d+(?:-[a-zA-Z0-9.-]+)?""")
                            require(listOf(installed, target).all { it.length <= 64 && version.matches(it) })
                            Row(installed, target, if (installed == target) Phase.Current else Phase.Available)
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { plugin = Row(phase = Phase.CheckFailed, message = activity.getString(R.string.remote_plugin_check)) }
                publish()
            }
            if (apk.phase == Phase.Checking) launch {
                try {
                    val result = withTimeoutOrNull(30000L) {
                        withContext(Dispatchers.IO) { DeckUpdateCoordinator.checkApk(app) }
                    } ?: error("timeout")
                    apk = result.first
                    release = result.second
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { apk = apk.copy(phase = Phase.CheckFailed, message = activity.getString(R.string.about_offline_toast)) }
                publish()
            }
        }
    }

    fun owns(msg: JSONObject) = pending?.first == msg.optString("job") && activity.activeWeb(page)

    // Only the packaged control client can confirm what the host actually installed.
    suspend fun pluginResult(msg: JSONObject): Boolean {
        val job = pending ?: return false
        val installed = msg.optString("installed")
        if (msg.getString("state") == "confirm") {
            if (installed == plugin.current && msg.optString("target") == plugin.version) {
                val accepted = activity.confirm(activity.getString(R.string.remote_update),
                    activity.getString(R.string.remote_plugin_confirm, installed, plugin.version))
                if (accepted && pending === job) return true
                job.second.complete(null)
            } else job.second.complete(false)
            return false
        }
        if (msg.getString("state") == "updated") page.finishUpdate()
        val done = msg.getString("state") in setOf("updated", "latest") && installed == plugin.version
        job.second.complete(done)
        return done
    }

    fun start(key: String) {
        if (task?.isActive == true || key !in setOf("apk", "plugin", "all")) return
        val items = DeckUpdateCoordinator.request(key, Phase.Unavailable, plugin.phase, apk.phase)
        if (items.isEmpty()) return
        task = activity.lifecycleScope.launch {
            if (Item.Plugin in items) {
                plugin = plugin.copy(phase = Phase.Applying, message = "")
                publish()
                val job = UUID.randomUUID().toString() to CompletableDeferred<Boolean?>()
                pending = job
                activity.updatePlugin(job.first)
                val verified = withTimeoutOrNull(210000L) { job.second.await() }
                pending = null
                plugin = when {
                    verified == true -> Row(plugin.version, plugin.version, Phase.Done)
                    verified == null && job.second.isCompleted -> plugin.copy(phase = Phase.Available)
                    else -> plugin.copy(phase = Phase.CheckFailed, message = activity.getString(R.string.remote_plugin_verify))
                }
                publish()
                if (verified != true) return@launch
            }
            if (Item.Apk in items) download(release ?: return@launch)
        }
    }

    private suspend fun download(candidate: ReleaseInfo) {
        try {
            if (!apk.phase.pendingInstall) {
                apk = apk.copy(phase = Phase.Downloading, message = "")
                publish()
                withContext(Dispatchers.IO) {
                    DeckUpdateCoordinator.fetchApk(app, candidate) { bytes, total, detail ->
                        withContext(Dispatchers.Main) {
                            apk = apk.copy(received = bytes, total = total, message = detail)
                            publish()
                        }
                    }
                }
            }
            apk = apk.copy(phase = Phase.Waiting, message = "")
            if (!foreground()) return
            if (!app.packageManager.canRequestPackageInstalls()) {
                apk = apk.copy(phase = Phase.Permission)
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + app.packageName)))
                return
            }
            val intent = withContext(Dispatchers.IO) { app.apkUpdater.installIntent(candidate) }
            if (foreground()) activity.startActivity(intent)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { apk = apk.copy(phase = Phase.Failed, message = "") }
        finally { publish() }
    }

    private fun foreground() = activity.activeWeb(page) &&
        activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
}
