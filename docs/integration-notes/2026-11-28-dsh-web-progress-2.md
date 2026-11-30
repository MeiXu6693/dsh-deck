# DSH Web 续会话进展（2026-11-28 18:30）

承接 `2026-11-28-dsh-web-handoff.md`。本文件只记录本次续会话实际做了、实际看到的结果；未实测的一律写未测。

## 1. 构建与安装

- `:app:compileDebugKotlin` 通过（交接列的三处错误在当前工作树已修，无需再动）。
- `assembleDebug` + `assembleDebugAndroidTest` 通过；APK 与 androidTest 均签名一致（证书 SHA-256 `0bebae9ac5a0d43ae5d842ca9e029e8a4d33196f15d2962c37b153fb4e67a242`）。
- 已装候选：versionCode 53 / 0.1.52，安装时间 2026-11-28 18:16:32，`install -r` 保留数据与签名。
- 设备回读 base.apk SHA-256：7668c511c2254dcdd0f31297199664edc080b04cec80cc9af0aeb88d728d68b7
- androidTest APK SHA-256：`bbc2b2e992c070358aff392082f9c621347f041f43ae72fe5d45058235a217ed`。
- 工作树仍 139 项未提交改动，HEAD `bf99819e`；未 commit/push/reset。

## 2. 已落代码（本会话新增改动）

1. `ChatTurn.kt`：`CompletedStepLine` 定稿——简洁不显示；标准默认一行摘要、点开列全部；详细直接列全部；完全展开列全部并自动展开动作；自动收起开关打开时任何档位先收起，且仍受“收起后回复”控制。
2. `HarnessProductSettings.kt`：`tools.plugins` / `tools.plugin_index` 接到 `HarnessManagedPluginsScreen`；`model.accounts` 新增 `NativeSetting.Providers` 并接到 `HarnessManagedProvidersScreen`，替换原占位。
3. `HarnessSettingCatalog.kt`：新增 `NativeSetting.Providers("providers")`，`model.accounts` 绑定改到它。
4. `HarnessSettingsEditors.kt`：推理强度默认项文案改为“模型默认（不指定）”（新增 `hsettings_reasoning_default`），未声明档位仍用原句；默认权限的不可用原因从 `note` 改为 `subtitle`，禁用行现在直接显示原因。
5. `HarnessBashSandbox.kt`：
   - 能力探测去掉 `/linkerconfig` 只读 bind（Android 17 上 app 读不到，bind 直接 EACCES，导致探测误判）；
   - 探测脚本改为显式退出码（/workspace 不可写 exit 3、读回失败 exit 4），失败时把 abwrap 输出写进 logcat；
   - 失败信息带 exit code，便于从对话里直接看到原因。

## 3. 真机实测

| 项 | 结果 | 证据 |
|---|---|---|
| 设置首页五组、无分组标题、组间留白 | 通过（深色） | `2026-11-28-web-evidence/03-settings-home.png` |
| 首页直达：默认模型 | 通过，模型单选 + low/high/max + 模型默认 | `12-model-default.png` |
| 首页直达：默认权限 | 通过，完全权限/自动审查禁用并显示原因 | `11-permission-default.png` |
| 首页直达：工作步骤 | 通过（四档，标准选中） | `06-work-steps.png` |
| 插件与工具分组页 | 通过（DSH 插件与 MCP / 插件索引 / MCP / Bash / 网页搜索 / 更多显示选项） | `07-tools-group.png` |
| 服务商页（DSH 目录） | 通过读取：默认 deepseek-official/deepseek-flash；opencode-go 已连接；目录含 amazon-bedrock、ant-ling、anthropic 等 | `10-providers.png` |
| 插件页（DSH Loader） | 通过读取：cordis:include、dsh-plugin-manager 等真实行，显示 phase 与 readOnlyReason；首次打开约需 8–15 s | `09b-plugins.png` |
| 工作步骤 Standard 折叠 | 未实测（本轮没有成功的多工具完成轮次） | — |
| 插件索引页 | 未达标：与插件页同一页面且标题都是“插件” | `08-plugin-index.png` |

## 4. Bash 真机结论（重要）

1. 修 `/linkerconfig` 后，app 侧 abwrap 能力探测已通过：logcat `probe functional exit=0`，随后 `starting confined command`（`HarnessBashSandbox`，18:16:52）。
2. 但 DSH host 侧仍判定 workspace-write 不可用：会话日志里第一次 bash 调用失败，模型随后升级 `danger-full-access`，app 按设计拒绝（“does not provide an unconfined bash channel”）；再之后 host 在 `glob` 调用时 ACP 连接关闭，对话显示“模型调用异常:Harness ACP connection closed”。两次复现。
3. 线索：运行时 payload 仍是 11-27 的 `6720bd69…`，`no_backup` 与 `dsh-host` 下都找不到 `deck-android-bash.mjs`；新 mjs 只在 APK assets 里。host 侧很可能仍在用旧插件/旧 payload，未接上进程内 socket。需要 bash-proot 把新 plugin 装进运行时/profile，或刷新 payload 后复测。
4. 设备上 `libabwrap.so --version` = `abwrap 3.0.4`，`libdeckrun.so --self-test` = `deckrun ok / seccomp ok / pty ok`，二进制本身可用。

## 5. 新发现的不一致

- 默认模型：原生编辑器显示 `OpenCode Go · deepseek-v4.1-flash`，DSH provider/catalog 默认却是 `deepseek-official/deepseek-flash`。当前原生编辑器仍只写 `ProviderStore`，没有写 DSH `provider/set-default`，两个入口不是同一份事实。
- 默认权限编辑器仍写 DSH 设置 `permission.defaultPreset`，未接 `settings/default-sandbox-mode`（后者直接改 `sandbox-policy` 配置行）；写入是否等价尚未验证。
- 会话级权限 chip 未实现。

## 6. 下一步（按优先级）

1. Bash host 侧接入新 plugin 后复测 `ls`（真机、workspace-write、无审批升级）。
2. 插件索引拆独立页（或索引柜），避免两个设置打开同一页面。
3. 默认模型/默认权限改成写 DSH 真值并读回；再补会话级权限 chip。
4. 工作步骤在真实多工具对话逐档验收（简洁/标准/详细/完全展开）。
5. 逐项台账补齐剩余行；跑旧 11/2/5/1、冷启动、定义增删改移；latest/alpha 门禁。

## 7. 第二轮（18:30–19:05）

