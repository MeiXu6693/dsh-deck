package com.meixu6693.dshdeck.webshell

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.about.ApkIntegrity
import com.meixu6693.dshdeck.about.ApkVariant
import com.meixu6693.dshdeck.about.ApkInstallActivity
import com.meixu6693.dshdeck.ui.components.ButtonKind
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.components.DeckDialog
import com.meixu6693.dshdeck.ui.components.DialogButton
import com.meixu6693.dshdeck.ui.copyDiagnostics

private fun canSwitch() = ApkVariant.installed == ApkVariant.Standard &&
    ApkIntegrity.canSelfUpdate(BuildConfig.APPLICATION_ID, BuildConfig.BUILD_TYPE, BuildConfig.VERSION_NAME)

/** Only the native button starts a download. No URL, channel, or credentials cross the Activity boundary. */
@Composable
internal fun CompatibilityDownload(onStart: () -> Unit = {}) {
    if (!canSwitch()) return
    val context = LocalContext.current
    Text(stringResource(R.string.web_compat_details))
    DeckButton(stringResource(R.string.web_compat_download), {
        context.startActivity(Intent(context, ApkInstallActivity::class.java))
        onStart()
    }, Modifier.fillMaxWidth())
}

@Composable
internal fun CompatibilityPrompt() {
    if (!canSwitch()) return
    val info = remember { WebViewInfo.current() }
    if (!info.legacy) return
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("web-compatibility", Context.MODE_PRIVATE) }
    var show by remember { mutableStateOf(prefs.getString("seen", null) != info.summary) }
    if (!show) return
    // A startup error can replace this dialog before the user presses a button.
    // Dismissing that error must not reopen the recommendation.
    LaunchedEffect(info.summary) {
        prefs.edit().putString("seen", info.summary).apply()
    }
    val dismiss = { show = false }
    DeckDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.web_compat_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.web_compat_old, info.version))
                CompatibilityDownload(dismiss)
                DeckButton(stringResource(R.string.diagnostics_copy), {
                    copyDiagnostics(context, "Deck " + BuildConfig.VERSION_NAME + "\n" + info.diagnostics + "\nstage=preflight")
                }, Modifier.fillMaxWidth(), kind = ButtonKind.Tonal)
            }
        },
        confirmButton = { DialogButton(stringResource(R.string.web_compat_continue), dismiss, kind = ButtonKind.Secondary) },
    )
}
