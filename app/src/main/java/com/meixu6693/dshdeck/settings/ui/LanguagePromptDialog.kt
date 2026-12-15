package com.meixu6693.dshdeck.settings.ui

import android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
import android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.ui.components.DeckDialog
import com.meixu6693.dshdeck.ui.components.RadioRow
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType

/**
 * Filter matching a query against localized name, language tag, and common synonyms.
 */
internal fun filterLanguages(query: String): List<AppLanguage> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return AppLanguage.entries
    return AppLanguage.entries.filter { l ->
        val name = l.name.lowercase()
        val tag = l.tag?.lowercase().orEmpty()
        name.contains(q) || tag.contains(q) || when (l) {
            AppLanguage.System -> "system follow 跟随系统"
            AppLanguage.SimplifiedChinese -> "chinese 简体中文 中文"
            AppLanguage.TraditionalChinese -> "chinese 繁體中文 繁体中文 中文"
            AppLanguage.English -> "english 英文 英语"
            AppLanguage.Japanese -> "japanese 日本語 日文 日语"
            AppLanguage.Korean -> "korean 한국어 韩文 韩语"
            AppLanguage.Spanish -> "spanish español 西班牙语"
            AppLanguage.Portuguese -> "portuguese português 葡萄牙语"
            AppLanguage.Russian -> "russian русский 俄语"
            AppLanguage.Indonesian -> "indonesian bahasa 印尼语"
            AppLanguage.Arabic -> "arabic العربية 阿拉伯语"
            AppLanguage.Persian -> "persian فارسی 波斯语"
            AppLanguage.Turkish -> "turkish türkçe 土耳其语"
            AppLanguage.Vietnamese -> "vietnamese tiếng việt 越南语"
        }.lowercase().contains(q)
    }
}

/**
 * The dialog measures its scrollable body separately from its fixed action row, including with the keyboard open.
 */
@Composable
internal fun LanguagePromptDialog(
    initial: AppLanguage,
    onConfirm: (AppLanguage) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by rememberSaveable { mutableStateOf(initial) }
    var query by rememberSaveable { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val colors = DeckTheme.colors
    val filtered = remember(query) { filterLanguages(query) }

    DeckDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.language_prompt_title)) },
        text = {
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            DisposableEffect(window) {
                val previousMode = window?.attributes?.softInputMode
                if (window != null && previousMode != null) {
                    val resizeMode = (previousMode and SOFT_INPUT_MASK_ADJUST.inv()) or SOFT_INPUT_ADJUST_RESIZE
                    window.setSoftInputMode(resizeMode)
                }
                onDispose { if (window != null && previousMode != null) window.setSoftInputMode(previousMode) }
            }
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    stringResource(R.string.language_prompt_hint),
                    Modifier.padding(bottom = 10.dp),
                )
                // Dynamic Search Field
                var searchFocused by remember { mutableStateOf(false) }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .clip(DeckShapes.Pill)
                        .background(colors.fill)
                        .then(if (searchFocused) Modifier.border(1.dp, colors.accent, DeckShapes.Pill) else Modifier)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(DeckIcons.Search, null, Modifier.size(16.dp), tint = colors.ink3)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(stringResource(R.string.language_search_hint), style = DeckType.Caption, color = colors.ink3, maxLines = 1)
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            modifier = Modifier.fillMaxWidth().testTag("language-prompt-search")
                                .onFocusChanged { searchFocused = it.isFocused },
                            singleLine = true,
                            textStyle = DeckType.Caption.copy(color = colors.ink),
                            cursorBrush = SolidColor(colors.accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                        )
                    }
                    if (query.isNotEmpty()) {
                        Box(
                            Modifier.size(22.dp).clip(CircleShape).clickable { query = "" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(DeckIcons.Close, null, Modifier.size(12.dp), tint = colors.ink3)
                        }
                    }
                }

                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                ) {
                    if (filtered.isEmpty()) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                stringResource(R.string.file_library_empty),
                                style = DeckType.Caption,
                                color = colors.ink3,
                            )
                        }
                    } else {
                        filtered.forEachIndexed { index, l ->
                            RadioRow(
                                title = languageLabel(l),
                                selected = selected == l,
                                onClick = { selected = l },
                                first = index == 0,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(selected) },
                modifier = Modifier.testTag("language-prompt-confirm"),
            ) {
                Text(stringResource(R.string.language_prompt_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.language_prompt_dismiss))
            }
        },
    )
}
