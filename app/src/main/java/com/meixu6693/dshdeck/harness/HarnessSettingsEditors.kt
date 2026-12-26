package com.meixu6693.dshdeck.harness

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.meixu6693.dshdeck.R

/** 「只读 / 工作区写 / 完全权限 / 自动审查」的显示名;未知模式原样显示 id。 */
@Composable
internal fun permissionModeLabel(mode: String?): String = when {
    mode.isNullOrEmpty() -> stringResource(R.string.hsettings_unavailable)
    mode == "read-only" -> stringResource(R.string.hsettings_preset_readonly)
    mode == "workspace-write" -> stringResource(R.string.hsettings_preset_workspace)
    mode == "danger-full-access" -> stringResource(R.string.hsettings_preset_full)
    mode == "auto-review" -> stringResource(R.string.hsettings_preset_auto_review)
    else -> mode.orEmpty()
}

/** 宿主返回的 reason code → 本地化说明;未知 code 原样显示。 */
@Composable
internal fun permissionModeReason(reason: String?): String? = when {
    reason.isNullOrEmpty() -> null
    reason == "no_unconfined_channel" -> stringResource(R.string.hsettings_preset_full_unavailable)
    reason == "verification_required" -> stringResource(R.string.hsettings_mode_reason_verification_required)
    else -> stringResource(R.string.hsettings_mode_reason_unknown, reason.orEmpty())
}
