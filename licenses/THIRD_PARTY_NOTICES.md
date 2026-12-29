# Third-party notices

## Mika

- [Mika](https://github.com/wangzan101/Mika/tree/v0.1.52), Copyright 2026 wangzan101, [Apache-2.0](Apache-2.0.txt).
- Deck changes include package renaming, runtime integration and remote host support. See [NOTICE](../NOTICE).

## 通话功能（calls/）实现

- Source: https://github.com/DzsGatsby/FlashPhone（保留原有 Apache-2.0 许可的上游组件）
- License: Apache-2.0
- Usage: 通话功能（拨号、接听、挂断、AI 接听、人工接管、PCM 音频桥、实时语音客户端）按上游
  Apache-2.0 许可并入,涉及:
  - `app/src/main/java/com/meixu6693/dshdeck/calls/`
  - `app/src/main/java/com/meixu6693/dshdeck/cap/phone/shell/ShellCallAudio.kt`
  - `core/src/main/kotlin/com/meixu6693/dshdeck/core/calls/`
  - `app/src/test/java/com/meixu6693/dshdeck/calls/`
  - `app/src/test/java/com/meixu6693/dshdeck/cap/phone/shell/ShellCallAudioTest.kt`
  - `app/src/test/java/com/meixu6693/dshdeck/ui/CallDeviceReadinessTest.kt`
  - `core/src/test/kotlin/com/meixu6693/dshdeck/core/mcp/McpCallToolsTest.kt`
- Modifications: 默认问候语等产品文案按 DSH Deck 调整为「DSH Deck AI 电话助手」,相关测试断言随之同步。
- Additional port: FlashPhone v1.1.6–v1.1.12 (through `8bcd8d89a20141f47d4d24c61debc42dabaa2676`):
  foreground voice briefing (`calls/briefing/`, `ui/CallVoiceBriefingHost.kt`), call-bound DTMF
  (`CallDtmfExecutor`, `ui/CallDtmfKeypad.kt`), protocol/ASR fixes and their unit/UI tests.
  Adapted to DSH Deck voice profiles, provider interface, existing task form, theme and translations;
  FlashPhone standalone navigation, recording and remote-device services are not included.
- Follow-up port: FlashPhone v1.1.13 (`554e69207de151329f71821f915cde997f8e69fc`),
  per-carrier-call task binding and compact latest-transcript context; adapted to DSH Deck's
  existing call card and transcript role labels, with ownership/lifetime regressions.
- Service: 实时语音经火山引擎（Volcengine）的 WebSocket 接口,凭证由用户在通话设置页填写。

## scrcpy

- Project: https://github.com/Genymobile/scrcpy
- License: Apache-2.0
- Usage: 以 shell 身份取得系统上下文(ActivityThread / 伪装包名的 Context)的做法仿照 scrcpy。
  源文件头部保留出处:
  - `app/src/main/java/com/meixu6693/dshdeck/shell/ShellContext.kt`

## Apache Commons Compress

- Project: https://commons.apache.org/
- Artifact: `org.apache.commons:commons-compress:1.28.0`
- License: Apache-2.0
- Usage: 以库的形式依赖,用于辅助处理旧归档与删除目录树
  (`core/src/main/kotlin/com/meixu6693/dshdeck/core/cap/sandbox/RootfsExtractor.kt`);Appine 运行环境改由上游 importRootfs 导入。
- NOTICE:

```
Apache Commons Compress
Copyright 2002-2025 The Apache Software Foundation

This product includes software developed at
The Apache Software Foundation (https://www.apache.org/).
```

## Apache Commons Codec

- Project: https://commons.apache.org/
- Artifact: `commons-codec:commons-codec:1.19.0`
- License: Apache-2.0
- Usage: Apache Commons Compress 的传递依赖。
- NOTICE:

```
Apache Commons Codec
Copyright 2002-2025 The Apache Software Foundation

This product includes software developed at
The Apache Software Foundation (https://www.apache.org/).
```

## Apache Commons IO

- Project: https://commons.apache.org/
- Artifact: `commons-io:commons-io:2.20.0`
- License: Apache-2.0
- Usage: Apache Commons Compress 的传递依赖。
- NOTICE:

```
Apache Commons IO
Copyright 2002-2025 The Apache Software Foundation

This product includes software developed at
The Apache Software Foundation (https://www.apache.org/).
```

## Apache Commons Lang

- Project: https://commons.apache.org/
- Artifact: `org.apache.commons:commons-lang3:3.18.0`
- License: Apache-2.0
- Usage: Apache Commons Compress 的传递依赖。
- NOTICE:

```
Apache Commons Lang
Copyright 2001-2025 The Apache Software Foundation

This product includes software developed at
The Apache Software Foundation (https://www.apache.org/).
```

## Kotlin 标准库

- Project: https://kotlinlang.org/
- Artifacts: `org.jetbrains.kotlin:kotlin-stdlib:2.1.20`、`kotlin-stdlib-common:2.1.20`、`kotlin-stdlib-jdk7:1.9.10`、
  `kotlin-stdlib-jdk8:1.9.10`;`org.jetbrains:annotations:23.0.0`
- License: Apache-2.0(依据各自 POM)
- Usage: 以库的形式依赖,打进 APK。

## kotlinx.coroutines

- Project: https://github.com/Kotlin/kotlinx.coroutines
- Artifacts: `org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0`、`kotlinx-coroutines-core-jvm:1.9.0`、`kotlinx-coroutines-android:1.9.0`
- License: Apache-2.0(依据各自 POM)
- Usage: 以库的形式依赖,打进 APK。

## kotlinx.serialization

- Project: https://github.com/Kotlin/kotlinx.serialization
- Artifacts: `org.jetbrains.kotlinx:kotlinx-serialization-core:1.7.3`、`kotlinx-serialization-json:1.7.3`(及其 `-jvm` 变体)
- License: Apache-2.0(依据各自 POM)
- Usage: 以库的形式依赖,打进 APK。

## OpenTelemetry

- Project: https://github.com/open-telemetry/opentelemetry-proto-java
- Artifacts: OTLP trace, common, resource and collector schemas from `io.opentelemetry.proto:opentelemetry-proto:1.11.1-alpha` (build-time only).
- License: Apache-2.0
- Usage: Generate lite OTLP trace messages.

## Protocol Buffers

- Project: https://github.com/protocolbuffers/protobuf
- Artifact: `com.google.protobuf:protobuf-javalite:4.36.2`
- License: BSD-3-Clause (see `app/src/main/assets/licenses/Protocol-Buffers.txt`).
- Usage: Official OTLP messages.

## OkHttp

- Project: https://square.github.io/okhttp/
- Artifact: `com.squareup.okhttp3:okhttp:4.12.0`
- License: Apache-2.0(依据 POM)
- Usage: 以库的形式依赖,用于访问模型接口。

## Okio

- Project: https://github.com/square/okio/
- Artifacts: `com.squareup.okio:okio:3.6.0`、`okio-jvm:3.6.0`
- License: Apache-2.0(依据各自 POM)
- Usage: OkHttp 的依赖。

## AndroidX(含 Jetpack Compose)

- Project: https://developer.android.com/jetpack/androidx
- License: Apache-2.0(依据各自 POM;`androidx.compose:compose-bom:2024.12.01` 只是版本清单,不含代码)
- Artifacts(release 运行时类路径里的全部 AndroidX 组件):
  - Compose 1.7.6:`compose.runtime:runtime`、`runtime-saveable`;`compose.ui:ui`、`ui-geometry`、`ui-graphics`、`ui-text`、
    `ui-unit`、`ui-util`;`compose.foundation:foundation`、`foundation-layout`;`compose.animation:animation`、`animation-core`;
    `compose.material:material-icons-core`、`material-ripple`(以上各含 `-android` 变体)
  - `compose.material3:material3:1.3.1`
  - `activity:activity`、`activity-ktx`、`activity-compose`:1.9.3
  - `window:window`、`window-core`:1.3.0(折叠姿态与铰链信息)
  - `lifecycle:*`(common、common-java8、livedata-core、process、runtime、runtime-compose、runtime-ktx、viewmodel、
    viewmodel-ktx、viewmodel-savedstate):2.8.3
  - `core:core`、`core-ktx`:1.13.1;`annotation:annotation`:1.8.1;`annotation-experimental`:1.4.1;
    `arch.core:core-common`、`core-runtime`:2.2.0;`collection:collection`、`collection-ktx`:1.4.4;
    `savedstate:savedstate`、`savedstate-ktx`:1.2.1;`emoji2:emoji2`:1.3.0;`profileinstaller`:1.3.1;
    `startup:startup-runtime`:1.1.1;`concurrent:concurrent-futures`:1.1.0;`autofill`:1.0.0;
    `customview:customview-poolingcontainer`:1.0.0;`graphics:graphics-path`:1.0.1;`interpolator`:1.0.0;
    `tracing`:1.0.0;`versionedparcelable`:1.1.1;`webkit:webkit`:1.12.1(内置浏览器)
- Usage: 界面与系统组件库,打进 APK。

## Debian GNU/Linux

- First setup downloads the Debian 13 arm64 root filesystem and packages from signed repositories.
- See [runtime sources](../tools/appine/README.md), https://sources.debian.org/ and the guest's per-package copyright files under `/usr/share/doc/`. Run `dpkg-query -W` for installed versions.

## Guava ListenableFuture(由 AndroidX 库引入)

- Project: https://github.com/google/guava
- Artifact: `com.google.guava:listenablefuture:1.0` — Apache-2.0(依 Maven POM)
- Usage: 作为库依赖使用,未修改其代码。

## ZXing

- Project: https://github.com/zxing/zxing
- Artifact: `com.google.zxing:core:3.5.3`
- License: Apache-2.0(依据 Maven POM)
- Usage: 以库的形式依赖,未修改其代码;只用于在 Android 本机生成微信绑定二维码。

## commonmark-java

- Project: https://github.com/commonmark/commonmark-java
- Artifacts: `org.commonmark:commonmark:0.30.1`、`commonmark-ext-gfm-tables:0.30.1`、`commonmark-ext-gfm-strikethrough:0.30.1`
- License: BSD-2-Clause
- Usage: 以库的形式依赖,未修改其代码;把对话里回答的 Markdown 解析成语法树,再由 DSH Deck 自己的界面代码显示
  (`app/src/main/java/com/meixu6693/dshdeck/ui/MarkdownModel.kt`)。
- License text:

```
Copyright (c) 2015, Atlassian Pty Ltd
All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are met:

* Redistributions of source code must retain the above copyright notice, this
  list of conditions and the following disclaimer.

* Redistributions in binary form must reproduce the above copyright notice,
  this list of conditions and the following disclaimer in the documentation
  and/or other materials provided with the distribution.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE
FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER
CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
```

## xterm.js

- Project: https://github.com/xtermjs/xterm.js
- Version: `@xterm/xterm` 5.5.0, `@xterm/addon-fit` 0.10.0
- License: MIT
- Usage: 用户终端页面的终端仿真器，随 APK 打包在 `app/src/main/assets/terminal/`。

```
Copyright (c) 2017-2019, The xterm.js authors (https://github.com/xtermjs/xterm.js)
Copyright (c) 2014-2016, SourceLair Private Company (https://www.sourcelair.com)
Copyright (c) 2012-2013, Christopher Jeffrey (https://github.com/chjj/)

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
```

## Shizuku API

- Project: https://github.com/RikkaApps/Shizuku-API
- Artifacts: `dev.rikka.shizuku:api:13.1.5`, `dev.rikka.shizuku:provider:13.1.5`
- License: Apache-2.0
- Usage: Library dependency used to optionally bind a local privileged user service when Shizuku is already installed, running, and authorized by the user.
## MCP 服务品牌 logo（mcp/mcp-logos.json）

- Source: https://www.npmjs.com/package/simple-icons（Simple Icons, 钉死版本 16.38.1 + 14.11.0 + 11.15.0）
- License: CC0 1.0（图标字形本体）;各品牌标志（GitHub、Slack、OpenAI、Google、Notion 等）仍归各自品牌所有,仅在此用于「可连接的服务」标识。
- Usage: `app/src/main/assets/mcp/mcp-logos.json` 里的品牌轮廓 path 与官方品牌色,由 `tools/mcp/build_logos.py` 生成,供 `McpLogos` 在服务目录/列表/管理页渲染为自着色矢量图标。

## MCP 服务品牌 logo 补充集（mcp/mcp-logos.json）

- Source: https://www.npmjs.com/package/@lobehub/icons-static-svg（Lobe Icons, 钉死版本 1.106.0）,只补上一节图标集没有的 AI/搜索服务（Cohere、Groq、xAI、Tencent Cloud 等）
- License: MIT;各品牌标志仍归各自品牌所有,仅在此用于「可连接的服务」标识。
- Usage: 同上,由 `tools/mcp/build_logos.py` 取单色 path 写进 `app/src/main/assets/mcp/mcp-logos.json`。

```text
MIT License

Copyright (c) 2023 LobeHub

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## DeepSeek Harness artwork

- Source: https://github.com/deepseek-ai/deepseek-harness/blob/a9840f055f0091a3b729191a82fed28025ded3e1/apps/web/public/favicon.svg
- Dark variant: https://github.com/deepseek-ai/deepseek-harness/blob/a9840f055f0091a3b729191a82fed28025ded3e1/apps/web/public/favicon-dark.svg
- Usage: The original mark is used in the Android launcher, notification, in-app and desktop icons. The splash animation uses the original `breach-atlas.webp` from `@deepseek-ai/dsh-client-ui-brand-official`.
- Brand owner: DeepSeek. DSH Deck is an independent project using DeepSeek Harness. See the [DeepSeek Harness brand guidelines](https://github.com/deepseek-ai/deepseek-harness/blob/master/BRAND_GUIDELINES.md).

- Running whale: `@deepseek-ai/dsh-client-ui-chat@0.4.0-rc.1/src/client/assets/running-whale@2x.png`. Original frames packed into a lossless WebP atlas for Android floating controls.

```text
MIT License

Copyright (c) 2026 DeepSeek

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## DSH Deck plugins

- The Android bridge plugins previously installed from npm are not part of this single-APK offline build.
- DSH runs inside the Appine guest after the user selects an npm channel; profile patches in assets/harness only configure
  official DSH prompts/plugins and the Deck host-control plugin (source in this repository).
- Plugin installation/update remains available through DSH's own plugin page when the user enables networking.

## Appine runtime

- The default Janux APK omits `libappine.so`. Returning to an existing Appine installation downloads the verified library. See the [runtime manifest](../app/src/main/assets/appine/MANIFEST.json).
- Copyright (C) 2026 Matthew Lee. Appine is licensed under AGPL-3.0-or-later.
  [Source and build instructions](https://github.com/mthli/appine/tree/f1157d728691d33fe69e5ad66b33068ca571aa1a).
  The APK includes the license and the Fuchsia BSD notice under assets/licenses.
  See [runtime sources and build inputs](../tools/appine/README.md).

## Node.js

- Version: 26.x (module ABI 147), downloaded from nodejs.org on the device.
- License: [MIT and bundled notices](https://github.com/nodejs/node/blob/v26.x/LICENSE).
- Platform: Linux arm64 glibc; no Node 24 fallback is included.

## DeepSeek Harness (DSH)

The user selects the latest or alpha channel on first launch. npm installs the exact selected
release and its dependencies in the Appine store. The installed packages contain their own notices.
The APK contains the Deck integration and no copy of the DSH npm distribution.

## Koffi

npm installs Koffi 3.1.3 (MIT) alongside DSH. The installer checks the glibc arm64 module before activation.

## pnpm

After the user chooses a DSH channel, Deck downloads the npm 11.21.3 CLI and verifies
its SHA-512 checksum. The CLI installs pnpm 11.29.0 (MIT) with DSH. Each downloaded
distribution provides its own package and license files.

## Deck web and command-line dependencies

The first npm install requests dsh-deck-bridge@latest. The Deck integration includes
the touch and phone components supplied with the bundle. See the installed package
notices for their exact versions and terms. The project licenses are Apache-2.0
for Bridge and Touch and GPL-3.0-only for Phone.

## Janux

- [Oronix source and build files](https://github.com/Era-Nova/oronix/tree/37aebb101d30d3eb3bad75fc04be830e75681bae/janux). Unmodified arm64 Janux executable from Oronix 0.5.10. See the upstream [GPL v3 license](https://github.com/Era-Nova/oronix/blob/37aebb101d30d3eb3bad75fc04be830e75681bae/LICENSE) and [input verification](../tools/janux/README.md).
- The Janux installer uses Alpine 3.21 packages and a pinned Nix closure. Inspect installed versions with `apk info -v` and `nix-store -qR`. Sources are available from [Alpine aports](https://gitlab.alpinelinux.org/alpine/aports/-/tree/3.21-stable) and [Nixpkgs](https://github.com/NixOS/nixpkgs/tree/39b5f66b5e5b20ccd09f8bb68dfb44126068fe94).

## Bubblewrap

- [Bubblewrap source](https://github.com/containers/bubblewrap/tree/2a76602a8c71f36c1527cf9fc3417d9149822e0c), LGPL-2.1-or-later. Deck limits device mappings and uses a private tmpfs for shared memory in the Janux build. See the [patch](../tools/janux/android-devices.patch), [build script](../tools/janux/build-bwrap.sh) and [license](../app/src/main/assets/licenses/LGPL-2.1.txt).
