package com.meixu6693.dshdeck.webshell

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.ui.components.DeckSwitch
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.theme.DeckIcons

/** A native confirmation surface. No browser or remote command can turn this on. */
@Composable
internal fun VendorWakeDialog(onAccessibility: () -> Unit, onMicrophone: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val flags = remember { FeatureFlags.get(context) }
    val enabled by remember(flags) { flags.vendorWakeChanges() }.collectAsState(flags.vendorWake())
    val automatic by remember(flags) { flags.voiceAutoSubmitChanges() }.collectAsState(flags.voiceAutoSubmit())
    var confirmAuto by remember { mutableStateOf(false) }
    fun changeAuto(on: Boolean) {
        if (on) confirmAuto = true else flags.setVoiceAutoSubmit(false)
    }
    if (confirmAuto) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmAuto = false },
            title = { androidx.compose.material3.Text(stringResource(R.string.vendor_auto_title)) },
            text = { androidx.compose.material3.Text(stringResource(R.string.vendor_auto_detail)) },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { confirmAuto = false }) {
                    androidx.compose.material3.Text(stringResource(android.R.string.cancel))
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    flags.setVoiceAutoSubmit(true)
                    confirmAuto = false
                }) { androidx.compose.material3.Text(stringResource(R.string.vendor_wake_enable)) }
            },
        )
        return
    }
    fun change(on: Boolean) {
        flags.setVendorWake(on)
        if (on && context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) onMicrophone()
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { androidx.compose.material3.Text(stringResource(R.string.vendor_wake_short)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                GroupCard {
                    ListRow(DeckIcons.Apps, stringResource(R.string.vendor_wake), first = true,
                        onClick = { change(!enabled) }) {
                        DeckSwitch(enabled, ::change, Modifier.testTag("vendor-wake"))
                    }
                }
                FooterNote(stringResource(R.string.vendor_wake_detail))
                GroupCard {
                    ListRow(DeckIcons.Apps, stringResource(R.string.vendor_auto_title), first = true,
                        onClick = { changeAuto(!automatic) }) {
                        DeckSwitch(automatic, ::changeAuto, Modifier.testTag("vendor-auto-submit"))
                    }
                }
                FooterNote(stringResource(if (automatic) R.string.vendor_auto_hint else R.string.vendor_review_hint))
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onAccessibility) {
                androidx.compose.material3.Text(stringResource(R.string.channel_setup_permission_accessibility))
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onClose) {
                androidx.compose.material3.Text(stringResource(android.R.string.ok))
            }
        },
    )
}
