# Third-party notices

## Mozilla GeckoView

- 仅兼容版包含 [GeckoView](https://geckoview.dev) 的 Android arm64 发行包 `org.mozilla.geckoview:geckoview-arm64-v8a:162.0.20261218144139`。Mozilla 及各贡献者保留著作权。Deck 使用原版 Gecko 引擎，不修改其源码。
- [MPL 2.0](https://www.mozilla.org/MPL/2.0/)，[对应版本源代码](https://hg.mozilla.org/releases/mozilla-release/rev/b9752a64d66f3a56ba7c6ae2811da23650f41a50)，[第三方许可声明](https://hg.mozilla.org/releases/mozilla-release/file/b9752a64d66f3a56ba7c6ae2811da23650f41a50/toolkit/content/license.html)。额外组件遵循各自许可证，许可资源随 Gecko 的 `omni.ja` 分发。
- [Mozilla Maven 发行包](https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview-arm64-v8a/162.0.20261218144139/geckoview-arm64-v8a-162.0.20261218144139.aar) 的 SHA-256 为 `969c696efa406e6319cbb0c14e6a9987239cdf7ca149d18590b85bcd43d1d4e9`。资源和原生库清单见 [gecko-arm64.sha256](../tools/janux/gecko-arm64.sha256)。

## 交互设计参考

- Deck 仅在悬浮窗、副屏、手机预览和智慧助手的交互设计上参考了 [Mika](https://github.com/wangzan101/Mika)。这些功能由 Deck 独立维护。
- 原项目署名为 Copyright 2026 wangzan101，许可为 [Apache-2.0](Apache-2.0.txt)。参见 [NOTICE](../NOTICE)。

## GVoice Air

- [GVoice Air v2.0.1](https://github.com/ken-0819/GVoice-Air/tree/67223422fb703459f426bd1ab1b770d7ab8a3f8c), Copyright 2026 ken-0819 (KeYanken), [Apache-2.0](Apache-2.0.txt).
- `app/src/main/java/com/gvoice/air/service/RecorderGuard.java` is unchanged from `src/com/gvoice/air/service/RecorderGuard.java` (SHA-256 `63052d1a1b0e460dfd7b0d1737e5b03dd7d7b7b82541f82381282371900fb2e4`).
- `VoiceInterceptor.java` extracts the assistant path from `VolumeKeyAccessibilityService.java`. Deck routes window events by source and ID, limits fallback lookups, verifies the assistant owner and delivers the handoff to the floating whale. The service lifecycle, settings and microphone consent belong to Deck.
- `OemProfileRegistry.java` contains the voice package lists and the public Android brand and manufacturer checks from upstream `OemProfileRegistry.java` and `DeviceDetector.java`. See [NOTICE](../NOTICE).

## 唤醒应答中的蛙鸣

- 两种音色共用的 `app/src/main/res/raw/wake_frog.pcm` 取自 egomassive 在 Freesound 发布的 [Frog.ogg](https://freesound.org/people/egomassive/sounds/536759/)。原录音为 Craig Smith 的 *R01-47-Frog Ribbits*。来源页标注 [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)。
- 从[高质量预览](https://cdn.freesound.org/previews/536/536759_1415754-hq.mp3)截取 90–330 毫秒的一声蛙鸣，转为 24 kHz 单声道 16 位小端 PCM，开头 5 毫秒淡入，结尾 20 毫秒淡出。

## scrcpy

- Project: https://github.com/Genymobile/scrcpy
- License: Apache-2.0
- Usage: 以 shell 身份取得系统上下文(ActivityThread / 伪装包名的 Context)的做法仿照 scrcpy。
  源文件头部保留出处:
  - `app/src/main/java/com/meixu6693/dshdeck/cap/phone/shell/ShellContext.kt`

## Apache Commons Compress

- Project: https://commons.apache.org/
- Artifact: `org.apache.commons:commons-compress:1.28.0`
- License: Apache-2.0
- Usage: Janux 通过 `core/src/main/kotlin/com/meixu6693/dshdeck/core/cap/sandbox/RootfsExtractor.kt`
  读取已校验的 Alpine 根文件系统归档。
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
- Artifacts: `org.jetbrains.kotlin:kotlin-stdlib:2.4.21`、`kotlin-stdlib-common:2.4.21`、`kotlin-stdlib-jdk7:1.9.10`、
  `kotlin-stdlib-jdk8:1.9.10`;`org.jetbrains:annotations:23.0.0`
- License: Apache-2.0(依据各自 POM)
- Usage: 以库的形式依赖,打进 APK。

## kotlinx.coroutines

- Project: https://github.com/Kotlin/kotlinx.coroutines
- Artifacts: `org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2`、`kotlinx-coroutines-core-jvm:1.10.2`、`kotlinx-coroutines-android:1.10.2`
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
- Usage: 安装、更新和应用网络请求。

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
  - `lifecycle:*`(common、common-java8、livedata-core、process、runtime、runtime-compose、runtime-ktx、viewmodel、
    viewmodel-ktx、viewmodel-savedstate):2.8.3
  - `core:core`、`core-ktx`:1.13.1;`annotation:annotation`:1.8.1;`annotation-experimental`:1.4.1;
    `arch.core:core-common`、`core-runtime`:2.2.0;`collection:collection`、`collection-ktx`:1.4.4;
    `savedstate:savedstate`、`savedstate-ktx`:1.2.1;`emoji2:emoji2`:1.3.0;`profileinstaller`:1.3.1;
    `startup:startup-runtime`:1.1.1;`concurrent:concurrent-futures`:1.1.0;`autofill`:1.0.0;
    `customview:customview-poolingcontainer`:1.0.0;`graphics:graphics-path`:1.0.1;`interpolator`:1.0.0;
    `tracing`:1.2.0;`versionedparcelable`:1.1.1;`webkit:webkit`:1.12.1(本地及远程 WebView)
- Usage: 界面与系统组件库,打进 APK。

## Alpine Linux and Nix packages

- The [Janux installer](../tools/janux/README.md) downloads Alpine 3.21 packages and a pinned Nix closure on the device.
- Each package retains its own license. See [Janux](#janux) for version queries and source locations.

## Guava ListenableFuture(由 AndroidX 库引入)

- Project: https://github.com/google/guava
- Artifact: `com.google.guava:listenablefuture:1.0` — Apache-2.0(依 Maven POM)
- Usage: 作为库依赖使用,未修改其代码。

## ZXing

- Project: https://github.com/zxing/zxing
- Artifact: `com.google.zxing:core:3.5.3`
- License: Apache-2.0(依据 Maven POM)
- Usage: 在 Android 设备上识别远程配对二维码。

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
- License: MIT
- Usage: DSH 终端依赖 xterm.js 系列包。版本见随 DSH 安装的包清单。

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

After channel selection, Deck downloads `dsh-deck-bridge` from npm. The bundle
includes Android Use (`dsh-cua-android`) and Touch (`dsh-deck-touch`). Bridge
and Touch use Apache-2.0. See the [Android Use project](https://github.com/MeiXu6693/dsh-cua-android)
for its source and package information. DSH manages subsequent plugin updates.

## Node.js

- Version: 26.x (module ABI 147), provided by the pinned Nix closure.
- License: [MIT and bundled notices](https://github.com/nodejs/node/blob/v26.x/LICENSE).
- Platform: Linux arm64 glibc.

## DeepSeek Harness (DSH)

The user selects the latest or alpha channel on first launch. npm installs the exact selected
release and its dependencies in the Janux store. The installed packages contain their own notices.
The APK contains the Deck integration and no copy of the DSH npm distribution.

## Koffi

npm installs Koffi 3.1.3 (MIT) alongside DSH. The installer checks the glibc arm64 module before activation.

## pnpm

After the user chooses a DSH channel, Deck downloads the npm 11.21.3 CLI and verifies
its SHA-512 checksum. The CLI installs pnpm 11.29.0 (MIT) with DSH. Each downloaded
distribution provides its own package and license files.

## Deck web and command-line dependencies

The initial install selects the Bridge bundle from the `dev` or `latest` npm tag
according to the app channel. See the installed packages for the exact versions
and license notices of their dependencies.

## Janux

- [Janux source](https://github.com/Era-Nova/oronix/tree/3d300c51b19eaae5e7b8c0e9148001d78add10c5/janux), [embedded execution policy](https://github.com/Era-Nova/oronix/blob/3d300c51b19eaae5e7b8c0e9148001d78add10c5/app/jni/janux/oronix_exec_policy.c) and [build rules](https://github.com/Era-Nova/oronix/blob/3d300c51b19eaae5e7b8c0e9148001d78add10c5/Makefile). Unmodified arm64 Janux executable from Oronix 0.7.1. See the upstream [GPL v3 license](https://github.com/Era-Nova/oronix/blob/3d300c51b19eaae5e7b8c0e9148001d78add10c5/LICENSE) and [input verification](../tools/janux/README.md).
- The Janux installer uses Alpine 3.21 packages and a pinned Nix closure. Inspect installed versions with `apk info -v` and `nix-store -qR`. Sources are available from [Alpine aports](https://gitlab.alpinelinux.org/alpine/aports/-/tree/3.21-stable) and [Nixpkgs](https://github.com/NixOS/nixpkgs/tree/39b5f66b5e5b20ccd09f8bb68dfb44126068fe94).

## Bubblewrap

- [Bubblewrap source](https://github.com/containers/bubblewrap/tree/362936aea0d5c6e70f7af75d2d44b5a914cb4ba2), LGPL-2.1-or-later. Deck limits device mappings and uses a private tmpfs for shared memory in the Janux build. See the [patch](../tools/janux/android-devices.patch), [build script](../tools/janux/build-bwrap.sh) and [license](../app/src/main/assets/licenses/LGPL-2.1.txt).
