# DSH Deck WebView Gate 状态

日期：2026-11-29 21:45（Asia/Shanghai）
设备：RedMi 24122RKC7C / 192.168.101.107:46649（原 192.168.82.203:43937）
安装包：d171f8ae377da77da53d3f22738fbe480d1ff0d0d3c9356ce14c4889b0777bbf

## 已通过

- 动态端口：`--port 0`，verify-deck-web-host.sh 全 PASS。
- token 鉴权：WebShell 只加载 `dsh web` 打印的 `http://127.0.0.1:<port>/?token=...`。
- host 显式退出：kill 后记录退出码；正常跑过 30s 的意外退出自动恢复一次（新端口），第二次只提示、不再重启。
- 手势（任意横向滑动）：统一由 dsh-deck-touch 的 `window.DeckShellNav` 处理；右滑=右切 tab→页面返回→左侧栏，左滑=左切 tab→右侧栏。
- DSH 自己捕获的横向控件（轨迹时间轴进度条、range/slider、`touch-action:none/pan-x`、可横向滚动容器）在 pointerdown 时通过 `DeckShellBridge.captureHorizontal` 领取手势，原生不拦截、不再弹侧栏。
- 系统返回：页面返回（插件详情→列表）→关侧栏→WebView 历史/后台；插件列表页回桌面。
- 插件页等可见 tablist、设置弹窗的 nav 按钮走同一路由（tablist 优先，设置 nav 兜底）；对话页的“对话/轨迹”tablist（`data-conversation-tabs`）明确不参与左右切 tab。
- bash：`grep -R hello /workspace` 6 秒完成，host 存活。
- 前台保活：WebShellKeepAliveService + 常驻通知（43199）；切系统应用详情页 5s host 不退。
- 文件选择器：userGesture 点击 input[type=file] 拉起 com.android.fileexplorer，host 保持 ready。
- fs-search：完整 preset override 移除原生 tool-fs-search；纯 JS grep/glob 接管，实测 81ms。

## 未通过 / 不得宣称完成

- 分享 intent 与通知 extra 仍是原生回退，未迁 Web。
- V4 其余：插件/时间线/权限 preset 未全量回归。
- Phase 4 删除：ACP/SDK/原生 chat/task/DSH 设置尚未删除。
- 最终 Gate：未通过。

## 复现命令

```bash
SERIAL=192.168.82.203:43937 bash tools/harness/verify-deck-web-host.sh
node tools/harness/test-shell-sidebar.mjs
node tools/harness/test-shell-nav.mjs
node tools/harness/test-fs-search.mjs
```

手势插件源码位于与 Deck 同级的 `dsh-deck-touch` 仓库。
