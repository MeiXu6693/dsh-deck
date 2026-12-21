# 真机验证清单（2026-12-09）

> 前提：设备接回、Shizuku 已启动。全部步骤用 adb + CDP 自动执行，无需用户点按。

## A. 插件依赖迁移（本次修复的重点）

| 步 | 命令/检查 | 期望 |
|---|---|---|
| A1 | 装新 APK 并启动一次，打开任意会话 | 会话可正常使用 |
| A2 | `run-as ... cat profiles/web/package.json` | 只有 `dsh-deck-bridge` 一条 `file:node_modules/dsh-deck-bridge`（单组合包） |
| A3 | 插件页装一个市场插件 | 成功，不再出现 `ERR_PNPM_NO_MATCHING_VERSION` |
| A4 | `profiles/web/.plugin-manager/logs/*/pnpm.log` | 无 `NO_MATCHING_VERSION` |

## B. 沙箱工具链

| 步 | 命令 | 期望 |
|---|---|---|
| B1 | `deck-sandbox info` | 显示 alpine 版本与包数，不再是 `image: unknown` |
| B2 | `bash --version` / `git --version` / `python3 -V` / `node -v` / `npm -v` / `rg --version` / `wget -V` | 全部有输出 |
| B3 | `apk add jq` 后 `jq --version` | 成功，且重启后仍在 |
| B4 | 断网后 `apk add` | 明确失败提示，不挂起 |

## C. 手机控制

| 步 | 场景 | 期望 |
|---|---|---|
| C1 | 让 agent `phone_launch_app` 打开计算器 | 成功（Shizuku 通道） |
| C2 | 让 agent 观察并点击某个数字 | 命中，且返回新快照 id |
| C3 | 未授权的输入类动作 | 会话内出现授权卡片（允许一次/本次都允许/拒绝） |
| C4 | 第二个会话同时请求手机 | 请求挂起并出现「强行接管」提示，不报错 |
| C5 | 点「强行接管」 | 控制权立即转移，原会话下次请求继续等待 |
| C6 | 占用会话结束（run 结束）后再请求 | 立即获得（失效占用者回收） |
| C7 | 工具结果行 | 长结果只显示前 160 字摘要 |
| C8 | `hand_to_user` 卡片「我来操作」 | 打开副屏预览；状态丢失时也能打开 |

## D. 回归

| 步 | 检查 |
|---|---|
| D1 | 分享文件进新会话草稿 |
| D2 | 音量键熄屏 |
| D3 | 长按悬浮预览说话 |
| D4 | Bridge 设置编辑/导出 DSH 配置 |
| D5 | 应用内更新检查（`checkDeckUpdates` 存在） |

## E. 本次新增修复（交互静默失败）

| 步 | 场景 | 期望 |
|---|---|---|
| E1 | 授权卡片点「允许一次」 | 卡片不再停在「等待中…」；工具重试后执行成功 |
| E2 | 授权卡片点「拒绝」 | 同样有反馈，agent 收到拒绝并停手 |
| E3 | 卡片过期后再点「允许一次」 | 按钮复位并提示「这次确认已经失效」 |
| E4 | 强行接管抢不到时点击 | 按钮复位并提示「这次接管没有成功」 |
| E5 | 「我来操作」在运行已结束时点击 | 弹出具体原因（Toast），而不是毫无反应 |
| E6 | 让 agent 列应用后看回复 | 只报相关应用或数量，不整份粘贴列表 |

## 执行方式

- 一键自动检查：`tools/acceptance/verify-device.sh [serial]`（A/B 组能自动判的项直接出表，交互项打印清单）
- 构建：`./gradlew :app:assembleDebug`（**先确认没有别的 Gradle 在跑**，两个会话共用一个 checkout）
- 安装：`adb install -r -d`
- 交互：`tools/acceptance/deck-cdp.js {read|send|eval|click}`（先 `adb forward` 到当前 pid 的 devtools socket）
- 日志：`files/sandbox/host-stderr.log`、`profiles/web/.plugin-manager/logs/*/pnpm.log`、`logcat -s DeckPhone`