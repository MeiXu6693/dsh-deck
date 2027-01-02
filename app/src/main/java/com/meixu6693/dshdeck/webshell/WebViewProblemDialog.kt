package com.meixu6693.dshdeck.webshell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.ui.components.ButtonKind
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.components.DeckDialog
import com.meixu6693.dshdeck.ui.components.DialogButton
import com.meixu6693.dshdeck.ui.copyDiagnostics
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType

/** Independent of DSH, the feedback plugin and WebView itself. Copy only the visible diagnostic. */
@Composable
internal fun WebViewProblemDialog(
    problem: WebViewProblem,
    dismiss: () -> Unit,
    retry: () -> Unit,
    local: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val colors = DeckTheme.colors
    val title = when (problem.entry) {
        WebEntry.Local -> R.string.web_start_local
        WebEntry.Direct, WebEntry.DirectWindow -> R.string.web_start_direct
        else -> R.string.web_start_remote
    }
    val reason = when (problem.stage) {
        WebViewProblem.Stage.Initialization -> R.string.web_start_init
        WebViewProblem.Stage.Controller -> R.string.remote_unsupported
        WebViewProblem.Stage.Navigation -> R.string.web_start_navigation
        WebViewProblem.Stage.Renderer -> R.string.web_start_renderer
        WebViewProblem.Stage.EmptyRoot -> if (problem.error?.parseHint == true) R.string.web_start_parse
            else R.string.web_start_empty
    }
    DeckDialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(reason))
                Surface(color = colors.fill, shape = DeckShapes.Chip, modifier = Modifier.fillMaxWidth()) {
                    Text(problem.diagnostics, Modifier.padding(12.dp), fontFamily = FontFamily.Monospace,
                        style = DeckType.Hint, color = colors.ink)
                }
                Text(stringResource(R.string.web_start_feedback), style = DeckType.Caption, color = colors.ink2)
                DeckButton(stringResource(R.string.diagnostics_copy),
                    { copyDiagnostics(context, problem.diagnostics) }, Modifier.fillMaxWidth(), kind = ButtonKind.Tonal)
                if (problem.offerCompatibility) CompatibilityDownload()
            }
        },
        dismissButton = {
            val label = when {
                local != null -> R.string.remote_local_ready
                problem.stage == WebViewProblem.Stage.Initialization ||
                    problem.stage == WebViewProblem.Stage.Renderer -> R.string.web_start_close
                else -> R.string.web_start_view
            }
            DialogButton(stringResource(label), local ?: dismiss, kind = ButtonKind.Secondary)
        },
        confirmButton = { DialogButton(stringResource(R.string.remote_retry_now), retry) },
    )
}
