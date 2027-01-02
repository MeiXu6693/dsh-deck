package com.meixu6693.dshdeck.about.ui

import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.R
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.DeckCard
import com.meixu6693.dshdeck.ui.components.SubPage
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType

/** 许可证页上第三方组件的数据;与仓库 licenses/THIRD_PARTY_NOTICES.md 的条目一一对应(LicensesTest 核对)。 */
object Licenses {
    data class Entry(val name: String, val license: String, val note: String)

    const val GPL_SOURCE_OFFER =
        "Janux、Bubblewrap 和运行环境软件包的对应源码与构建说明见 github.com/MeiXu6693/dsh-deck 的对应版本标签。" +
            "复核上游版本时可查阅 licenses/THIRD_PARTY_NOTICES.md 和运行时清单。"

    const val RUNTIME_NOTE =
        "在 Janux 中用 apk info -v 查看已安装的 Alpine 软件包，用 nix-store -qR 查询 Nix 依赖。各软件包遵循各自的许可证。"

    val ENTRIES = listOf(
        Entry("Deck", "MPL-2.0", "https://github.com/MeiXu6693/dsh-deck/tree/${BuildConfig.GIT_HASH.takeUnless { it == "dev" } ?: "main"}"),
        Entry("交互设计参考", "Apache-2.0", "悬浮窗、副屏、手机预览和智慧助手的交互设计参考了 Mika。原项目 Copyright 2026 wangzan101，github.com/wangzan101/Mika。"),
        Entry("GVoice Air", "Apache-2.0", "Copyright 2026 ken-0819 (KeYanken). github.com/ken-0819/GVoice-Air v2.0.1。Deck 复用录屏保护，调整了语音助手识别、窗口查询和转接入口。"),
        Entry("唤醒应答中的蛙鸣", "CC0-1.0", "截取自 egomassive 的 Frog.ogg（freesound.org/s/536759）。原录音为 Craig Smith 的 R01-47-Frog Ribbits。"),
        Entry("Janux", "GPL-3.0", "Oronix ${BuildConfig.ORONIX_VERSION}，github.com/Era-Nova/oronix，提交 ${BuildConfig.ORONIX_COMMIT}。"),
        Entry("Bubblewrap", "LGPL-2.1-or-later", "Janux 使用修改版，源码及构建方式见 tools/janux。"),
        Entry("Node.js", "MIT", "Node 26（ABI 147），Linux arm64 glibc，由 Nix 提供。"),
        Entry("DeepSeek Harness (DSH)", "见上游包声明", "首次选择更新通道后从 npm 下载，版本以实际安装记录为准。"),
        Entry("Koffi", "MIT", "DSH 安装时下载并校验 Linux arm64 glibc 模块。"),
        Entry("pnpm", "MIT", "选定通道后与 DSH 一起下载。"),
        Entry("DeepSeek Harness artwork", "DeepSeek 品牌素材", "应用图标和启动动画使用 DeepSeek Harness 的素材。DSH Deck 是独立项目。"),
        Entry("DSH Deck plugins", "Bridge 和 Touch 采用 Apache-2.0", "首次选择通道后下载 Bridge 组合包，其中包含 Android Use（dsh-cua-android）和 Touch。"),
        Entry("Deck web and command-line dependencies", "见各依赖的许可声明", "首次安装时下载 npm 命令行工具。具体版本和许可见已安装的包及第三方声明。"),
        Entry("Apache Commons Compress", "Apache-2.0", "安装 Janux 时解包已校验的 Alpine 根文件系统。Copyright 2002-2025 The Apache Software Foundation."),
        Entry("Apache Commons Codec", "Apache-2.0", "Apache Commons Compress 的依赖。Copyright 2002-2025 The Apache Software Foundation."),
        Entry("Apache Commons IO", "Apache-2.0", "Apache Commons Compress 的依赖。Copyright 2002-2025 The Apache Software Foundation."),
        Entry("Apache Commons Lang", "Apache-2.0", "Apache Commons Compress 的依赖。Copyright 2001-2025 The Apache Software Foundation."),
        Entry("Kotlin 标准库", "Apache-2.0", "kotlin-stdlib 2.4.21 等,以及 JetBrains annotations。https://kotlinlang.org/"),
        Entry("Mozilla GeckoView", "MPL-2.0", "仅兼容版包含 Mozilla GeckoView 162.0.20261218144139。源码与第三方许可见 https://hg.mozilla.org/releases/mozilla-release/rev/b9752a64d66f3a56ba7c6ae2811da23650f41a50"),
        Entry("kotlinx.coroutines", "Apache-2.0", "版本 1.10.2。https://github.com/Kotlin/kotlinx.coroutines"),
        Entry("kotlinx.serialization", "Apache-2.0", "版本 1.7.3。https://github.com/Kotlin/kotlinx.serialization"),
        Entry("OpenTelemetry", "Apache-2.0", "详细 Trace 的 OTLP 消息定义。 https://opentelemetry.io/"),
        Entry("Protocol Buffers", "BSD-3-Clause", "详细 Trace 的 Protobuf 编码。 https://protobuf.dev/"),
        Entry("OkHttp", "Apache-2.0", "版本 4.12.0，用于安装、更新和网络请求。https://square.github.io/okhttp/"),
        Entry("Okio", "Apache-2.0", "版本 3.6.0,OkHttp 的依赖。https://github.com/square/okio/"),
        Entry("AndroidX(含 Jetpack Compose)", "Apache-2.0", "Compose 1.7.6、Material3 1.3.1、Activity 1.9.3、Lifecycle 2.8.3、Core 1.13.1、WebKit 1.12.1 等界面与系统组件库。https://developer.android.com/jetpack/androidx"),
        Entry("Guava ListenableFuture(由 AndroidX 库引入)", "Apache-2.0", "listenablefuture 1.0。https://github.com/google/guava"),
        Entry("scrcpy", "Apache-2.0", "以 shell 身份取得系统上下文的做法仿照 scrcpy,相关源文件头部保留出处。"),
        Entry("通话功能（calls/）实现", "Apache-2.0", "通话功能（拨号、接听、挂断、AI 接听、人工接管、PCM 音频桥、实时语音客户端）按 Apache-2.0 许可并入;实时语音经火山引擎（Volcengine）的 WebSocket 接口。"),
        Entry("Alpine Linux and Nix packages", "各软件包各自的许可证", RUNTIME_NOTE),
        Entry("ZXing", "Apache-2.0", "版本 3.5.3,在设备上识别远程配对二维码。https://github.com/zxing/zxing"),
        Entry("commonmark-java", "BSD-2-Clause", "版本 0.30.1(含表格、删除线扩展),把回答里的 Markdown 解析成结构后显示。Copyright (c) 2015, Atlassian Pty Ltd. https://github.com/commonmark/commonmark-java"),
        Entry("xterm.js", "MIT", "DSH 的终端组件使用 xterm.js 系列包。https://github.com/xtermjs/xterm.js"),
        Entry("Shizuku API", "Apache-2.0", "版本 13.1.5(api 与 provider),仅在设备已安装、启动并授权 Shizuku 时按官方 API 绑定本地助手服务。https://github.com/RikkaApps/Shizuku-API"),
    )
}

