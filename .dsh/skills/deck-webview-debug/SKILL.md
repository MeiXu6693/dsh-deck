---
name: deck-webview-debug
description: 在真机上打开 DSH Deck 的 WebView 开发者调试，并通过 Chrome DevTools Protocol 直连页面排查设置页、更新弹窗、原生桥快照和 DOM 布局。适用于需要看真实渲染/真实桥数据而不是截图猜问题的场景。
whenToUse: 需要真机排查 Deck 的 Web 界面（Deck 设置、检查更新弹窗、手机面板等）或 bridge 原生桥行为、读取 deckUpdates 快照、比对 DOM 布局尺寸时。
---

# Deck 真机 WebView 调试（CDP）

目标：不靠截图，直接连到设备上 Deck 的 WebView，用 DevTools Protocol 读 DOM、读原生桥快照、点按钮、量布局。

- App：正式包 `com.meixu6693.dshdeck`（DSH Deck）；测试包为 `com.meixu6693.dshdeck.dev` / `com.meixu6693.dshdeck.dev.cua`（按任务选择，别误操作正式包）。
- 设备：本工作区为 Redmi `24122RKC7C`（`ro.product.device=miro`，Android 17，USB/无线 adb）；以 `adb devices -l` 实际结果为准。
- 本仓库对应原生入口：
  - `app/src/main/java/com/meixu6693/dshdeck/webshell/WebShellActivity.kt`（WebView 初始化、`setWebContentsDebuggingEnabled`、`DeckShellBridge`）
  - `app/src/main/java/com/meixu6693/dshdeck/harness/DeckUpdateCoordinator.kt`（`deckUpdates` 快照来源）

## 0. 先确认 adb 在哪

ADB 连接、设备核对、系统/App 开发者调试开关和测试包构建的完整说明见 [`deck-android-dev`](../deck-android-dev/SKILL.md)。

本工作区容器没有 USB，先 `ssh meixu-ubuntu` 到宿主机，并让后续 `adb`（包括本 skill 的脚本）都指向已授权的目标设备：

```bash
export PATH="$HOME/android-sdk/platform-tools:$PATH"
export ANDROID_SERIAL=$(adb devices -l | awk '/ device /{print $1; exit}')
adb -s "$ANDROID_SERIAL" shell getprop ro.product.device   # 应为 miro
```

下面的 `adb`/脚本都在宿主机执行；容器里跑脚本时把整条命令包进 ssh 即可。`ANDROID_SERIAL` 供 bare `adb` 与脚本默认选中该设备。

## 1. 进入“开发者模式”（打开 WebView 调试）

正式包默认关调试。App 在 WebView 初始化时检查隐藏开关文件（`WebShellActivity.kt` 里 `enable-webview-devtools`）：

```bash
# 开：创建开关文件 + 重启 App
adb shell mkdir -p /sdcard/Android/data/com.meixu6693.dshdeck/files
adb shell touch /sdcard/Android/data/com.meixu6693.dshdeck/files/enable-webview-devtools
adb shell am force-stop com.meixu6693.dshdeck
sleep 1
adb shell monkey -p com.meixu6693.dshdeck -c android.intent.category.LAUNCHER 1
```

- debug 包（`BuildConfig.DEBUG`）不用开关文件，装上去就带调试。
- 关闭：`adb shell rm /sdcard/Android/data/com.meixu6693.dshdeck/files/enable-webview-devtools` 后重启 App。
- 校验（应看到 `webview_devtools_remote_<pid>`）：

```bash
adb shell cat /proc/net/unix | grep webview_devtools_remote
```

## 2. 连上页面（CDP）

```bash
bash scripts/adb-forward-webview.sh          # 自动找当前 socket 并转发 9222
# 等价于：
# adb forward --remove tcp:9222; adb forward tcp:9222 localabstract:webview_devtools_remote_<pid>
curl -s http://127.0.0.1:9222/json/list      # 拿 webSocketDebuggerUrl
```

然后直接执行 JS：

```bash
node scripts/cdp.mjs 'JSON.stringify({href: location.href, title: document.title})'
node scripts/cdp.mjs --screenshot /tmp/deck.png 'document.title'   # 只在必须看像素时用
```

批量步骤（每步可选 wait 毫秒）：

```bash
cat > /tmp/steps.json <<'JSON'
[
  { "name": "open", "expr": "String(window.DeckShellBridge.openDeckSettings())", "wait": 1500 },
  { "name": "state", "expr": "JSON.stringify({has: !!document.querySelector('[data-deck-settings]')})" }
]
JSON
node scripts/cdp.mjs --file /tmp/steps.json
```

## 3. Deck 专用入口

- 直达 DSH 设置页（会切到 `#/settings`，切换后执行上下文会短暂失效，重连再 evaluate）：

  ```js
  window.DeckShellBridge.openDeckSettings()   // true 表示已处理
  ```

- 读原生设置/更新快照（JSON 字符串）：

  ```js
  JSON.parse(window.DeckShellBridge.getAppSettings()).deckUpdates
  // { channel, npmRunning, rows: { bridge|plugins, runtime, apk } }
  ```

- 触发检查（只查版本，不动文件）：`DeckShellBridge.checkDeckUpdates('alpha'|'latest')`
- **慎用** `DeckShellBridge.downloadDeckUpdate('runtime'|'plugins'|'apk'|'all')`：会真的下载/走安装。
- DOM 锚点：`[data-deck-settings]`、`[data-deck-group]`、`[data-deck-row]`、弹窗 `[role=dialog]`。
- 桥方法清单看 `Object.keys(window.DeckShellBridge)`。

## 4. 常见坑

- **App 重启后 pid 变，旧 forward 失效**（表现为 `socket hang up` / `ECONNRESET`）：重跑 `adb-forward-webview.sh`。
- 页面导航/重载后旧的 `webSocketDebuggerUrl` 失效：重新 `/json/list` 再连。
- 后台或锁屏时定时器会被节流，但 `Runtime.evaluate` 仍可用；别用 `adb screencap` 反复截图代替 DOM 读取。
- 多层引号里别塞 `\n` 正则（`SyntaxError: Invalid regular expression`）：用 `String.fromCharCode(10)` + `split`/`join`。
- 表达式里返回对象要自己 `JSON.stringify`，否则只能拿到 `{}`。
- 只调只读桥方法；涉及安装/授权/写入的调用先和用户确认。

## 5. 典型排查样例（更新弹窗三连问题）

1. 开调试 + `adb-forward-webview.sh`。
2. `cdp.mjs 'String(window.DeckShellBridge.openDeckSettings())'`，等 1.5s 重连。
3. 找「检查更新」并点：

   ```js
   [...document.querySelectorAll('button')]
     .find(b => (b.innerText || '').trim() === '检查更新').click()
   ```

4. 读快照：`JSON.parse(DeckShellBridge.getAppSettings()).deckUpdates.rows`。
5. 量布局（行被挤压时能直接看出）：

   ```js
   [...document.querySelectorAll('[role=dialog] [data-deck-row]')].map(r => {
     const b = r.getBoundingClientRect()
     return { text: r.innerText.replace(/\n/g, ' | '), w: b.width, h: b.height,
       kids: [...r.children].map(c => Math.round(c.getBoundingClientRect().width)) }
   })
   ```

2026-12-11 在 Deck 0.1.87 / bridge 0.3.21 / runtime 0.2.3-alpha.4 上验证；当时靠这套方法定位了「尚未检查」「一键更新恒灰」和「更新行标题被压成 16px」三个问题。
