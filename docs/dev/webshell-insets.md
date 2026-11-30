# WebShell 的窗口 inset 为什么必须加在容器上

> 结论先说：`WebView.setPadding()` 对网页内容无效，状态栏/导航栏/输入法 inset 必须施加在
> WebView 的父容器（`EdgeGestureHost`）上，网页视口才会真正让出安全区。

## 现象

DSH Deck Harness（`com.meixu6693.dshdeck.harness`）在 Android 15+ / HyperOS 上冷启进 WebShell 后，
DSH 页面顶部那条 40 CSS px 的页头压在透明的系统状态栏后面，左侧栏开关、右侧「⋯」等顶部按钮点不动。
键盘弹起时输入框同样会被输入法盖住。

## 根因（实测，RedMi 24122RKC7C / 1080×2400 / 450dpi / dpr 2.8125 / Android 17）

| 项目 | 实测值 |
|---|---|
| statusBars inset | `[0,0][1080,121]` = 43 CSS px |
| navigationBars inset | `[0,2344][1080,2400]` = 20 CSS px |
| 页面视口 | `innerWidth 384 / innerHeight 853`（853×2.8125 ≈ 2399，铺满整屏） |
| DSH 页头 | `header top=0 h=40`；`[data-sidebar-opener] top=11` |
| `env(safe-area-inset-*)` | 全为 `0px`（该 WebView 不提供） |
| `targetSdk` | 35（Android 15+ 强制 edge-to-edge，opt-out 已不可用） |

`WebShellActivity.observeInsets()` 原先把 insets 写成 `webView.setPadding(...)`。
但 Chromium 的 `AwLayoutSizer` 直接按 MeasureSpec 尺寸排网页，不减 View padding，
所以网页视口一直是整屏；DSH 页头因此落在 0–43 px 的状态栏条里，而状态栏窗口优先接收触摸。

复现量法：`adb forward tcp:9222 localabstract:webview_devtools_remote_<pid>`，
再用 CDP `Runtime.evaluate` 读 `innerHeight` / `getBoundingClientRect()`；insets 读 `dumpsys window`。

## 改法

`app/src/main/java/com/meixu6693/dshdeck/webshell/WebShellActivity.kt`：

1. `observeInsets()` 的监听目标从 `webView` 换成 `gestureHost`（`FrameLayout` 的 padding 会真正缩小给子 View 的
   MeasureSpec），顶部让出 `systemBars | displayCutout`，底部取 `max(导航栏, 输入法)`；`webView` 保持 0 padding。
2. `gestureHost` 的背景换成页面底色：`applyPageSurface()` 在 `onPageCommitVisible` / `onPageFinished` /
   `onResume` 读一次 `getComputedStyle(document.body).backgroundColor`（透明则退 `documentElement`），
   按亮度设置状态栏/导航栏图标明暗；取不到时回退 `R.color.deck_bg` + `appearanceDark()`。
   只在原生侧读颜色，不注入 DOM、不加桥方法。

## 不采用的方案

- 注入 `body{padding-top:N}`：DSH 版式按整屏高度排版，`100vh` 会溢出；类名是 hash，版本升级即断。
- `env(safe-area-inset-*)`：实测恒为 0。
- 关掉 edge-to-edge / `fitsSystemWindows=true`：targetSdk 35 已强制；`fitsSystemWindows` 在 WebView 上同样走被忽略的 padding。

## 验收（改完后在设备上跑）

1. `innerHeight ≈ 790`（`(2400-121-56)/2.8125`，±6），`header.top ≥ 43`，`[data-sidebar-opener].top ≈ 54`；
2. `adb shell input tap` 到侧栏开关中心（约 x=73, y=191）后侧栏真的开/合；
3. 聚焦输入框后 `innerHeight` 减少约输入法高度，输入框底部在视口内；
4. 深色页面下顶部条颜色跟随页面、状态栏图标变浅；
5. 全屏视频时 insets 归零；旋转/分屏重新计算；
6. 回归：启动失败整页、断线兜底条、快捷面板、左右边缘手势。

已知限制：停留在页面里切换 DSH 主题时，顶部条颜色要到下次 `onResume` 或重载才跟上（不影响功能）。