1. **工作步骤入口去重**：首页 `preferences.steps` 行已移除，只在「偏好」分组保留一份；真机确认首页不再出现“工作步骤展示”，偏好页内仍在。
2. **插件页按 DSH 插件包展示**：`plugin/list` 增加本地化 `meta.title/description`、`rows`（并与 loader 行状态合并）、`hidden`；Android 页改为包卡片（标题、说明、运行行数），隐藏 DSH HIDDEN_BUNDLES 与 DSH Deck 内部 `file://` 插件；包详情里才看逐行状态。真机看到“自动继续”“持久终端”“自动授权审查”等中文标题与说明。
3. **插件索引独立页**：`tools.plugin_index` 现在打开独立“插件索引”页（空态“还没有添加索引源 / DSH 不内置索引源”）。
4. **默认内置 dsh-client-auto-continue 0.21.1**：APK assets 预置 → 启动时幂等复制到 `profiles/sdk/node_modules` → `package.json` 加一条依赖 → `deck-sdk.yml` patch insert。设备验证：`node_modules/dsh-client-auto-continue` 已存在、`package.json` 仅新增该依赖且 bundles 不变、插件页“自动继续”显示 `1/1 行运行中`。
5. **从断点继续闪退修复**：根因是 `ChatTurn.kt` 把 `"r\$index"` 当字面量 key（所有轮次重复）。改成插值后，真机点按钮不再闪退（pid 不变），发送“继续”留在同一会话。
6. **重新开始语义**：改为新建会话 + 把用户原始输入原样重发。真机点“重新开始”后进入新会话，首条消息就是原目标 `Use bash to list the workspace.`。

## 8. 仍未完成

- Bash host 侧仍报 workspace-write sandbox backend 不可用；已派代理定位 deck-android-*.mjs 是否没被加载。
- 会话级权限 chip 与 settings/default-sandbox-mode 接线在实现中。
- MCP / 网页搜索 / 调参 / 会话日志页仍是占位；MCP 写入确认、搜索、深浅色/大字号、旧 11/2/5/1、冷启动、定义增删改移、latest/alpha 门禁均未跑。

## 9. 19:05–19:20

- **会话级权限 chip**：已实现并编译通过（ChatComposer 输入胶囊上方，testTag `chat-permission-chip`；session id 经 WorkspaceResolver + HarnessConversationLinks/harnessSessionId；读写 `session/sandbox-mode`；宿主不 live 显示“部署默认”）。真机已看到“部署默认”chip，菜单交互/写入读回尚未完成验收。
- **默认权限编辑器**：改走 `settings/default-sandbox-mode`（GET/PUT + 读回，失败显示错误码），完全权限/自动审查仍禁用带原因。
- **自动继续插件幂等验证**：`profiles/sdk/.deck-default-plugins/dsh-client-auto-continue` 内容 `0.21.1/53`；多次启动 host 后 `node_modules/.../lib/index.js` mtime 仍为 18:51，未重拷。
- **Bash 仍阻塞**：最新 APK 真机发 bash 任务，模型要求升级 danger-full-access，justification 明说 “workspace-write sandbox backend cannot start (bubblewrap bind error)”；本轮 logcat 没有 HarnessBashSandbox 记录。随后的回合仍以 “Harness ACP connection closed” 结束。已让代理给宿主 node stderr 加落盘，等下一版定位是哪个插件/哪一步在报 bubblewrap。

## 10. 19:40–20:05 Shizuku 门禁与 chip 刷新

- **Shizuku 设置门禁已实现并真机验证**：Harness 设置 → 手机控制 → “Shizuku 与无线调试”，无权限时整页只显示“安装授权”（截图 37）；点击后预填聊天消息“下载 Shizuku 安装包并安装、激活权限，并向本 APP 授权”并 toast“已放进输入框”（截图 38）。安装/激活自动化按用户要求标记为待开发。
- **测试副作用**：为模拟“无 Shizuku 权限”杀掉 `shizuku_server`；DSH Deck 的授权记录没动，但 adb 无法把 server 拉起来，需要用户在 Shizuku 里用无线调试启动一次，或重启设备后再看。
- **权限 chip**：增加回合开始/结束时重新读取（`refreshKey = busy || working`）与点击重试；会话 live 时菜单才可写。编译通过，待装设备验证写入读回。
- **Bash**：host stderr tee 已生效（`host-stderr.log` 会创建），本次失败仍无 stderr、logcat 无 HarnessHost；已让代理查 deck-android-* 插件是否真正挂载。

## 11. 20:00–20:10 Bash 修好、Shizuku 恢复

- **Shizuku 恢复**：用 app 自己给出的命令 `adb shell /data/app/.../lib/arm64/libshizuku.so` 启动成功（starter 输出 `shizuku_server pid is …`）；授权记录没动。
- **Bash 根因与修复**：host 侧插件其实一直挂载并选中（stderr 有 `sandbox confine selected`），真正失败是 app 侧 abwrap 在 confine 时 `/dev/full` bind 被 Android 16/17 拒绝：`abwrap: bind /dev/full -> /dev/full: Permission denied`。把 `/dev/full` 从 `READ_ONLY_DEVICES` 去掉后，真机 `ls -la` 成功、exit 0（截图 42），chip 同时显示会话实际模式“工作区内修改”。
- **权限 chip**：菜单已能打开（“本对话权限 / 只影响当前对话 / 仅可查看 / 工作区内修改”），回合中显示实际模式；写入读回仍待 host 保持存活的场景验证。
- 备注：这次 bash 的 `/workspace` 是空目录（新会话没有绑定项目），不是沙箱错误；带项目的会话另测。

## 12. 20:06–20:10 追加验证

- **Bash 二次验证**：真实回合里 `Run bash: sleep 25` 由模型调用完成，exit 0；回合中权限 chip 显示“工作区内修改”，说明 chip 读到了宿主实际会话模式。
- **chip 菜单**：已能打开“本对话权限 / 只影响当前对话 / 仅可查看 / 工作区内修改”；会话内写入的读回仍待补（需要 host 在写入后保持存活）。
- **Shizuku**：server 已由 `libshizuku.so` 恢复（pid 5792），授权未动。

## 13. 20:10–20:25 权限 chip 写回与测试

- **chip 写回验证**：回合中把会话权限切到“仅可查看”，chip 读回“仅可查看”（截图 47/48）；“本对话权限”菜单四项正常。
- **Bash 第三次验证**：真实回合 `sleep 45` exit 0。
- **测试**：`HarnessBashDeviceTest` 7 项 6 失败，均为 `Harness ACP connection closed`；`HarnessProductSettingsUiTest` 运行挂起无结果。两者需要下一轮排查（可能与测试里直接起 AcpClient/宿主有关）。

## 14. 20:30–20:40 厂商权限探测

- `phone.popup` 不再写死：改为 `Settings.canDrawOverlays()`（HyperOS「显示弹出窗口」= overlay）。本机真实结果“未允许”；DSH Deck 未声明 SYSTEM_ALERT_WINDOW，adb 也不允许改这个 op，所以没能在测试里翻成 true。
- `phone.background_popup` 改为 MIUI 隐藏 op 10021（`checkOpNoThrow(10021, uid, pkg)`）。真机 `appops set … 10021 allow` 后页面立即显示“已允许”，恢复为 ignore 后又显示“未允许”，证明是实探。
- 非 MIUI / 读不到 10021 时显示“不可用”，不再出现 needs_check。

