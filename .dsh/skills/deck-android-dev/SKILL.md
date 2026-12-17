---
name: deck-android-dev
description: 通过本项目的 meixu 宿主机连接 Android 真机，开启 Deck 的 WebView 调试、构建并安装 .dev / .dev.cua 测试 APK，以及做安装前后自检。适用于需要通过 adb 操作设备、打开 app 的开发者调试模式、编译测试版本或排查真机安装问题时。
whenToUse: 用户要求连接/授权 adb 设备、打开 Deck 的 WebView 或 app 调试模式、构建测试包（-PdevInstall 或 .dev.cua）、安装到真机、用 run-as/logcat 查看开发包，或不确定该用哪个 adb 参数和包名时。
---

# DSH Deck：ADB 连接、调试模式与测试包

## 0. ADB 连接方式（本工作区）

本工作区的容器没有直接 USB；Android 设备挂在 **meixu 宿主机**上。先进入宿主机，再在宿主机执行 adb 命令（容器里调用时把整条命令包进 `ssh`）：

```bash
ssh meixu-ubuntu
export ADB="$HOME/android-sdk/platform-tools/adb"   # 通常不会自动在 PATH 里
"$ADB" devices -l
```

- 当前目标设备是 Redmi `24122RKC7C`（`ro.product.device=miro`，Android 17），以每次 `adb devices -l` 的实际结果为准；无线 adb 通常显示为 `adb-..._adb-tls-connect._tcp`。
- **不要硬编码 serial 或 transport_id**（重连、配对后会变）。每次用实际结果定位并核对：

  ```bash
  T=$("$ADB" devices -l | awk '/ device /{print $1; exit}')
  test -n "$T" || { echo "no adb device"; exit 1; }
  "$ADB" -s "$T" shell getprop ro.product.device   # 必须是 miro
  ```

- `-s` 接设备 serial；`-t` 接的是**数字 transport_id**（如 `transport_id:6`），不要把 serial 传给 `-t`。本仓库一般统一用 `-s "$T"`；某些工具/脚本需要 `-t` 时，从 `adb devices -l` 的 `transport_id:` 取值传入。
- 如果设备显示 `unauthorized`/`offline`，让用户在手机确认 USB/无线调试授权，或由用户在手机上重新开启无线调试；不要绕过授权、自动点确认，也不要改系统设置。
- 本项目的测试边界：只在用户指定设备上操作；默认只使用调试包（`.dev` / `.dev.cua`）及配套测试包；正式包 `com.meixu6693.dshdeck` 未经明确授权不要覆盖、卸载或读取私有数据；不要清应用数据；不要把 `.credentials.yaml`、API token、`.deck` 会话内容贴进日志或报告。
- adb 端口转发（`adb forward`）和下面 CDP 工具都在 **meixu 宿主机**上执行；如果要在容器里访问 `127.0.0.1:9222`，需再做 `ssh -L 9222:127.0.0.1:9222 meixu-ubuntu` 之类的本地转发。

## 1. “开发者模式”的两层含义

### 1.1 手机系统侧：开启开发者选项 / 调试授权

系统级开发者选项、无线调试或 USB 调试必须在手机上由用户开启（这是系统设置，本项目脚本不会代办）：

- 常见路径（菜单名随 HyperOS/MIUI 版本略有不同）：设置 → 我的设备 → 全部参数与信息 → 连点 OS/版本号约 7 次打开开发者模式；再到设置 → 更多设置 → 开发者选项，开启“USB 调试”或“无线调试”；需要电脑通过 adb 做输入注入时再按系统要求开启“USB 调试（安全设置）”。
- 无线调试首次配对需要用户在手机“无线调试 → 使用配对码配对设备”页面操作；配对/授权必须由用户确认，不要把配对码写进仓库或日志。
- 本仓库的 adb 命令假定手机端已开启并授权；遇到设备离线先回到这一步，不要靠猜测重连或改网络配置。

### 1.2 App 自身：打开 WebView 调试（CDP）

