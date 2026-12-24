---
name: deck-webview-debug
description: 通过 WebView 开发者调试（CDP）直连 DSH Deck 页面，读取或操作 DOM、原生桥快照、设置页和配置文件；优先于 adb 前台点击。
whenToUse: 需要排查或操作 DSH Deck 的 Web 界面、Deck 设置、插件配置、更新弹窗、原生桥行为或页面布局时；以及需要判断当前构建能否启用 CDP 时。
---

# Deck WebView 调试（CDP）

目标：不靠截图和 adb 前台点击，直接连到设备的 WebView，用 Chrome DevTools Protocol 读 DOM、读原生桥快照、点按钮、量布局。

## 准备

- 在能够访问设备的机器上执行 adb 和 CDP；设备未授权或离线时由用户在手机确认，不绕过授权或系统设置。
- 只操作用户指定并授权的开发包，先确认包名。不要碰正式包、清数据、卸载或读取私有会话/凭据；日志和输出里不要出现令牌、密码或用户会话内容。
- 每次从 `adb devices -l` 现取设备 serial，不硬编码；多设备时用 `ANDROID_SERIAL`（或 adb 的 `-s`）固定同一台：

```bash
export ADB="${ADB:-adb}"
export ANDROID_SERIAL="${ANDROID_SERIAL:-$("$ADB" devices -l | awk '/ device /{print $1; exit}')}"
test -n "$ANDROID_SERIAL" || { echo "no adb device"; exit 1; }
```

- 本 skill 的脚本在能访问 adb server 的主机上运行；如果 CDP 客户端在另一台机器，另建本机端口转发（如从远端转发 `9222`）后再连接。

## 1. 启用 WebView 调试

“开发者模式”有两层：Android 开发者选项负责 USB/无线调试，让 adb 连上手机；WebView 开发者调试才暴露 CDP socket，由 App 控制。

- **debug 构建**（`BuildConfig.DEBUG=true`）安装后自动开启 WebView 调试。
- **非 debug 包**只有源码/APK 支持 `enable-webview-devtools` 隐藏开关时，才可按下面方式开启并重启 App；不要假定所有非 debug 包都有这个开关，先查源码/APK 或实际 socket：

```bash
PKG=<已授权包名>
"$ADB" shell mkdir -p "/sdcard/Android/data/$PKG/files"
"$ADB" shell touch "/sdcard/Android/data/$PKG/files/enable-webview-devtools"
"$ADB" shell am force-stop "$PKG"
sleep 1
"$ADB" shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1
```

- 关闭：删除开关文件并重启 App，调试完清理。
- 检查 socket（应出现 `webview_devtools_remote_<pid>`）：

```bash
"$ADB" shell cat /proc/net/unix | grep -o 'webview_devtools_remote_[0-9]*'
```

若没有 socket，先确认该构建是否可调试、源码是否有上述开关；需要时安装可调试构建（如并排 debug/logs 包）或在源码中加回开关后重新构建，不要改用 adb 前台点击或猜配置。

## 2. 连上页面并执行 JS

```bash
bash .dsh/skills/deck-webview-debug/scripts/adb-forward-webview.sh
# 等价于：adb forward tcp:9222 localabstract:webview_devtools_remote_<pid>
curl -s http://127.0.0.1:9222/json/list

node .dsh/skills/deck-webview-debug/scripts/cdp.mjs \
  'JSON.stringify({href: location.href, title: document.title})'
```

批量步骤用 `--file steps.json`；只有确实需要像素证据时才加 `--screenshot`。优先用 DOM/JS 读取和操作，不用 `adb shell input`。

## 3. Deck 专用入口

- 打开 DSH 设置页：`window.DeckShellBridge.openDeckSettings()`（返回 true 表示已处理；切到 `#/settings` 后执行上下文可能短暂失效，重连再执行）。
- 读取原生/更新快照：

```js
JSON.parse(window.DeckShellBridge.getAppSettings())
JSON.parse(window.DeckShellBridge.getAppSettings()).deckUpdates
```

- 打开 `cordis.patch.yml` 配置文件弹窗：`window.DeckSettingsDocument.open()`（需要 App 注入 `DeckSettingsDocumentBridge`）。
- `DeckShellBridge.checkDeckUpdates('alpha'|'latest')` 只检查版本；`downloadDeckUpdate(...)` 会下载或安装，非必要不调用。
- DOM 锚点：`[data-deck-settings]`、`[data-deck-group]`、`[data-deck-row]`、弹窗 `[role=dialog]`；桥方法看 `Object.keys(window.DeckShellBridge)`。
- Deck 启动时以 `--patch deck-web.yml` 作为最后补丁层；修改 profile 的 `cordis.patch.yml` 不能覆盖该层里的 `disabled: true`。需要改变默认行为时改源码资产并重新构建。

## 4. 常见坑

- App 重启后 pid 变化，旧 forward 失效（`socket hang up` / `ECONNRESET`）：重跑 `adb-forward-webview.sh`。
- 页面导航/重载后旧 `webSocketDebuggerUrl` 失效：重新请求 `/json/list`。
- 后台或锁屏时定时器会被节流，但 `Runtime.evaluate` 通常仍可用；不要用反复 `adb screencap` 代替 DOM 读取。
- 表达式返回对象要自己 `JSON.stringify`；字符串里避免插入原始换行。
- 只调用已确认的桥方法；涉及安装、授权、写入、下载的调用先确认。没有 CDP socket 时先解决构建/开关，不要退回 adb 前台点击或改配置猜效果。
