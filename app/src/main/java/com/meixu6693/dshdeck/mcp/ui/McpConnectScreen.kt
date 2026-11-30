package com.meixu6693.dshdeck.mcp.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.cap.mcp.McpPreset
import com.meixu6693.dshdeck.core.cap.mcp.McpPresetField
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.ui.components.ButtonKind
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.GroupLabel
import com.meixu6693.dshdeck.ui.components.InputRow
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.components.PageBackground
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.TileTone
import com.meixu6693.dshdeck.ui.components.TopBar
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType

/** 设置 › MCP 服务器 › 引导式连接:只呈现预设声明的字段,连接/授权/确认包/成功/失败按 [McpConnectorState]。 */
@Composable
fun McpConnectScreen(
    connector: McpConnectorState,
    onDone: () -> Unit,
    onBack: () -> Unit,
) {
    val stage by connector.stage.collectAsState()
    val context = LocalContext.current
    val langTag = remember(context) { AppLanguage.resolved(context).tag ?: "en" }
    val openBrowser: (String) -> Unit = remember(context) { { link ->
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(link))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } }

    when (val s = stage) {
        McpConnectStage.Browsing -> Unit
        is McpConnectStage.Form -> ConnectForm(s.preset, s, langTag, openBrowser, connector, onBack)
        is McpConnectStage.Connected -> ConnectSuccess(s.tools, onDone, onBack)
    }
}

@Composable
private fun ConnectForm(
    preset: McpPreset,
    form: McpConnectStage.Form,
    langTag: String,
    openBrowser: (String) -> Unit,
    connector: McpConnectorState,
    onBack: () -> Unit,
) {
    val c = DeckTheme.colors
    val category = McpCategory.of(preset)
    val authLabel = stringResource(
        when {
            preset.transport == "stdio" -> R.string.mcp_connect_auth_stdio
            preset.auth == "oauth" -> R.string.mcp_connect_auth_oauth
            preset.auth == "fields" -> R.string.mcp_connect_auth_fields
            else -> R.string.mcp_connect_auth_none
        },
    )
    val spec = preset.packageSpec
    val needsConsent = form.needsPackageConsent && spec != null
    val connecting = form.connecting

    fun value(field: McpPresetField): String =
        if (field.secret) form.secretValues[field.id].orEmpty() else form.values[field.id].orEmpty()

    PageBackground {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars).windowInsetsPadding(WindowInsets.ime)) {
            TopBar(preset.name, DeckIcons.Back, onBack, stringResource(R.string.back))
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            ) {
                GroupCard(Modifier.padding(top = 8.dp)) {
                    ListRow(
                        McpCategory.icon(category), authLabel, subtitle = preset.summary.resolve(langTag), first = true,
                    )
                }
                if (preset.fields.isNotEmpty()) {
                    GroupCard {
                        preset.fields.forEachIndexed { i, field ->
                            InputRow(
                                label = field.label.resolve(langTag),
                                value = value(field),
                                onChange = { connector.updateField(field.id, it) },
                                placeholder = field.help?.resolve(langTag).orEmpty(),
                                first = i == 0,
                                secret = field.secret,
                                modifier = Modifier.testTag("mcp-field-${field.id}"),
                            )
                        }
                    }
                }
                if (needsConsent) {
                    GroupCard {
                        ListRow(
                            DeckIcons.Download, stringResource(R.string.mcp_connect_package_title),
                            subtitle = "${spec.name} ${spec.version}", first = true, tone = TileTone.Warn,
                        )
                        FooterNote(stringResource(R.string.mcp_connect_package_body, spec.name, spec.version, spec.source))
                    }
                }

                val primaryLabel = stringResource(
                    when {
                        needsConsent -> R.string.mcp_connect_package_confirm
                        preset.auth == "oauth" -> R.string.mcp_connect_authorize
                        form.error != null -> R.string.mcp_connect_retry
                        else -> R.string.mcp_connect_connect
                    },
                )
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (connecting) {
                        DeckButton(stringResource(R.string.mcp_connect_cancel), { connector.cancel() }, Modifier.weight(1f), kind = ButtonKind.Secondary)
                    } else {
                        DeckButton(
                            primaryLabel,
                            {
                                when {
                                    needsConsent -> connector.confirmPackage()
                                    preset.auth == "oauth" -> connector.authorize(openBrowser)
                                    else -> connector.connect()
                                }
                            },
                            Modifier.weight(1f).testTag("mcp-connect-action"),
                        )
                    }
                }
                if (connecting) {
                    Text(
                        stringResource(R.string.mcp_connect_connecting), Modifier.padding(top = 8.dp),
                        style = DeckType.Caption, color = c.ink3,
                    )
                } else if (form.error != null) {
                    Text(form.error, Modifier.padding(top = 8.dp), style = DeckType.Caption, color = c.bad)
                }

                GroupLabel(stringResource(R.string.mcp_connect_about))
                GroupCard {
                    ListRow(
                        DeckIcons.Info, stringResource(R.string.mcp_connect_official), first = true,
                        titleColor = c.accent, onClick = { openBrowser(preset.officialSource) },
                    ) { RowChevron() }
                    if (preset.auth == "fields") {
                        ListRow(
                            DeckIcons.Key, stringResource(R.string.mcp_connect_help),
                            titleColor = c.accent, onClick = { openBrowser(preset.officialSource) },
                        ) { RowChevron() }
                    }
                }
                FooterNote(stringResource(R.string.mcp_connect_data_note))
            }
        }
    }
}

@Composable
private fun ConnectSuccess(tools: List<String>, onDone: () -> Unit, onBack: () -> Unit) {
    var showTools by remember { mutableStateOf(false) }
    PageBackground {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars)) {
            TopBar(stringResource(R.string.mcp_connect_success_title), DeckIcons.Back, onBack, stringResource(R.string.back))
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            ) {
                GroupCard(Modifier.padding(top = 8.dp)) {
                    ListRow(
                        DeckIcons.Check, stringResource(R.string.mcp_connect_success_title),
                        subtitle = stringResource(R.string.mcp_connect_success_tools, tools.size), first = true, tone = TileTone.Ok,
                    )
                }
                GroupCard {
                    ListRow(
                        DeckIcons.ListChecks, stringResource(R.string.mcp_connect_view_tools), first = true,
                        onClick = { showTools = !showTools },
                    ) { RowChevron() }
                    if (showTools) tools.forEach { tool -> ListRow(null, tool) }
                }
                DeckButton(stringResource(R.string.mcp_connect_done), onDone, Modifier.fillMaxWidth().padding(top = 12.dp))
            }
        }
    }
}
