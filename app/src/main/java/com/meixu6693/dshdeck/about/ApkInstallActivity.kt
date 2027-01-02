package com.meixu6693.dshdeck.about

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.ui.components.ButtonKind
import com.meixu6693.dshdeck.ui.components.DeckDialog
import com.meixu6693.dshdeck.ui.components.DialogButton
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Both local and private browser windows use the main process updater. No web page is required. */
class ApkInstallActivity : ComponentActivity() {
    companion object {
        private const val UPDATE = "verifiedUpdate"
        private const val PENDING = "pendingApk"

        private fun encode(release: ReleaseInfo) =
            Json.encodeToString(ReleaseInfo.serializer(), release.copy(name = "", notes = ""))

        /** Called on the download worker. The usual path opens the system installer directly. */
        internal fun forUpdate(app: DeckApp, release: ReleaseInfo): Intent {
            val installer = app.apkUpdater.installIntent(release)
            return if (app.packageManager.canRequestPackageInstalls()) installer
            else Intent(app, ApkInstallActivity::class.java).putExtra(UPDATE, encode(release))
        }
    }

    private val app get() = application as DeckApp
    private val switching get() = !intent.hasExtra(UPDATE)
    private var message by mutableStateOf("")
    private var retry by mutableStateOf(false)
    private var target: ReleaseInfo? = null
    private var waitingForPermission = false
    private var task: Job? = null
    private val installer = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // A successful replacement terminates this process. Never relaunch after cancellation.
        finish()
    }
    private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        waitingForPermission = false
        if (packageManager.canRequestPackageInstalls() && target != null) prepareInstall(ready = target)
        else failed(R.string.web_compat_permission)
    }

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    // Android may kill the process when the user changes the install permission.
    // Save only the exact public asset that was already downloaded and verified.
    override fun onSaveInstanceState(outState: Bundle) {
        if (waitingForPermission) target?.let { outState.putString(PENDING, encode(it)) }
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val saved = savedInstanceState?.getString(PENDING)
        target = (saved ?: intent.getStringExtra(UPDATE))?.let {
            runCatching { Json.decodeFromString(ReleaseInfo.serializer(), it) }.getOrNull()
        }
        if (!app.apkUpdater.canSelfUpdate() ||
            (switching && ApkVariant.installed != ApkVariant.Standard) || (!switching && target == null)) {
            finish()
            return
        }
        setContent {
            DeckTheme {
                DeckDialog(
                    onDismissRequest = ::cancel,
                    title = {
                        Text(if (switching) stringResource(R.string.web_compat_title)
                            else stringResource(R.string.about_update_title, target?.version.orEmpty()))
                    },
                    text = { Text(message) },
                    dismissButton = { DialogButton(stringResource(android.R.string.cancel), ::cancel, kind = ButtonKind.Secondary) },
                    confirmButton = {
                        if (retry && switching) DialogButton(stringResource(R.string.remote_retry_now), { prepareInstall() })
                    },
                )
            }
        }
        when {
            savedInstanceState == null && switching -> prepareInstall()
            savedInstanceState == null -> requestPermission()
            saved != null && target != null -> {
                waitingForPermission = true
                message = getString(R.string.web_compat_verifying)
            }
            else -> failed(R.string.web_compat_failed)
        }
    }

    private fun requestPermission() {
        waitingForPermission = true
        message = getString(R.string.deck_update_preparing)
        try {
            permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            waitingForPermission = false
            failed(R.string.web_compat_permission)
        }
    }

    private fun prepareInstall(ready: ReleaseInfo? = null) {
        if (task?.isActive == true || (ready == null && !switching)) return
        retry = false
        message = getString(R.string.deck_update_preparing)
        task = lifecycleScope.launch {
            try {
                val release = ready ?: target ?: withContext(Dispatchers.IO) { app.updates.compatibilityRelease() }
                if (release?.apkUrl == null || (switching && release.apkDigest == null)) {
                    failed(R.string.web_compat_unavailable)
                    return@launch
                }
                target = release
                val intent = withContext(Dispatchers.IO) {
                    if (ready == null) DeckUpdateCoordinator.fetchApk(app, release, switching = true) { received, total, _ ->
                        withContext(Dispatchers.Main) {
                            message = when {
                                total > 0 && received >= total -> getString(R.string.web_compat_verifying)
                                total > 0 -> getString(R.string.web_compat_progress, "${received * 100 / total}%")
                                else -> getString(R.string.web_compat_progress, "${received / 1_000_000} MB")
                            }
                        }
                    }
                    withContext(Dispatchers.Main) { message = getString(R.string.web_compat_verifying) }
                    app.apkUpdater.installIntent(release, switching = switching)
                }
                lifecycle.withResumed {
                    if (!isFinishing) {
                        if (packageManager.canRequestPackageInstalls()) installer.launch(intent)
                        else if (ready == null) requestPermission()
                        else failed(R.string.web_compat_permission)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                waitingForPermission = false
                if (switching) target = null
                failed(R.string.web_compat_failed)
            }
        }
    }

    private fun failed(reason: Int) {
        message = getString(reason)
        retry = true
    }

    private fun cancel() {
        val previous = task
        previous?.cancel()
        val release = target
        if (switching && release != null) lifecycleScope.launch {
            previous?.join()
            withContext(Dispatchers.IO) { runCatching { app.apkUpdater.cancelIfCurrent(release) } }
            finish()
        } else finish()
    }
}
