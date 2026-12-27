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
    private class PluginUpdate {
        val id = UUID.randomUUID().toString()
        val verified = CompletableDeferred<Boolean>()
        var issue: Int? = null
    }
    private var pending: PluginUpdate? = null
    private var lastCheck = 0L

    fun snapshot() = JSONObject().put("channel", "latest").put("rows",
        JSONObject().put("apk", apk.snapshot()).put("plugin", plugin.snapshot()))

    private fun publish() = page.deviceSettings.refresh()

    // Only display local strings for known causes. Never render a host log or RPC message.
    private fun issue(reason: String): Int? = when (reason) {
        "missing" -> R.string.remote_plugin_install
        "disabled" -> R.string.remote_plugin_enable
        "readonly" -> R.string.remote_plugin_manual
        "inventory" -> R.string.remote_plugin_check
        "manager", "webUnavailable" -> R.string.remote_plugin_manager
        "load" -> R.string.remote_plugin_load
        "versions" -> R.string.remote_plugin_versions
        "versionTimeout" -> R.string.remote_plugin_version_timeout
        "notFound" -> R.string.remote_plugin_not_found
        "denied" -> R.string.remote_plugin_denied
        "connection" -> R.string.remote_plugin_connection
        "busy" -> R.string.remote_plugin_busy
        "changed" -> R.string.remote_plugin_changed
        "phoneBridge" -> R.string.remote_plugin_phone_bridge
        "cua" -> R.string.remote_plugin_cua
        "phoneAndCua" -> R.string.remote_plugin_phone_cua
        "activation" -> R.string.remote_plugin_activation
        "install" -> R.string.remote_plugin_install_failed
        "installTimeout" -> R.string.remote_plugin_install_timeout
        "rolledBack" -> R.string.remote_plugin_rolled_back
        "restoreFailed" -> R.string.remote_plugin_restore_failed
        "cancelled" -> R.string.remote_plugin_cancelled
        "unchanged" -> R.string.remote_plugin_unchanged
        else -> null
    }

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
                    val reply = withTimeoutOrNull(55000L) { page.checkPlugin() }
                    plugin = when {
                        reply == null -> Row(phase = Phase.CheckFailed, message = activity.getString(R.string.remote_plugin_check_timeout))
                        !reply.optBoolean("ok") -> {
                            val message = issue(reply.optString("state")) ?: R.string.remote_plugin_check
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

    fun owns(msg: JSONObject) = pending?.id == msg.optString("job") && activity.activeWeb(page)

    fun webFailure(reason: String) {
        pending?.takeUnless { it.verified.isCompleted }?.issue = issue(reason)
    }

    // Only the packaged control client can confirm what the host actually installed.
    fun pluginResult(msg: JSONObject): Boolean {
        val job = pending ?: return false
        val installed = msg.optString("installed")
        if (msg.getString("state") == "verifyTarget") {
            // The user already chose Update in DSH. Check that the offer is still the same.
            val matches = installed == plugin.current && msg.optString("target") == plugin.version
            if (!matches) {
                job.issue = R.string.remote_plugin_changed
                job.verified.complete(false)
            }
            return matches
        }
        val state = msg.getString("state")
        if (state == "updated") page.finishUpdate()
        val done = state in setOf("updated", "latest") && installed == plugin.version
        if (!done && job.issue == null) job.issue = when (state) {
            "updated", "latest" -> R.string.remote_plugin_changed
            else -> issue(state)
        }
        job.verified.complete(done)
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
                val job = PluginUpdate()
                pending = job
                activity.updatePlugin(job.id)
                val verified = withTimeoutOrNull(210000L) { job.verified.await() }
                pending = null
                plugin = when {
                    verified == true -> Row(plugin.version, plugin.version, Phase.Done)
                    else -> plugin.copy(phase = Phase.CheckFailed, message = activity.getString(
                        job.issue ?: if (verified == null) R.string.remote_plugin_result_timeout else R.string.remote_plugin_verify))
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