DSH Deck 在 WebView 初始化时检查 `WebShellActivity.kt` 的隐藏开关 `enable-webview-devtools`：

- **debug 测试包**（`.dev`、`.dev.cua`，`BuildConfig.DEBUG=true`）安装后**自动**开启 WebView 调试，无需开关文件。
- **正式包/非 debug 包**默认关闭；需要时在 App 外部文件目录创建开关文件并重启 App：

  ```bash
  PKG=com.meixu6693.dshdeck
  "$ADB" -s "$T" shell mkdir -p "/sdcard/Android/data/$PKG/files"
  "$ADB" -s "$T" shell touch "/sdcard/Android/data/$PKG/files/enable-webview-devtools"
  "$ADB" -s "$T" shell am force-stop "$PKG"
  "$ADB" -s "$T" shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1
  ```

  关闭时删除该文件并重启 App。这个开关只在手机外部文件目录存在时生效；只用于受控调试，调试完请移除，不要在正式包上长期留开。

- 验证 WebView 调试 socket 已出现：

  ```bash
  "$ADB" -s "$T" shell cat /proc/net/unix | grep -o 'webview_devtools_remote_[0-9]*' | head -1
  ```

- 连接页面做 CDP（在 meixu 宿主机执行；App 重启后 pid 会变，旧 forward 失效）：

  ```bash
  PKG=com.meixu6693.dshdeck.dev.cua   # 按实际测试包替换；正式包是 com.meixu6693.dshdeck
  PID=$("$ADB" -s "$T" shell pidof "$PKG" | tr -d '\r')
  "$ADB" -s "$T" forward --remove tcp:9222 >/dev/null 2>&1 || true
  "$ADB" -s "$T" forward tcp:9222 "localabstract:webview_devtools_remote_${PID}"
  curl -s http://127.0.0.1:9222/json/list
  ```

  `pidof` 为空说明 App 还没启动或包名不对；先启动对应测试包。只做只读检查时优先用 `curl /json/list` 和 `Runtime.evaluate`，不要反复整页截图/整页文本轮询。

  完整 CDP 操作、Deck 设置页/原生桥检查见 [deck-webview-debug](../deck-webview-debug/SKILL.md)。仓库里的事件转发脚本（`scripts/adb-forward-webview.sh`、`scripts/enable-devtools.sh`）默认用 `ADB=adb`，在 meixu 上请先设置 `ADB="$HOME/android-sdk/platform-tools/adb"` 再执行，并传入正确的包名/设备选择。

## 2. 编译测试版 APK

在 meixu 宿主机、Deck 仓库根目录执行（仓库路径以当前工作区为准，下面是本工作区的固定布局）：

```bash
cd ~/workspace/android-use/android/dsh-deck
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export ANDROID_HOME="$HOME/android-sdk"
```

- 本机已缓存依赖时可加 `--offline`；依赖变更/首次构建去掉 `--offline`。资源紧张时保持 `--max-workers=1 --no-parallel`。

### 2.1 普通测试包：`.dev`（与正式版并存）

```bash
./gradlew --offline -PdevInstall --max-workers=1 --no-parallel \
  :app:assembleDebug :app:assembleDebugAndroidTest
```

- `-PdevInstall` 给 debug 变体加 `applicationIdSuffix=".dev"`，应用名 `DSH Deck Dev`，包名为 `com.meixu6693.dshdeck.dev`，配套测试包为 `...dev.test`。
- **不要省略 `-PdevInstall` 后在正式包上安装 debug APK**：默认 debug 变体的 applicationId 仍是 `com.meixu6693.dshdeck`，可能覆盖正式包或因签名不同安装失败。测试时优先使用并存的 `.dev` / `.dev.cua` 包。
- 部分构建配置会按 ABI 拆 APK，实际文件名可能是 `app-debug.apk` 或 `app-arm64-v8a-debug.apk`；用 `ls app/build/outputs/apk/debug/` 确认，不要只认旧文件名。

### 2.2 Android Use（CUA）验收测试包：`.dev.cua`

