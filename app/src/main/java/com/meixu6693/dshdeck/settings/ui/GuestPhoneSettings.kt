package com.meixu6693.dshdeck.settings.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.cap.phone.guest.GuestConnections
import com.meixu6693.dshdeck.cap.phone.guest.GuestExecutionService
import com.meixu6693.dshdeck.cap.phone.guest.GuestHostService
import com.meixu6693.dshdeck.cap.phone.guest.GuestPairing
import com.meixu6693.dshdeck.cap.phone.guest.guestAddresses
import com.meixu6693.dshdeck.settings.PhoneTarget
import com.meixu6693.dshdeck.ui.components.ActionSheet
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.components.DeckTextField
import com.meixu6693.dshdeck.ui.components.PageScaffold
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.RowValue
import com.meixu6693.dshdeck.ui.components.SheetAction
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GuestPhoneSettings(target: PhoneTarget) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val slot = remember(target, context) { GuestConnections.get(context).slot(target) }
    val peer by slot.peer.collectAsState()
    var pairing by remember(target) { mutableStateOf<GuestPairing?>(null) }
    var state by remember(target) { mutableStateOf(slot.identity()) }
    var pickingAddress by remember(target) { mutableStateOf(false) }
    var busy by remember(target) { mutableStateOf(false) }
    var failed by remember(target) { mutableStateOf(false) }
    val saveCode = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val text = pairing?.code()
        if (uri != null && text != null) scope.launch {
            failed = withContext(Dispatchers.IO) {
                runCatching { requireNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(text.encodeToByteArray()) } }.isFailure
            }
        }
    }
    LaunchedEffect(slot) {
        try {
            withContext(Dispatchers.IO) { slot.resume() }
            if (slot.identity() != null) GuestHostService.start(context)
        }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    LaunchedEffect(peer) {
        state = slot.identity()
        if (peer != null) pairing = null
    }
    fun changePairing(address: String?) {
        scope.launch {
            busy = true
            failed = false
            try {
                pairing = withContext(Dispatchers.IO) {
                    if (address == null) { slot.forget(); null } else slot.pair(address)
                }
                state = slot.identity()
                if (address == null) GuestHostService.stop(context) else GuestHostService.start(context)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    GroupCard {
        ListRow(DeckIcons.Link, stringResource(R.string.guest_status_title), first = true) {
            RowValue(stringResource(when {
                peer != null -> R.string.guest_connected
                state != null -> R.string.guest_disconnected
                else -> R.string.guest_unpaired
            }))
        }
        ListRow(
            DeckIcons.Plus, stringResource(R.string.guest_pair),
            onClick = if (busy || state != null) null else ({ changePairing("127.0.0.1") }),
        ) { RowChevron() }
        if (state != null || pairing != null) {
            ListRow(DeckIcons.Close, stringResource(R.string.guest_forget), onClick = if (busy) null else ({ changePairing(null) }))
        } else {
            ListRow(DeckIcons.Gear, stringResource(R.string.guest_pair_address), onClick = if (busy) null else ({ pickingAddress = true }))
        }
        if (target == PhoneTarget.TwoYi) {
            val launch = context.packageManager.getLaunchIntentForPackage(PhoneTarget.TWO_YI_PACKAGE)
            if (launch != null) ListRow(DeckIcons.Phone, stringResource(R.string.phone_target_twoyi), onClick = { context.startActivity(launch) }) {
                RowChevron()
            }
        }
    }
    pairing?.let { code ->
        val label = stringResource(R.string.guest_copy_code)
        GroupCard {
            ListRow(DeckIcons.Doc, label, first = true, onClick = {
                val clip = ClipData.newPlainText(label, code.code())
                clip.description.extras = android.os.PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
            }, modifier = Modifier.testTag("guest-copy-code")) { RowChevron() }
            ListRow(DeckIcons.Folder, stringResource(R.string.guest_save_code), onClick = { saveCode.launch("Deck-pairing.txt") }) {
                RowChevron()
            }
        }
        FooterNote(stringResource(R.string.guest_pair_expiry))
    }
    if (failed) FooterNote(stringResource(R.string.guest_pair_failed))
    FooterNote(stringResource(R.string.guest_pair_instructions))
    if (pickingAddress) {
        val addresses = remember { runCatching(::guestAddresses).getOrDefault(emptyList()) }
        ActionSheet(
            stringResource(R.string.guest_pair_address), addresses.map { address ->
                SheetAction(address, DeckIcons.Link) { changePairing(address) }
            }, onDismiss = { pickingAddress = false },
        )
    }
}

@Composable
internal fun GuestExecutionScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val running by GuestExecutionService.running.collectAsState()
    val connected by GuestExecutionService.connected.collectAsState()
    val access by ScreenAccessibility.instance.collectAsState()
    var code by remember { mutableStateOf(GuestExecutionService.code(context).orEmpty()) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val importCode = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val value = withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(context.contentResolver.openInputStream(uri)).bufferedReader().use { input ->
                        val chars = CharArray(251)
                        var read = 0
                        while (read < chars.size) {
                            val amount = input.read(chars, read, chars.size - read)
                            if (amount <= 0) break
                            read += amount
                        }
                        String(chars, 0, read).trim().takeIf { read < chars.size && GuestPairing.parse(it) != null }
                    }
                }.getOrNull()
            }
            failed = value == null
            if (value != null) code = value
        }
    }
    PageScaffold(stringResource(R.string.guest_mode_title), onBack) {
        GroupCard {
            ListRow(DeckIcons.Link, stringResource(R.string.guest_status_title), first = true) {
                RowValue(stringResource(when {
                    connected -> R.string.guest_connected
                    running -> R.string.guest_connecting
                    else -> R.string.guest_disconnected
                }))
            }
            ListRow(DeckIcons.Hand, stringResource(R.string.settings_a11y), onClick = {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }) {
                if (access != null) RowValue(stringResource(R.string.guest_a11y_ready))
                RowChevron()
            }
        }
        DeckTextField(
            code, { if (it.length <= 250) code = it },
            Modifier.padding(vertical = 12.dp).testTag("guest-pair-code"),
            enabled = !running, label = { Text(stringResource(R.string.guest_pair_code)) },
            visualTransformation = PasswordVisualTransformation(), singleLine = true,
        )
        if (!running) GroupCard {
            ListRow(DeckIcons.Folder, stringResource(R.string.guest_load_code), first = true,
                onClick = { importCode.launch(arrayOf("text/plain", "application/octet-stream")) },
            ) { RowChevron() }
        }
        val valid = GuestPairing.parse(code) != null
        DeckButton(
            stringResource(if (running) R.string.guest_stop else R.string.guest_start),
            {
                if (running) GuestExecutionService.stop(context)
                else failed = runCatching { GuestExecutionService.start(context, code.trim()) }.isFailure
            },
            Modifier.fillMaxWidth(),
            enabled = running || (valid && access != null),
        )
        FooterNote(stringResource(R.string.guest_execution_instructions))
        if (failed) FooterNote(stringResource(R.string.guest_pair_failed))
    }
}