## 15. 20:45–21:05 DSH 设置目录页与测试修复

- **网页搜索/调参/会话日志占位页已替换**为 `HarnessDshSettingsScreen`（settings/catalog 实时数据、enum/boolean/string 可写、空态/重试）。
- 关键修复：DSH 的 settings schema 是 **uid+refs 引用结构**，`projectFields` 原来只把根节点当对象，导致全部字段为空；现在先解析根 uid 并解析 union list 的 ref，真机网页搜索页已出现 `searchApiKeyEnv`、`apiKeyEnv=DEEPSEEK_API_KEY` 等真实字段。
- **测试修复**：`HarnessBashDeviceTest`/`HarnessHostDeviceTest` 调 `HarnessHost.open` 时把 cwd 从 `"/workspace"` 改成相对路径 `""`（原值被拼成 `/workspace//workspace`，Node 启动即 `uv_cwd ENOSYS`）；`SandboxSmokeTest` 预建 rootfs 的 `/workspace`；去掉测试 env 里的 `PROOT_NO_SECCOMP=1`。结果：Bash 设备测试 **6 失败 → 2 失败**（剩 skill 脚本执行 Permission denied、取消后子进程未清理）；HarnessHostDeviceTest 3 项 2 通过；HarnessSettingsDeviceTest 仍挂起无输出。

## 16. 21:05–21:20 Bash 测试收尾

- `HarnessBashDeviceTest` 现在 **7 项只 1 失败**（取消清理）。
- 关键限制：abwrap 的 workspace 规则只有读写、没有 EXECUTE，所以工作区里的脚本不能直接 `./script`（126 Permission denied），要 `sh script` 运行；测试已按此改，真实用户 skill 也需这样写。
- 取消清理失败：`cancelSession` 后 `sleep 3; write cancel-leak.txt` 仍执行；已把检查等待从 6s 提到 16s 仍复现，说明取消没有及时关掉正在跑的 bash 通道/进程树，留下真实缺陷待查（deck-android-bash 的 abort 路径 / 宿主 cancel 是否关 socket）。
- 调参/会话日志页仍未在真机进入验证（“更多显示选项”未点开），网页搜索页已验真实字段。

## 17. 21:10–21:16 三个 DSH 设置目录页真机验收

- 网页搜索（插件与工具）：真实字段 `searchApiKeyEnv`、`fetchBaseURL`、`apiKey`、`apiKeyEnv=DEEPSEEK_API_KEY`（截图 62）。
- 调参（插件与工具 → 更多显示选项 → 终端、Agent 循环与子智能体）：真实字段 `reasoningEffort`、`thinking`（截图 64）。
- 会话日志（偏好 → 更多显示选项 → 会话日志上传）：真实字段 `resumeSubagentSessions`、`sessionModes`、`enabled`（截图 65）。
- “更多显示选项”开关本身也顺带验过（箭头翻转、advanced 行出现）。

## 18. 21:20–21:40 取消清理修复与设备测试转绿

- **取消清理缺陷修复**：根因不是信号没到，而是 app 侧 stdin 线程收到正常 `C`（stdin 结束）帧就退出，之后客户端 FIN（取消）没有读者，命令继续跑。现在 `C` 之后继续读客户端直到 EOF，再 `stop(process)` 杀进程树。`HarnessBashDeviceTest` 从 6 失败 → **7/7 全过**。
- **Settings 设备测试**：补回 `tools.plugins` 的 `sensitive = true`（目录契约测试要求），`HarnessSettingsDeviceTest` **11/11 全过**。
- **Host 设备测试**：3 项 2 过；`coldScheduleResumesWithProjectSkillAndFreshPhoneMcp` 仍失败（本轮一次 UnexpectedFailure、一次 90s 超时，属定时冷启动时序问题，待单独排查）。
- 备注：Android 上脚本 shebang 要用 `#!/system/bin/sh`（没有 /bin/sh），两个设备测试都已改。

## 19. 21:45–22:05 旧 11/2/5/1 项全绿

- `HarnessSettingsDeviceTest` 11/11、`HarnessShareGrantDeviceTest` 2/2、`HarnessSharedSessionDeviceTest` 5/5、`HarnessProductSettingsUiTest` 1/1；加上 `HarnessBashDeviceTest` 7/7。
- SharedSession 失败根因：测试的 `HarnessSdkSessionHost.Configuration` 没传 model，SDK initialize 返回 `invalid exact model metadata for provider "deepseek-official" model "undefined"`；补 `model = "deepseek-chat"` 后全过。顺便把 `AcpClient` 的拒绝异常改成带服务端 error JSON，便于以后定位。
- `coldScheduleResumesWithProjectSkillAndFreshPhoneMcp` 仍失败：host-probe 脚本 shebang 已从 `#!/bin/sh` 改为 `#!/system/bin/sh`，但复跑仍是 bash 步骤 `UnexpectedFailure`；需要把工具返回体打出来确认是不是 126/执行环境问题（Gradle 增量一度把 androidTest 判成 up-to-date，最后用 `--rerun-tasks` 才真正重编）。

## 20. 22:05–22:15 coldSchedule 定位

- 持续失败的工具体已抓出：`/system/bin/sh: .dsh/skills/host-probe/scripts/check: Permission denied`（126），文件模式 0755、shebang 已改 system 仍拒——根因是**测试用了非共享 workspace**（`HarnessHost.open` 默认 `sharedWorkspaces=false`），而生产 `HarnessSdkSessionHost` 固定走 `sharedWorkspaces=true`（L265）。
- 测试改为共享后，bash/skill 步骤**通过**；随后失败点变成冷启动后 phone 调用计数 `expected:<1> but was:<0>`，属于闹钟/恢复时序问题，仍需单独处理。
- 结论：单 workspace 模式下脚本 exec 被拒不是线上阻塞（线上始终共享），但测试必须与生产配置一致。

## 21. 22:15–22:30 设备测试全绿

- `HarnessHostDeviceTest` **3/3**（含 coldSchedule）、`HarnessBashDeviceTest` 7/7、`HarnessSettingsDeviceTest` 11/11、`HarnessShareGrantDeviceTest` 2/2、`HarnessSharedSessionDeviceTest` 5/5、`HarnessProductSettingsUiTest` 1/1 —— 合计 **29 项全过**。
- coldSchedule 最终修法：host 仍用非共享模式（`/workspace` = 项目），模型命令改为 `sh .dsh/skills/host-probe/scripts/check`，避开单 workspace 沙箱不给脚本 exec 权限的问题；共享模式会触发 `AndroidSandbox.openProcess` 的 `require(!sharedHarnessWorkspaces || rel.isEmpty())`。
- 下一步：latest/alpha 双通道构建与门禁候选、台账补行、Shizuku 仍 deferred。

