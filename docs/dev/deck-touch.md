# dsh-deck-touch：WebShell 前端滑动导航

> 原生只识别「横向滑动」，做什么由这个插件决定。改动滑动行为先看这里。

## 分层

- 原生 `EdgeGestureHost`：40dp 起步、横向位移 ≥1.4×纵向、成立时一次触感；`WebShellActivity.requestNavigation()` 调 `window.DeckShellNav`。
- `assets/webshell/deck-shell.js`（document-start）：注入 `window.DeckShell`，并在 pointerdown 时替页面领取横向拖动（scrubber / slider / 横向滚动容器）。
- `dsh-deck-touch`（本插件）：探测可见 tab 和返回入口，决定并执行 tab 切换 / 页面返回 / 侧栏。
- `dsh-deck-bridge`：只注册「APP 设置」section，不碰导航。

## 对外契约

`window.DeckShellNav`（v1，原生依赖）：

    { version: "1", ready: true, swipe(direction), back() }

返回值只有三种：

| 值 | 含义 | 原生行为 |
| --- | --- | --- |
| `handled` | 已经执行了动作 | 静默 |
| `none` | 当前页面没有可做的 | 静默 |
| `error` | 探测或执行抛异常 | 显示「内部导航插件未加载」并提供重载 |

安装是幂等的：已存在带 `swipe`/`back` 的对象就保留；缺函数（半安装）才替换。`window.DeckDeckTouch` 是只读诊断标记（plugin/version/contract），不参与契约。

## 路由表

| 输入 | 优先级 1 | 优先级 2 | 优先级 3 |
| --- | --- | --- | --- |
| 右滑 | 下一个可见 tab | 页面返回控件 | `DeckShell.openLeftSidebar()` |
| 左滑 | 上一个可见 tab | `DeckShell.openRightSidebar()` | — |
| 返回键 | 页面返回控件 | `DeckShell.back()`（关侧栏） | `none`（原生回退到 WebView 历史/后台） |

## 探测规则

- tab 组：最靠上的可见 `[role="tablist"]`，至少 2 个可见 `[role="tab"]`；排除 `ASIDE` / `[data-sidebar]` / `[data-sidebar-panel]` 与 `[data-conversation-tabs]`（对话页的「对话/轨迹」不参与左右切）。
- 设置弹窗：`[data-shortcut-modal="settings"], [role="dialog"]` 里的 `nav` 按钮作为兜底 tab 组。
- 当前 tab：`aria-selected` → `aria-current` → `aria-pressed` → `data-active` → class 含 active/selected/current → 索引 0。
- 页面返回：`[data-page-back]` 或 `aria-label` 以「返回/Back」开头的可见控件，取最靠上的一个。

## 已知限制

- 设置弹窗打开时，页面背后的 tablist 仍可能先被选中（沿用既有行为，本次拆分不改）。
- 插件加载完成前（页面刚打开的一小段时间）没有 `DeckShellNav`，此时滑动会触发原生重载提示；原生会重试 6 次 ×700ms。
- 横向拖动的领取仍在 `deck-shell.js`：必须在 document-start 生效，不能搬进插件。

## 调试

- 页面里 `window.DeckDeckTouch` 应返回 `{ plugin: "dsh-deck-touch", version: "0.1.0", contract: "1" }`。
- 单测：`node tools/harness/test-shell-nav.mjs`、`node tools/harness/test-deck-bridge.mjs`、`node tools/harness/test-shell-sidebar.mjs`。
- 真机 logcat：`adb logcat -s DeckWebShell WebShellActivity`；出现 `page did not expose DeckShellNav` 说明 profile 没装上插件。

## 文件

- 插件：`app/src/main/assets/harness/plugins/dsh-deck-touch/`（package.json / lib/index.js / lib/client.js）。
- 接线：`HarnessPluginBootstrap.kt` 的 `BUNDLED`、`assets/harness/deck-web.yml` 的 `insert` 行。
- 单测：`tools/harness/test-shell-nav.mjs`。
