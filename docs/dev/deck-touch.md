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
| 右滑 | 左边一个可见 tab | 页面返回控件 | `DeckShell.openLeftSidebar()` |
| 左滑 | 右边一个可见 tab | `DeckShell.openRightSidebar()` | — |
| 返回键（设置页打开） | 设置子页返回控件 | 设置关闭按钮 / Escape | `handled`（不退回桌面） |
| 返回键（其它页面） | 页面返回控件 | `DeckShell.back()`（关侧栏） | `none`（原生回退到 WebView 历史/后台） |

设置页是例外：只切设置 nav，切到两端就停；左右滑不再触发侧栏或页面返回，所以从设置返回会话时侧栏状态不会被改。

## 探测规则

- tab 组：最靠上的可见 `[role="tablist"]`，至少 2 个可见 `[role="tab"]`；排除 `ASIDE` / `[data-sidebar]` / `[data-sidebar-panel]` 与 `[data-conversation-tabs]`（对话页的「对话/轨迹」不参与左右切）。
- 设置弹窗：`[data-shortcut-modal="settings"], [role="dialog"]` 里带 ≥2 个可见按钮的 `nav`；一旦识别为设置页，后台 tablist 不参与切换。
- 当前 tab：`aria-selected` → `aria-current` → `aria-pressed` → `data-active` → class 含 active/selected/current → 索引 0。
- 页面返回：`[data-page-back]` 或 `aria-label` 以「返回/Back」开头的可见控件，取最靠上的一个。

## 已知限制

- 插件加载完成前（页面刚打开的一小段时间）没有 `window.DeckShellNav`，此时滑动会触发原生重载提示；原生会重试 6 次 ×700ms。
- 横向拖动的领取仍在 `deck-shell.js`：必须在 document-start 生效，不能搬进插件。

## 调试

- 页面里 `window.DeckDeckTouch` 应返回 `{ plugin: "dsh-deck-touch", version: "0.1.0", contract: "1" }`。
- 插件单测在各自仓库运行 `npm test`。将两个插件仓库与 Deck 放在同一级目录时，也可在 Deck 下运行 `node tools/harness/test-shell-nav.mjs` 和 `node tools/harness/test-deck-bridge.mjs`。侧栏单测仍在 Deck 中运行。
- 真机 logcat：`adb logcat -s DeckWebShell WebShellActivity`；出现 `page did not expose DeckShellNav` 说明 profile 没装上插件。

## 文件

- 插件源码位于与 Deck 同级的 `dsh-deck-touch` 仓库。
- 运行环境安装时从 npm 安装组合包；`deck-register-bundle.cjs` 将组合包以 npm 来源登记到 Web profile，后续由 DSH 插件页更新。
- 单测：`tools/harness/test-shell-nav.mjs`。