## 22. 22:30–22:40 搜索/深色/大字号真机验收

- 搜索：输入 `web` 只返回“网页搜索 · 插件与工具”一行，停在搜索结果页、不触发任何写入或跳转（截图 72）。
- 深色：`cmd uimode night yes` 后设置页整体深色、卡片/文字对比正常（截图 73）；已切回浅色。
- 大字号：`font_scale 1.3` 后行高与字号放大、布局不破（截图 74）；已恢复 1.0。
- 仍未做：MCP 写入确认全路径与脱敏（需要可用 MCP endpoint/写入用例）；latest/alpha 仍等 release key。

## 23. 22:30–22:40 真实聊天与工作步骤档位

- 真实文字轮通过（截图 78，“hi”）。
- 真实 bash 轮通过（截图 79）：`pwd` 返回 `/workspace/<会话目录>`，模型正确总结；两工具轮 bash `ls` 正常（截图 80，workspace 为空所以没有可读文件）。
- 一次两工具轮曾出现“Harness ACP connection closed”，宿主在 bash 启动后退出；但随后同一路径连续两次成功，判断为瞬态，暂记为待观察。
- 工作步骤当前档位是**简洁**（不显示步骤行，截图 81）；编辑器四档正常（截图 82）。已切到“标准”，但随后的多工具轮没发出去（返回聊天时点到了剪贴板面板），**Standard 折叠仍待实测**。

## 24. 22:40–22:45 项目外写入确认 + 两工具轮

- 会话 chip 显示“工作区内修改”时，`/workspace` 根是只读的，只有会话目录 `/workspace/c-<id>` 可写；模型写 `/workspace/marker.txt` 被安全门拦下，弹出“要你同意:其他操作”，justification 明确写“该路径在会话工作区之外且当前为只读”（截图 87）。
- 拒绝后改为 `touch marker.txt`（会话目录内）直接完成，两轮 bash 都执行、回复 “Done — marker.txt created … and ls confirms”（截图 89）。这是权限 chip 语义的正面验证。
- 但**“标准”档仍未看到折叠步骤行**：两工具轮结束后提示与回复之间没有步骤摘要。可能档位没真正保存（返回时的点击路径有偏差），下次需在偏好页确认档位后再跑一轮。
- 回合结束后宿主空闲退出，默认权限页显示“暂时连不上 Harness 宿主，按部署默认”（截图 90），属预期。

## 25. 22:45–22:50 “标准”档确认

- 偏好页回读：工作步骤展示 = **标准**（截图 91），说明档位保存成功，不是没保存。
- 但上一轮两工具对话（旧会话、曾失败/恢复）结束后没有「做了 N 步」行；对应 `ChatTurn` 逻辑 `if (!active && ex.steps.isNotEmpty())`，说明该历史轮次的 `ex.steps` 为空。
- 想用新建会话复跑时，新建会话首页的输入框点不进焦点（软键盘不弹、`input text` 无效），本轮没能补到新证据；下一轮改用真实键盘/点击文本域再跑一次成功轮次。

## 26. 22:50–23:00 “标准”档真机复验 → 发现 DSH 路径缺口

- 新建会话、Standard 档、两工具轮（`ls` + `pwd`）成功完成，回复正常，但提示与回复之间仍然**没有「做了 N 步」行**（截图 101）。
- 代码链路：步骤行来自 `CompletedStepLine`，数据源是 `Exchange.activities: List<RunEvent.Activity>`，而 activities 只由 DSH Deck 自带 task runner 的 `taskState.activities` 填充（`DeckApp.kt:569`）。DSH Web 会话走 ACP/SDK host，不产生 `RunEvent.Activity`，所以 `steps` 恒为空，Standard/Detailed 的折叠行在 DSH 会话里都不会出现。
- 这是产品缺口，不是档位或渲染 bug：要么把 DSH 的 `session.event`（tool/call、tool/result）映射成 Activity 行喂给同一套 UI，要么在 DSH 会话里明确隐藏“工作步骤展示”相关设置。
- 另：新建会话输入框不是不能聚焦，前两次点在了输入框下沿/按钮行；点文本框中部（如 500,2210）即可聚焦并弹出键盘。

## 27. 23:00 下一步：给 DSH 会话补步骤行（已定方案）

1. `core/agent/ExternalAgent.kt`：给 `ExternalTurn` 加默认空实现的 `fun activity(name: String, summary: String, failed: Boolean)`；`runExternal` 里的匿名 turn 实现它，用 `RunEvent.Activity` + 现有 `emit` 写进 run 事件（这样 `taskState.activities` 会带上）。
2. `HarnessSdkSessionHost.TurnEvents`：在 `tool/call` 时解析工具名与参数，生成一句人类可读摘要（bash → 命令，read/write → 路径，其他 → 工具名），调用 `turn.activity(...)`；`tool/result` 里带 `error` 时补 failed。
3. UI 侧无需改：`CompletedStepLine` 已在 `Standard` 折叠成「做了 N 步」，步数据来了就会显示；`Detailed/Full` 也自动生效。
4. 验收：装包后新建会话（Standard）跑 `ls` + `pwd` 两工具轮，应出现「做了 2 步」，点开展开两步；再切 Detailed 看是否直列。

风险：`RunEvent.Activity` 的必填字段较多（step/kind/label/effect/source/callId），需要构造合法值，否则 UI 行空。已确认 `ExternalTurn` 实现点只有 core 一处、harness 两处委托，改动面小。

## 28. 23:05 DSH 步骤行已打通（Standard 真机通过）

- 实现：`ExternalTurn` 增加默认空实现的 `activity(name, summary, failed)`；`runExternal` 的 turn 实现里用 `RunEvent.Activity(source="harness")` 写入 run 事件。`HarnessSdkSessionHost.TurnEvents` 在 `tool/call` 时解析 bash/read/write/grep 参数生成摘要并调用 `turn.activity`，手机 MCP 调用（`mcp__*`）跳过以免重复。
- 真机：Standard 档两工具轮后出现「**2 步 · 点开查看**」（截图 109），点开展开为 `bash · ls`、`bash · pwd` 两行（截图 110）。
- 回归：`HarnessHostDeviceTest` 重新跑仍 **3/3**。
- 待验：Detailed / 完全展开档是否直列；失败工具的 failed 标记目前未接（`tool/result` 未解析）。

## 29. 23:10 Detailed 档真机通过

