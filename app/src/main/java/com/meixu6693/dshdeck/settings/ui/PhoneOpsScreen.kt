package com.meixu6693.dshdeck.settings.ui

import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import com.meixu6693.dshdeck.settings.PhoneTarget
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.meixu6693.dshdeck.core.device.shell.ShellTransport
import com.meixu6693.dshdeck.ui.components.SelectChip
import com.meixu6693.dshdeck.ui.components.DeckDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.widget.Toast
import com.meixu6693.dshdeck.core.device.shell.BuiltinShellStatus
import com.meixu6693.dshdeck.settings.Prerequisites
import com.meixu6693.dshdeck.settings.Problem
import com.meixu6693.dshdeck.settings.SystemStatus
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.DetailNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.GroupLabel
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.PageScaffold
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.RowValue
import com.meixu6693.dshdeck.ui.components.TileTone
import com.meixu6693.dshdeck.ui.components.ValueTone
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.memory.ui.Link

/** 设置 › 手机操作:权限与配对的状态,重新配对、解除配对。Root 能力集中在高级与其他的独立页面。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhoneOpsScreen(
    status: SystemStatus,
    androidRelease: String,
    onProblem: (Problem) -> Unit,
    onRepair: () -> Unit,
    onUnpair: () -> Unit,
    onBack: () -> Unit,
    onSelectTransport: (ShellTransport) -> Unit = {},
    onGrantShizuku: () -> Unit = {},
    onOpenShizukuGuide: () -> Unit = {},
    onRefreshShizuku: () -> Unit = {},
    onGuestExecution: () -> Unit = {},
) {
    if (BuildConfig.HARNESS_PRODUCT) {
        com.meixu6693.dshdeck.harness.HarnessPhoneControlScreen(status,
            onAccessibility = { Prerequisites.check(status, true).problems.firstOrNull { it is Problem.Accessibility }?.let(onProblem) },
            onPair = onRepair, onBack = onBack)
        return
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { onRefreshShizuku() }
    val check = Prerequisites.check(status, hasMainModel = true)
    var confirmUnpair by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var target by remember { mutableStateOf(PhoneTarget.current(context)) }
    PageScaffold(stringResource(R.string.settings_phone_ops), onBack) {
        PhoneTargetPicker(target) {
            target = it
            PhoneTarget.select(context, it)
        }
        if (target != PhoneTarget.Android) {
            GuestPhoneSettings(target)
            return@PageScaffold
        }
        if (status.sdkInt >= Prerequisites.MIN_SDK) AndroidTransportPicker(status.shellTransport, onSelectTransport)
        GroupLabel(stringResource(R.string.settings_status))
        GroupCard {
            val (a11yText, a11yTone) = StatusCopy.accessibilityValue(status.accessibility)
            ListRow(
                DeckIcons.Hand, stringResource(R.string.settings_a11y), first = true,
                onClick = check.problems.firstOrNull { it is Problem.Accessibility }?.let { { onProblem(it) } },
            ) { RowValue(a11yText, a11yTone) }
            // 安卓 12 以下手机功能不可用,不列这一行(系统版本那一行已说明)
            if (status.sdkInt >= Prerequisites.MIN_SDK) {
                val helper = status.builtinShell
                val (hText, hTone) = PhoneSetupCopy.statusValue(helper)
                val reconnect = PhoneSetupCopy.canReconnect(helper)
                ListRow(
                    DeckIcons.Link, PhoneSetupCopy.ROW_TITLE,
                    // 右边的值已说明状态;只有连不上时才在下面说原因
                    if (reconnect && helper is BuiltinShellStatus.Failed) PhoneSetupCopy.failure(helper.reason).title else null,
                    onClick = { onProblem(Problem.PhoneHelper(helper)) },
                ) { if (reconnect) RowValue(PhoneSetupCopy.RECONNECT, ValueTone.Link) else RowValue(hText, hTone) }
                val shizuku = status.shizuku
                val shizukuValue = stringResource(
                    when {
                        !shizuku.installed -> R.string.phone_shizuku_not_installed
                        !shizuku.running -> R.string.phone_shizuku_not_running
                        !shizuku.permissionGranted -> R.string.phone_shizuku_perm_needed
                        else -> R.string.phone_shizuku_ready
                    }
                )
                val shizukuTone = when {
                    shizuku.ready -> ValueTone.Ok
                    !shizuku.permissionGranted && shizuku.running -> ValueTone.Bad
                    status.shellTransport == ShellTransport.Shizuku -> ValueTone.Bad
                    else -> ValueTone.Plain
                }
                ListRow(
                    DeckIcons.Shield,
                    stringResource(R.string.phone_shizuku_group),
                    null,
                    onClick = if (!shizuku.ready) null else if (shizuku.installed || shizuku.running) onGrantShizuku else onOpenShizukuGuide,
                    modifier = Modifier.testTag("phone-shizuku-status"),
                ) { RowValue(shizukuValue, shizukuTone) }
            }
            val tooOld = status.sdkInt < Prerequisites.MIN_SDK
            val focusWarning = Problem.FocusMayLeak in check.problems
            ListRow(
                DeckIcons.Phone, stringResource(R.string.settings_system_version),
                when {
                    tooOld -> stringResource(R.string.settings_android, androidRelease)
                    focusWarning -> stringResource(R.string.settings_android_focus, androidRelease)
                    else -> null
                },
                onClick = when {
                    tooOld -> ({ onProblem(Problem.SystemTooOld) })
                    focusWarning -> ({ onProblem(Problem.FocusMayLeak) })
                    else -> null
                },
            ) {
                when {
                    tooOld -> RowValue(stringResource(R.string.pill_unsupported), ValueTone.Bad)
                    focusWarning -> RowValue(stringResource(R.string.pill_available), ValueTone.Plain)
                    else -> RowValue(stringResource(R.string.settings_android, androidRelease))
                }
            }
        }
        if (status.sdkInt >= Prerequisites.MIN_SDK) {
            val shizuku = status.shizuku
            GroupLabel(stringResource(R.string.phone_shizuku_group))
            if (!shizuku.ready) {
                FooterNote(stringResource(R.string.phone_shizuku_unavailable_note))
            }
            GroupCard {
                if (!shizuku.ready) {
                    // 没有 Shizuku 权限时整组不可用，只留一个交给 Deck 去装的入口。
                    ListRow(
                        DeckIcons.Shield,
                        stringResource(R.string.phone_shizuku_install_authorize),
                        stringResource(R.string.phone_shizuku_install_authorize_sub),
                        first = true,
                        onClick = {
                            val message = context.getString(R.string.phone_shizuku_install_prompt)
                            (context.applicationContext as? DeckApp)?.chat?.input(message)
                            Toast.makeText(context, R.string.phone_shizuku_install_queued, Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.testTag("phone-shizuku-install"),
                    ) { RowChevron() }
                } else {
                    val actionTitle = stringResource(
                        if (shizuku.running && !shizuku.permissionGranted) R.string.phone_shizuku_grant
                        else R.string.phone_shizuku_open_app
                    )
                    ListRow(
                        DeckIcons.Shield,
                        actionTitle,
                        first = true,
                        onClick = if (shizuku.installed || shizuku.running) onGrantShizuku else onOpenShizukuGuide,
                        modifier = Modifier.testTag("phone-shizuku-action"),
                    ) { RowChevron() }
                    if (!shizuku.installed || !shizuku.running) {
                        ListRow(
                            DeckIcons.Book,
                            stringResource(R.string.phone_shizuku_guide),
                            onClick = onOpenShizukuGuide,
                            modifier = Modifier.testTag("phone-shizuku-guide"),
                        ) { RowChevron() }
                    }
                }
            }
            FooterNote(stringResource(R.string.phone_shizuku_footer))

            GroupLabel(stringResource(R.string.phone_channel))
            GroupCard {
                ListRow(DeckIcons.Link, PhoneSetupCopy.REPAIR, first = true, onClick = onRepair) {
                    RowChevron()
                }
                val paired = status.wirelessPaired ?: (status.builtinShell != BuiltinShellStatus.NotPaired)
                ListRow(
                    DeckIcons.Close, PhoneSetupCopy.UNPAIR,
                    titleColor = if (paired) DeckTheme.colors.bad else DeckTheme.colors.ink3,
                    tone = if (paired) TileTone.Bad else TileTone.Neutral,
                    onClick = if (paired) ({ confirmUnpair = true }) else null,
                )
            }
            DetailNote(
                PhoneSetupCopy.usageSummary(status.helperRestart),
                PhoneSetupCopy.usageNote(status.helperRestart),
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            )
        }
        if (!BuildConfig.HARNESS_PRODUCT) GroupCard {
            ListRow(DeckIcons.Link, stringResource(R.string.guest_mode_title), first = true, onClick = onGuestExecution) {
                RowChevron()
            }
        }
    }
    if (confirmUnpair) {
        DeckDialog(
            onDismissRequest = { confirmUnpair = false },
            title = { Text(PhoneSetupCopy.UNPAIR_TITLE) },
            text = { Text(PhoneSetupCopy.UNPAIR_BODY) },
            confirmButton = {
                TextButton({ confirmUnpair = false; onUnpair() }) { Text(PhoneSetupCopy.UNPAIR_CONFIRM, color = DeckTheme.colors.bad) }
            },
            dismissButton = { TextButton({ confirmUnpair = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

// ---------- 通知 ----------
