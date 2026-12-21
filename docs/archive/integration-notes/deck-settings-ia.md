# DSH Deck 设置信息架构 v4（嵌入 DSH 设置）

## 入口

DSH Web 左侧栏 → 头像菜单 → 设置，打开现有 DSH 设置模态框。

模态框 navList 增加第一项：**DSH Deck 设置**，排在“账号与余额”之前。

```text
设置
├─ APP 设置        ← 新增，第一个 navCell
│  ├─ APP 设置（固定第一组）
│  │  ├─ 连接：DSH 连接、手机连接、Shizuku
│  │  ├─ 权限：麦克风/相机/通知/悬浮窗/无障碍/通知使用权
│  │  ├─ 能力：画中画、Teach、分享接收、自动归档会话
│  │  ├─ 会话：数量、归档数、立即归档/显示全部
│  │  └─ 诊断与关于：自检、日志、版本、许可
│  └─ （没有 DSH 配置，也没有重复的账号页）
├─ 账号与余额
├─ 通用设置
├─ 模型
├─ 插件管理
├─ Agent 预设
├─ IM机器人
├─ 远程连接
├─ Our Free Model
└─ 插件市场
```

DSH Deck 设置只做 App/设备能力；账号、模型、插件等继续用原有 DSH tab，不再嵌套。

## DOM 落点

- 容器：`[data-shortcut-modal="settings"]`。
- 导航：`nav button` / 现有 `navList`，优先按语义和文本定位，不依赖哈希 class。
- 插入按钮：`DSH Deck 设置`，`navLabel` 同现有样式，图标复用 `dsw-icon-settings-outline-medium`。
- 内容：在 modal 内容区追加 `[data-deck-settings-page]`；选中时隐藏 DSH 当前 section，切回其他 tab 时恢复。
- MutationObserver 监听 navList 重建，保证 DSH 重渲染后仍保留 DSH Deck 设置。

## 原生桥

`window.DeckShellBridge` 增加：

- `getAppSettings()` → JSON：权限状态、Shizuku、手机连接、host 状态、折叠参数。
- `setAppSettings(json)`：保存自动归档开关/20/7 天等。
- `requestPermission(name)`：麦克风/相机/通知等。
- `openSystemSetting(kind)`：权限页/应用详情/通知设置。
- `openPhoneSetup()` / `shizukuStatus()` / `startShizuku()`。
- `openDshSettings()`：从其他原生入口回到 DSH 设置。

## 自动归档会话

- 位置：DSH Deck 设置 → APP 设置 → 能力 → 自动归档会话。
- 默认开启；最多 20 个，最长 7 天；参数可配置。
- 折叠=归档（archived=true），持久化；“显示全部”包含已归档并标记，可恢复。
- 归档动作优先 DSH session API；无公开 API 时加最小 retention 插件，只做归档。

## 实现顺序

1. `deck-shell.js` 注入 nav 按钮 + 空页面，验证 DSH 重渲染后仍在。
2. 桥 `getAppSettings` 填权限/连接/Shizuku 状态。
3. 自动归档参数与归档动作。
4. 删旧原生 DSH 配置页；保留 PIP/Teach。