@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val showThirdParty = rememberSaveable { mutableStateOf(false) }
    val thirdParty = Licenses.ENTRIES.drop(1)
    val title = stringResource(R.string.licenses_third_party, thirdParty.size)
    if (!showThirdParty.value) {
        BackHandler(onBack = onBack)
        SubPage(AboutCopy.LICENSE_TITLE, onBack) {
            FooterNote(Licenses.ENTRIES.first().note)
            GroupCard {
                ListRow(null, title, first = true, onClick = { showThirdParty.value = true }) { RowChevron() }
            }
            LicenseText("MPL-2.0", Modifier.testTag("license-text"))
        }
        return
    }
    val close = { showThirdParty.value = false }
    BackHandler(onBack = close)
    SubPage(title, close) {
        GroupCard {
            thirdParty.forEachIndexed { i, e ->
                Column {
                    ListRow(null, e.name, e.license, first = i == 0)
                    Text(e.note, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), style = DeckType.Hint, color = DeckTheme.colors.ink2)
                }
            }
        }
        FooterNote(stringResource(R.string.licenses_footer))
        listOf("Apache-2.0", "GPL-3.0", "LGPL-2.1", "Protocol-Buffers")
            .forEach { LicenseText(it) }
    }
}

@Composable
private fun LicenseText(name: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val text = remember(name) {
        context.assets.open("licenses/$name.txt").bufferedReader().use { it.readText().trimEnd() }
    }
    DeckCard(modifier.padding(bottom = 12.dp)) {
        Text(
            text, Modifier.padding(16.dp),
            style = DeckType.Micro.copy(fontFamily = FontFamily.Monospace),
            color = DeckTheme.colors.ink2,
        )
    }
}