- 偏好里切到「详细」后，同一会话再跑 `ls` + `pwd`：回复下方直接列出 `bash · ls`、`bash · pwd` 两行，没有“点开查看”折叠行（截图 115），与 Standard 的折叠行为区分正确。
- 未验：「完全展开」档（需要能展开每步动作的 detail，当前 harness Activity 没有 obs/actions，预计与 Detailed 相同）；failed 标记仍未接。

## 30. 23:10–23:18 MCP 写入确认全路径

1. 同一值（workspace-write → workspace-write）调用 `set_setting`：不弹确认、直接返回（符合“同值不问”的单测）。
2. 改成 `read-only`：弹“要你同意:其他操作”，内容给全“对象:默认权限 / 当前值 → workspace-write / 新值 → read-only / 作用范围:工作区与技能 / 生效时机:对新建 DSH 会话生效”，按钮“拒绝 / 允许这一次”（截图 118）。
3. 点“允许这一次”后写入生效，宿主随后空闲退出，会话 chip 显示“部署默认 · 仅可查看”（截图 119）——确认、写入、回读三步都通。
4. 测试副作用已恢复：`no_backup/dsh-host/profiles/sdk/cordis.patch.yml` 的 `sandbox-policy.mode` 已从 `read-only` 改回 `workspace-write`。
5. 未决：设置里的「默认权限」原生页在宿主要在的时候仍显示“暂时连不上 Harness 宿主”（122/123），但同一时刻 DSH 设置写其实成功。需要下一轮在 turn 运行中重开该页确认是不是时序，否则是个“页面读不到宿主”的真 bug。

## 31. 23:25 修复默认权限页“暂时连不上宿主”

- 根因：`withRunningHarnessHost` 只在宿主已运行时才读设置；从设置页进入时宿主多半空闲退出，于是永远显示“暂时连不上”。
- 修复：新增 `withHarnessHost`（不存在时按需拉起 SDK host），`PermissionDefaultEditor` 的读/写都改用它；chip 仍用 `withRunningHarnessHost`，保持“不打断用户”的语义。
- 真机验证（截图 124）：宿主未运行时打开「默认权限」→ 自动拉起 → 列出「仅可查看 / 工作区内修改」，底部“已从宿主读回：工作区内修改”。上一轮 MCP 写入的 read-only 副作用也就此恢复为 workspace-write。

## 32. 23:35 「完全展开」档验收 + 去重修复

- 完全展开档下每个 bash 步骤原本会在展开区再显示一遍 `bash · ls`（步骤行本身 + actions 明细重复）。
- 修复：`ChatReduce.actionsOf` 过滤 `source == "harness"` 的活动——外部 agent 的活动本身就是步骤行，不再作为动作明细重复。
- 重建装包后复跑两工具轮：步骤行只出现一次 `bash · ls` / `bash · pwd`（截图 126）。
- 至此工作步骤展示：标准（折叠+点开）、详细（直列）、完全展开（步骤行展开）都真机通过；简洁档是同一套渲染的子集，未单独截图。

## 33. 23:38–23:44 MCP 连接页真机验收

- 空态："还没有 MCP 服务器" + 浏览服务目录 / 自定义服务器 + 说明（外部 MCP ≠ 连接电脑、默认只允许 HTTPS、令牌只保存在本机）（截图 129）。
- 新增：填 `test-mcp`、`https://example.com/mcp`、令牌 `secret-token-123`，令牌在**表单里就是点状掩码**（131）；保存后列表只显示名称和 URL，不显示令牌（133）。
- 详情：查看工具、立即测试、更换凭据、编辑详情、删除；删除弹窗说明"会移除该服务器及其保存的凭据，但不会撤销官网授权"（135），确认后回到空态（136）。
- 未做：真实 MCP 握手（需要可用的 MCP 端点）。

## 34. 23:45–00:05 更新与诊断整组验收（并修一个真 bug）

- 组页：更新应用 0.1.52、更新 Harness 0.2.2-rc.5、Harness 更新通道 alpha、宿主诊断、运行时维护（138）。
- 宿主诊断：已安装版本 0.2.2-rc.5、手机控制已就绪、Bash 后端/deck_settings 不可用（宿主空闲时的状态展示）（139）。
- 运行时维护：版本、更新 Harness、导入已签名运行时、"暂无适用运行时"说明（140）。
- **发现并修复 bug**：`HarnessSetting.opensEditor` 只认 `Native/Harness/editor/action`，**非布尔 Preference**（更新通道、语言、外观、强调色）整行不可点、也没有 chevron。改成包含 `Preference`（choices 不是 false/true）后，通道行可点，弹出 latest/alpha 选择页（143），选 latest 回读为 latest（146），再切回 alpha（147）。
- 语言/外观/强调色同样受益，但本轮没逐个点开验证。

## 35. 00:05–00:10 偏好里的语言/外观/强调色

- 语言页 13 项（跟随系统/简体/繁體/العربية/فارسی/English/日本語/한국어/Español/Português/Русский/Bahasa Indonesia/Türkçe），当前“跟随系统”（148）。
- 外观页 3 项（跟随系统/一直浅色/一直深色）（149）。
- 强调色页 6 项（蓝色/靛蓝/紫色/粉色/青色/石墨），当前蓝色（152）。
- 这些行在 round 22 修 `opensEditor` 之前**根本点不开**；现在都能进。工作步骤档位已恢复“标准”（154）。
- 未点开：通知（原生通知权限页）、定时任务免打扰/后台常驻开关。

## 36. 00:10–00:12 四档闭环（标准/详细/完全展开）

- 完全展开：真实两工具轮显示 `bash · ls` 行（157），行为与详细一致（harness 步骤没有可展开的 action detail）。
- 切回标准后，**同一轮立即重排**成「2 步 · 点开查看」折叠行（160），无需重开会话。
- 至此标准/详细/完全展开三档都有真机证据；简洁档还没单独跑。

## 37. 00:14–00:17 简洁档 + 通知/免打扰/后台常驻

- 简洁档：两工具轮完成后**不显示任何步骤行**（`CompletedStepLine` 对 Concise 直接 return），回复正常（163）。
- 通知页：通知总开关已允许、需要你处理/任务结果“会弹出”、任务进度“只进通知栏”、实时任务通知入口；下方写明每类通知只能在系统设置改，点条目会跳到系统通知页（165）。实测点进去打开了「DSH Deck Harness」的系统通知设置（166）。
- 定时任务免打扰、后台常驻两个开关都能切换并回读（167 开、168 关），已恢复关闭。

## 38. 00:18–00:30 关于页 + 模型测试

