package com.meixu6693.dshdeck.harness

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * 运行环境面板(npm 通道版):显示当前版本,按通道检查并安装。
 *
 * 签名发布目录已退役,这里只调 [HarnessChannelInstaller]。
 */
@Composable
internal fun RuntimePanel(settings: HarnessSettings, onOpenAppUpdates: () -> Unit, standalone: Boolean = false) {
    val context = LocalContext.current.applicationContext
    val runtime = remember(context) { HarnessRuntime(context) }
    var installed by remember { mutableStateOf(runtime.activeVersion) }
    var channel by remember(settings) { mutableStateOf(settings.updateChannel) }
    var snapshot by remember { mutableStateOf(HarnessChannelInstaller.snapshot()) }

    LaunchedEffect(Unit) {
        while (true) {
            snapshot = HarnessChannelInstaller.snapshot()
            installed = runtime.activeVersion
            delay(500)
        }
    }

    Column(Modifier.padding(16.dp)) {
        Text("运行环境版本:" + (installed ?: "未安装"))
        Row {
            for (option in HarnessChannel.entries) {
                TextButton(onClick = {
                    channel = option
                    settings.updateChannel = option
                }) {
                    Text(if (option == channel) "● " + option.tag else option.tag)
                }
            }
        }
        Button(
            onClick = { HarnessChannelInstaller.start(context, channel) },
            enabled = !snapshot.busy,
        ) {
            Text(if (snapshot.busy) "处理中…" else "检查并安装")
        }
        val detail = snapshot.message.takeIf { it.isNotBlank() }
        Text(snapshot.phase.name + (detail?.let { " · " + it } ?: ""))
        TextButton(onClick = onOpenAppUpdates) { Text("应用更新") }
    }
}