本工作区还有一份**仓库外**的初始化脚本 `~/workspace/android-use/handoff/cua-dev.init.gradle`，只改 debug 变体的包名和标签：

```bash
cd ~/workspace/android-use/android/dsh-deck
./gradlew --offline -PdevInstall \
  -I "$PWD/../../handoff/cua-dev.init.gradle" \
  --max-workers=1 --no-parallel \
  :app:assembleDebug :app:assembleDebugAndroidTest
```

效果：debug 包名为 `com.meixu6693.dshdeck.dev.cua`，应用名 `Android Use Test`；测试包名为 `com.meixu6693.dshdeck.dev.cua.test`。该脚本要求同时传 `-PdevInstall`，只用于本地真机验收，不要把它或临时改动提交到 tracked 的 Android 构建配置。

产物路径：

```text
app/build/outputs/apk/debug/app-debug.apk        # 可能是 app-arm64-v8a-debug.apk
app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

构建后用 build-tools 核对包名（`BT="$HOME/android-sdk/build-tools/36.0.0"`）：

```bash
"$BT/aapt" dump badging app/build/outputs/apk/debug/*.apk | grep -E "^package:|^application-label:"
```

### 2.3 正式候选包（只本地编译，不签名发布）

```bash
./gradlew --offline --max-workers=1 --no-parallel :app:assembleRelease
```

没有配置发布密钥时产物在 `app/build/outputs/apk/release/`，通常是 `app-arm64-v8a-release-unsigned.apk`；正式签名由 CI 按 [`docs/dev/release.md`](../../../docs/dev/release.md) 和 `deck-release` skill 执行。不要在没有用户明确要求时打 tag、推送、发布或安装正式包。release 包不应包含 debug 源集的测试入口、androidTest 或本地 Bridge 依赖。

## 3. 安装到授权真机

先确认 APK 的包名和目标设备，再决定是否 `-r` 保留数据安装：

```bash
# 只对看到的小米设备使用；安装前确认 aapt 输出的包名是 .dev 或 .dev.cua
"$ADB" -s "$T" install -r -t app/build/outputs/apk/debug/app-debug.apk

# 仅需要仪器测试时再装测试 APK；测试包是独立包，不写入被测 App 数据
"$ADB" -s "$T" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

- `-r` 覆盖安装并保留应用数据；除非任务明确要求，否则不要卸载 App、不要 `pm clear`，也不要用未经授权的 debug 包覆盖正式包。
- `run-as` 只在 debuggable 的测试包上可用：

  ```bash
  "$ADB" -s "$T" shell run-as com.meixu6693.dshdeck.dev.cua id
  ```

  读取 profile/会话时不要导出 `.credentials.yaml` 或密钥；保存日志前把 `token=` 之类值脱敏。

- 如果 Deck 的 Web 宿主正在运行，**不要直接 `am force-stop` 来当“重启”**：宿主 home 可能还没写回，模型配置/会话会丢。优先在 App 内正常退出并等待写回，再重启或覆盖安装。验收时需要停宿主时使用构建里已有的优雅停止路径，而不是强杀。

## 4. 常见坑速查

- `adb -t <serial>` 报错：`-t` 要数字 `transport_id`，不是 serial；用 `-s "$T"`。
- 多设备环境每个 adb 命令都要带 `-s "$T"`，并核对 `ro.product.device`，不要默认“唯一设备”就是目标。
- 无线调试重连后 serial/transport_id 会变；每次重新从 `adb devices -l` 解析。
- App 重启或重装后 WebView 的 pid/socket 变，旧 `adb forward tcp:9222` 会失效；重新 forward 再读 `/json/list`。
- 实际 APK 名可能带 ABI 后缀；以 `ls app/build/outputs/apk/debug/` 和 `aapt dump badging` 为准，别把旧 APK 当新构建。
- 安装/构建/验收分开记录：记录 commit、APK SHA-256、包名、测试设备；不要把编译成功写成真机验收通过。
- 这是项目内操作指引，不改变 `AGENTS.md` 的授权边界：设备、系统设置、安装/卸载、真实模型、推送和发布仍需用户明确授权。