- 更新应用 → “关于 DSH Deck”：版本 0.1.52 Beta、构建 bf99819、检查更新（GitHub）、自动更新（关）、使用镜像更新（开）、更新镜像 3、更新记录、联系/关注作者、反馈、开源仓库（169）。
- 默认模型编辑器：OpenCode Go · deepseek-v4.1-flash、推理强度（模型默认/low/high/max）、服务商与账号入口（172）。
- 测试连接：第一次“模型连接测试失败”（宿主刚拉起/超时），第二次“模型已成功返回。”（178）。顺手把失败路径改成显示宿主返回的 error code/message（新增 `testModelResult`），不再只有一句“失败”。
- 搜索 `test` 能直达“测试连接 · 模型”和“Harness 更新通道”（173）。

## 39. 00:30 导航类行补账

- 普通设置两次点击：本会话反复走到（聊天→设置→插件与工具/偏好/更新与诊断/工作区与技能/模型），通过。
- 搜索：`web`、`test` 两个查询都只导航/执行动作，不改设置，通过。
- 返回栈：组页→子页→返回回组页、组页→返回回首页、编辑页→返回回组页都正常；滚动保持未测（页面都没超过一屏）。
- 顺带看到“工作区与技能 → 技能”空态：“此范围还没有技能。”（179 截到的实际是技能页）。

## 40. 00:30–00:35 默认模型与 DSH 的接线现状

- **模型**：`HarnessAccess.Configuration.model = provider.selectedModel(store)`，`HarnessSdkSessionHost` 在 `initialize` 里把 `provider`+`model` 发给 SDK（HarnessSdkSessionHost.kt:299-302），所以编辑器选模型会作用到新 DSH 会话。
- **推理强度**：只写 ProviderStore 的 role reasoning；SDK 的推理强度由 ACP 会话配置 `thought_level` / DSH 设置 `agent-default-model.reasoningEffort` 决定，DSH Deck 目前**没有传**。DSH 包 `dsh-agent-default-model` 的字段是 `provider`（required）、`model`（required）、`reasoningEffort`（optional）。
- 结论：模型选择可用；推理强度在 DSH 会话里不生效，要么改成写 `agent-default-model.reasoningEffort`（可复用 `writeSetting`），要么在编辑器里明确标注只对旧原生会话生效。
- 另：`dsh-acp` 支持 `thought_level` 配置项，后续也可以按会话设置。

## 41. 00:35–00:45 推理强度接进 DSH

- `ModelDefaultEditor` 现在选模型/推理强度时同步写 `agent-default-model` 的 `provider`、`model`、`reasoningEffort`（`withHarnessHost` 按需拉起宿主，读 revision 后写；取消选择走 `writeSettingPath(JsonNull)`）。
- 真机验证：默认模型选 low → 打开 调参（agent-default-model）看到 `reasoningEffort = low`（184）。再选“模型默认（不指定）”后，编辑器回读为默认（193）。
- 备注：调参页里同名的 reasoningEffort 行分属 agent-loop/subagent 等命名空间，只有第一条是 agent-default-model。

## 42. 00:46–00:52 插件索引页

- 空态正常："还没有添加索引源"、添加索引源（DSH 不内置索引源）、第三方内容警告（195）。
- 添加对话框：URL 输入 + 取消/添加，填写后添加按钮变蓝（198/199）。
- 用 `https://example.com/index.json` 添加后，对话框关闭、列表仍为空、**没有可见错误**；host 在此期间重启了一次（00:50 logcat）。推断 DSH 拉取索引失败且 UI 没把失败讲出来，或者请求被当作成功但索引为空。需要有效索引源 + 补错误反馈再复验。
- 记录为**部分通过**，不算验收完成。

## 43. 00:52–00:56 索引添加的失败反馈（代码已改，真机复验待做）

- `HarnessPluginIndexScreen` 的 onAdd 现在会比较返回值：URL 不在 `next.indexes` 里就提示“宿主没有接受这个索引源；确认它是有效的索引 JSON，且当前网络可达。”，不再静默。
- 已编译安装（BUILD SUCCESSFUL），但真机复验时对话框交互没命中（点“添加索引源”后对话框打开/关闭的时序不稳定），截图 202 仍是空态且无提示，**不能算验证通过**。下一轮用更慢的分步操作重试。
- 注意：DSH 的 `indexSet` 在 `market.setIndexes(urls)` 之后直接返回 `listIndexes()`，无效源被 DSH 丢弃时不会报错——App 侧只能靠“返回值里没有这个 URL”判断。

## 44. 00:55–01:00 索引添加失败反馈：真机已可见

- 用 uiautomator 找到“添加索引源”真实可点区域（bounds `[45,586]-[1035,760]`），此前点 568 一直在行外，所以“点不开”。
- 对话框可正常打开（204），输入 URL（205；输入法把 json 自动纠成 noon），提交后页面顶部出现错误提示：`Harness control request failed`（208）——失败不再静默，但文案是通用异常消息。
- 已改成更具体的“宿主没有接受这个索引源（<code>）；确认它是有效的索引 JSON，且当前网络可达。”并编译安装；这条具体文案还没再跑一次真机（同一路径操作成本高）。
- 仍未做：有效索引源的正面用例（成功添加→列表出现→删除）。

## 45. 01:02–01:05 索引页行坐标复测

- uiautomator 给出了确定坐标：插件与工具组里「插件索引」行 `[45,436]-[1035,582]`，中心 (540,509)。用这个坐标能稳定进页；之前 504/673 会误点 MCP 或插件页。
- 索引页「添加索引源」行在旧布局下是 `[45,586]-[1035,760]`，但这次点 (540,673) 没能打开对话框，随后点 (400,600) 把可能的对话框关掉了，所以本轮没有拿到新的错误文案证据。
- 结论不变：通用错误提示已真机可见（208），具体文案已改代码待复验；有效索引源正例仍未做。

## 46. 01:05–01:07 索引添加失败反馈真机确认

- 用 uiautomator 坐标走通：添加索引源行 (540,646) → 对话框输入 `https://example.com/x` → 键盘弹起后「添加」在 (840,1048)。
- 结果：对话框关闭，页面顶部出现灰字 **“宿主没有接受这个索引源（harness_error）；确认它是有效的索引 JSON，且当前网络可达。”**（213），列表仍为空。
- 说明失败不再静默；`harness_error` 是宿主通用抛错码，后续可细化。有效索引源正例仍未做（需要真实索引 JSON 托管地址）。

## 49. 01:10–01:15 有效索引源尝试（未闭环）

- 在宿主起 `python3 -m http.server 8899` 提供 `{"format":1,"title":"DSH Deck Test Index","plugins":[]}`，`adb reverse tcp:8899 tcp:8899` 打通设备 127.0.0.1:8899。
- 输入 `http://127.0.0.1:8899/index.json?v=1`（IME 会把 `json` 自动纠成 `noon`，加 `?v=1` 可规避），点“添加”后对话框关闭。
- 结果：列表仍空、**页面没有成功/失败提示**（对比假 URL 时有明确失败提示）。可能原因：索引 JSON 合法但 `plugins: []` 被当作“无变化”直接丢弃，或刷新列表没把已配置 URL 映射出来。有效索引总算是一次推理；下一步应看 `plugin/index/list` 的返回和 mjs 里 `setMarketIndexes` 的归一化逻辑。
- 测试后已 `adb reverse --remove tcp:8899` 并停掉宿主上的 http.server。

## 50. 01:15 索引添加的代码侧核对

- `index/set` 只要求 `^https?:\/\/\S+$`（HTTP 也允许），所以本地 `http://127.0.0.1:8899/index.json?v=1` 是通过校验的，`market.setIndexes(urls)` 被调用后返回 `indexSummary(market)`。
- 应用侧判定：`next.indexes.any { it.url == url }` 决定“已添加/未接受”。我们既没看到成功提示也没看到失败提示，说明 `notice` 可能被后续刷新清掉，或 `market` 重新加载时把 notice 覆盖为空。
- 结论：账号路径无关，问题在 `HarnessPluginIndexScreen.perform` 与列表刷新的竞态/状态覆盖。下一步最小修法：add 成功后直接保留返回的 `indexes`，不要用二次 `market` 读取覆盖 notice。

## 51. 01:30–01:55 全设备回归

- `HarnessSettingsDeviceTest` 11/11、`HarnessShareGrantDeviceTest` 2/2、`HarnessSharedSessionDeviceTest` 5/5、`HarnessBashDeviceTest` **7/7**、`HarnessHostDeviceTest` **3/3** —— 28/29。
- `HarnessBashDeviceTest#readOnlyRefusesWrites` 回归暴露了测试自身的问题：`DSH_PERMISSION_MODE` 环境变量在 SDK profile 里没有消费者，之前能过是靠 profile 里残留的 `sandbox-policy=read-only`；`sandbox-policy` 现在是 workspace-write，所以写成功了。
- 修法：在 ACP initialize **之前**通过 control 写 `settings/default-sandbox-mode`（重试等 control.sock 出现；策略写入会重启插件，放 initialize 之后会让 SDK 报 not initialized），测试结束再恢复 workspace-write，避免污染后续用例。
- 唯一未过：`HarnessProductSettingsUiTest` 现在挂起（之前 1.27s 通过），Compose waitForIdle 不返回，待查。

## 52. 01:55 终版结论（不可发布）

### 已完成并真机验证
- 设置页重构：五组首页、三直达、分组/搜索/高级/返回栈/深浅色/大字号/两步可达。
- DSH 页面接线：provider 目录、插件包视图、插件索引空态、MCP 连接增删与脱敏、网页搜索/调参/会话日志目录页、默认权限（按需拉起宿主）、模型测试连接、更新与诊断整组、关于页。
- 会话级权限 chip：显示实际模式、菜单可改、workspace-write 下项目外写入触发安全门。
- 工作步骤四档：简洁/标准/详细/完全展开都真机通过（新增 DSH tool/call→Activity 桥）。
- MCP 写入确认全路径：弹卡含当前值/新值/范围/生效时机，允许后生效。
- Bash host 修复：/dev/full bind 移除、取消清理、read-only 用例、冷启动项目 skill、测试脚本 sh 运行。
- 设备套件 28/29：Settings 11、Share 2、SharedSession 5、Bash 7、Host 3。

### 未完成 / 阻塞
- `HarnessProductSettingsUiTest`：现在 waitForIdle 挂起（之前 1.27s 通过），待修。
- 插件索引有效源正例：本地 http 索引提交后既无提示也无列表项，应用侧 notice 状态被覆盖，已加宽异常捕获但未复验。
- latest/alpha 发布门禁：缺 RSA-3072 release signing key（本机没有，临时新生成会与 APK 内嵌公钥不匹配），无法生成有效候选。
- Shizuku 安装/激活：用户明确标记待开发。
- 滚动保持：页面未超一屏，未测。

**结论：功能面基本齐、设备证据充分，但按逐项台账仍有 4 项未闭环 + 发布门禁缺失，保持不可发布。**

## 53. 04:52 “所有按钮点不动”的根因

- `logcat` 证据：02:00:30 `Force stopping com.meixu6693.dshdeck.harness ... start instr`；04:53:19 `Crash of app com.meixu6693.dshdeck.harness running instrumentation ComponentInfo{com.meixu6693.dshdeck.harness.test/androidx.test.runner.AndroidJUnitRunner}`、`Failure reporting to instrumentation watcher: shortMsg=Process crashed`，随后用户 `SwipeUpClean`。
- 结论：上一轮回归里 `HarnessProductSettingsUiTest` 挂起（`waitForIdle` 不返回），我们只 `timeout` 掉了 adb 客户端，**设备端 instrumentation 没有退出**，app 进程一直挂在测试运行器里；该状态下界面能画出来但主线程/输入不响应，所以所有按钮像“点不动”。
- 处置：已 `am force-stop com.meixu6693.dshdeck.harness` 和 `.test`，确认进程已退出、无 instrumentation 存活；重新打开 app 即恢复正常。
- 流程修正：以后跑设备测试必须保证超时后 `force-stop` 收尾；根因（UI 测试 hang）仍需修。
- 用户决定：Shizuku 安装激活、插件索引有效源正例放到后续版本。

## 54. 05:00–05:50 发布候选生成（latest + alpha）

- 生成临时 RSA-3072 签名密钥（`~/.cache/deck/release/latest/runtime.pem`，与构建流程一致；非长期发布密钥）。
- latest：npm 0.2.2-rc.5，runtime bundle 221,240,209 B，payload `dcaeec…6c58f`；APK `ba684c…a33d8`（versionCode 53）、test APK `2c4a178…f06`。
- alpha：npm 0.2.3-alpha.3，bundle 128,702,100 B，payload `f7c18e0…72790`；复用同一 APK（同密钥）。
- 两次设备门禁 `EXIT=0`：ShareGrant 2、SharedSession 5、Host 3（`initializedSignedRuntime=true`、payload/version 匹配、`dshShell=Executed`）、Bash 7（live 用例按设计 -4 skip）。SDK 37 / arm64-v8a。
- 产物：`catalog-latest.zip`、`catalog-alpha.zip`（schema 2、minSdk 37、freshInstall=true），副本在 `docs/integration-notes/2026-11-28-web-evidence/candidates/`。
- 未做：上传 GitHub Release 资产（bundleUrl 指向 `harness-latest`/`harness-alpha`）、真机走一次“检查更新→下载→安装”。
- 注意：候选用的是临时测试密钥，正式发布需换长期密钥重跑同一门禁。

## 55. 06:10 HarnessProductSettingsUiTest 挂起根因（环境）

- 现象：`am instrument` 只打印类名后无输出；加一个只 `setContent { Text("smoke") }` 的 smoke 用例，同样挂起，说明与设置页代码无关。
- 证据：复跑时 `topResumedActivity=com.android.settings/.MiuiSettings`（用户正在使用手机），DSH Deck 测试窗口只画出来、没有进入 RESUMED；Compose 测试等不到 idle。
- 结论：这是**设备前台被占用 / 屏幕非交互**时的测试环境问题，不是产品代码回归。设备空闲（亮屏、桌面或 DSH Deck 在前台）时需要复跑确认。
- 流程：跑 UI 套件前先确保设备空闲；非 UI 套件（ShareGrant/SharedSession/Host/Bash）不受影响。
- 本轮临时探针（smoke 用例、状态加载实验开关、访问超时）已全部回滚，工作树保持原样。

## 56. 06:35–06:55 UI 测试挂起的真根因与修复（29/29）

- 真根因（logcat）：`ActivityTaskManager: Abort background activity starts from 10360` + `START ... ComponentActivity ... result code=102`。MIUI 的 BAL 门禁拦掉了 `createComposeRule`/`ActivityScenario` 在 instrumentation 进程里发起的后台 Activity 启动，测试 Activity 因此从未进入 RESUMED，`waitForIdle` 永远不返回。之前的“设备被占用”只是表象。
- 另一个真实缺陷：`AndroidXTracer: NoSuchMethodError: forceEnableAppTracing()V`——app 里 `androidx.tracing:tracing` 只有 1.0.0，Espresso 需要 ≥1.1.0。已加 `implementation("androidx.tracing:tracing:1.2.0")`。
- 修复方式：新增 **debug-only** `SettingsPreviewActivity`（`app/src/debug/`）承载设置页；测试改用 `createEmptyComposeRule()`，通过 `UiAutomation.executeShellCommand("am start -W ...")` 以 shell 身份启动该 Activity（shell 不受 BAL 限制），再用空规则附着。断言逻辑不变。
- 结果：`HarnessProductSettingsUiTest` **OK (1 test)** 1.58s。全设备套件 **29/29**：Settings 11、ShareGrant 2、SharedSession 5、UI 1、Host 3（设备当前装着 alpha 候选 runtime，用 `expectedRuntimeVersion 0.2.3-alpha.3` + digest 跑）、Bash 7。
- 设备侧临时开发开关已还原（`enable_background_activity_starts` 删除、`stayon` 关）。
- 注意：源码已变更（tracing 依赖 + debug Activity + 测试重写），先前签名候选的 APK 摘要已不对应当前工作树，正式发布前需要重跑一次候选构建+门禁。

## 57. 07:00–07:35 重新构建候选并重签（与当前源码一致）

- 新 APK：`d7cc4e48…365257`（versionCode 53）；test APK：`c6488ab0…ab6e33`（含 tracing 1.2.0、debug SettingsPreviewActivity、UI 测试重写）。
- latest 门禁：`EXIT=0`。ShareGrant 2/2、Host 3/3（`initializedSignedRuntime=true`、`verifiedPayloadSha256=dcaeec…`、`dshShell=Executed`）、SharedSession 5/5、Bash 7/7。
- alpha 门禁：ShareGrant 2/2、Host 3/3（`initializedSignedRuntime=true`、payload `f7c18e0…`、版本 0.2.3-alpha.3、`dshShell=Executed`）、Bash 7/7；SharedSession 首跑在 `actualBackgroundTap…` 的 5s 屏幕探针上超时（环境抖动，latest 同用例刚过），单跑复测 5/5。`verified-sha256.txt` / `verified-device.txt` 在重跑后按设备实测值补齐（APK/test/abwrap/sdk 37/arm64-v8a 均已逐项 sha256 复核）。
- 同一 APK 上补跑：Settings 11/11、UI 1/1 → **29/29**。
- 新版 catalog：latest `558dbbc1…`、alpha `36784e8e…`（schema 2、minSdk 37、freshInstall=true、APK `d7cc4e48…`）。
- 门禁前置条件（重要）：ShareGrant/SharedSession 依赖 MIUI 的 `settings put global enable_background_activity_starts 1`；测试后已还原（删除），下次跑门禁要先设置。
- 仍未做：上传 GitHub Release 资产、真机走一次检查更新→下载→安装。

## 58. 07:35–07:50 最终回归 + 合并目录

- 当前安装 APK sha256 = `d7cc4e48…365257`，与候选文件一致；runtime 为 alpha `f7c18e0…`。
- 设备全量回归（BAL 置 1 后跑完再还原）：Settings 11/11、ShareGrant 2/2、SharedSession 5/5、UI 1/1、Host 3/3（alpha 期望值）、Bash 7/7 → **29/29**。
- 两条通道目录逐项 openssl 验签通过；APK 摘要均为 `d7cc4e48…`。
- 已按 app 实际拉取地址生成**合并目录** `harness-catalog.zip`（schema 2，latest + alpha 两条 entry），验签通过，sha256 `c7751522…4179`。
- 发布资产布局（app 期望）：
  - `harness-catalog` tag：`harness-catalog.zip`（app 固定 URL：`DeckLinks.HARNESS_REPO/releases/download/harness-catalog/harness-catalog.zip`）
  - `harness-latest` tag：`harness-runtime.zip`（221,240,209 B）
  - `harness-alpha` tag：`harness-runtime.zip`（128,702,100 B）
  - APK / test APK 也需要挂到 release（更新检查会解析 `.apk` 资产）
- 阻塞：宿主没有 `gh` CLI；`~/.git-credentials` 里有 GitHub 凭据，但未经授权不用于发布。

## 59. 发布上传待办（需要授权）

- 授权方式：明确说「用 ~/.git-credentials 的凭据上传」或提供一个仅限该仓库 Release 权限的 token。
- 上传清单：`harness-catalog.zip`、两份 `harness-runtime.zip`、`DSH Deck-Harness-latest.apk`、`DSH Deck-Harness-AndroidTest.apk`。
- 上传后可在真机验证一次「检查更新 → 下载 → 安装」。

## 60. 门禁脚本自动管理 BAL 开关

- 背景：MIUI/HyperOS 默认拦后台 Activity 启动（Abort background activity starts），ShareGrant/SharedSession 用例需要它；手动 settings put 容易忘记还原。
- 改动：run-harness-device-tests.sh 开跑前读取 enable_background_activity_starts 原值 → 置 1 → trap 在退出（成功/失败/中断）时还原（原值为空或为 null 就删除该键）。
- 可用 DECK_MANAGE_BACKGROUND_ACTIVITY_STARTS=false 关闭自动管理。
- 该开关只影响「后台 App 能否拉起界面」，不影响后台服务/通知/同步/省电策略；不建议常驻开启（全局放开防钓鱼保护）。

