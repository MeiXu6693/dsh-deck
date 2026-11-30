# DSH Web 会话交接 — 2026-11-28（暂停，转新会话 OPS 模式继承）

> 18:30 续会话进展：[2026-11-28-dsh-web-progress-2.md](2026-11-28-dsh-web-progress-2.md)｜逐项台账：[2026-11-28-dsh-web-acceptance.md](2026-11-28-dsh-web-acceptance.md)。

本会话在用户要求下暂停。所有任务、在途改动、验收要求由新会话继承；新会话按用户要求使用 **OPS 模式**。
本文件是给新会话的第一手交接，优先于本会话的口头摘要。不要提交、推送、发布、清空设备数据或重置签名。

## 1. 基线

| 项 | 值 |
|---|---|
| 工作区 | `/home/meixu/workspace/DSH Deck`（大写 DSH Deck），宿主与 DSH 容器共享同一工作树 |
| 分支 | `integration/harness`，HEAD `bf99819e` |
| 工作树 | 大量未提交改动（本会话开始时 130 项，暂停时 138 项）；全部保留，禁止 `git reset/clean/checkout --` |
| 设备 | Redmi `24122RKC7C`，Android 17 / SDK 37 / HyperOS OS4.0.3.0，序列以 `adb devices` 为准（历史 `192.168.43.83:42305`） |
| 已安装包 | `com.meixu6693.dshdeck.harness`，versionCode 53 / 0.1.52，安装时间 2026-11-28 16:11，数据保留 |
| 设备上 APK | 仍是旧候选，SHA-256 `fb22e1a9a9a3fd9ef409283497deb8d15ee22394a498f0421b9cee7f27fc909c`（本会话未成功产出新包） |
| APK 签名 | `0B:EB:AE:9A:C5:A0:D4:3A:E5:D8:42:CA:9E:02:9E:8A:4D:33:19:6F:15:D2:96:2C:37:B1:53:FB:4E:67:A2:42`；密钥 `/home/meixu/.local/share/deck/build-signing/debug.keystore`（不是 `~/.android/debug.keystore`） |
| Harness 运行时 | 设备已安装 `0.2.2-rc.5`，签名公钥 `tools/device-probes/harness-runtime-public.der`（SHA-256 `6ad0f064…`），payload `no_backup/harness/6720bd69…/` |
| 旧任务终稿 | 宿主 `/tmp/deck-plan-dsh-handoff.bY09wd/run.log` 与同目录 `task.txt`；`docs/integration-notes/2026-11-28-dsh-handoff.md`、`2026-11-28-android-bash.md` |

## 2. 必须继承的任务（用户原要求）

1. **设置视觉与信息架构**（最新版，取代六分类首页）：
   - 手机系统设置式分组列表：同类行紧挨、同组轻分隔、组间明显而紧凑留白；内容区**不渲染分组标题**（不许“常用/对话显示/应用偏好”），页头只留页名+返回；避免重复标题、装饰说明、整类折叠。
   - 首页自上而下五组（组名不渲染）：
     1) 默认模型、服务商与账号；
     2) 手机控制；
     3) 默认权限、工作区与技能、插件与工具；
     4) 工作步骤展示、偏好；
     5) 更新与诊断。
   - 默认模型、默认权限、工作步骤展示三项在首页直接可改；其余普通设置从聊天“设置”再点入即见；点行直接操作/进编辑器；一个设置只有一个编辑位置；手机控制与偏好共用同一个通知编辑页。
   - 低频显示细项放“更多显示选项”；手动导入/回滚只进“运行时维护”；首页和二级页不得隐藏普通设置。
   - 搜索覆盖名称/别名/分组，结果标分类，点选直达编辑器或定位行；搜索不触发执行；系统返回/顶栏返回逐级恢复页面、搜索词、滚动与展开状态。
   - 设置行、搜索、`deck_settings` MCP 同源（稳定 ID），凭据/私有连接信息只显示状态；每次写入在发起会话确认，拒绝/取消/超时/并发冲突均不写或重新确认。
2. **逐项验收台账**：每个可见设置单独一行记录：ID、用户路径、可用前提、操作前状态、操作后实际状态、重开后结果、搜索与返回结果、MCP 结果、证据、结论；不得按页合并或声称未实测通过。范围含模型与账号、显示、权限、插件与索引、MCP、Skills、定时任务、网页搜索、终端、Agent 循环、子智能体、会话日志。
3. **模型**：默认模型编辑器内选模型+推理强度（只显示当前模型实际声明的档位）；服务商目录完全来自手机实际 DSH 可配置目录与已注册路由，按 route ID 去重，只展示 Android 能认证/调用的；添加、编辑、测试成功/失败、无账号首次配置、升级后路由暂不可用；原版 DSH Deck 保持原生预设。
4. **手机控制**：无障碍、手机助手连接、Shizuku/无线调试、通知与提醒、HyperOS“弹出窗口”与“后台弹出界面”分列、应用授权、常亮、静音；状态区分已授权/未授权/需去系统检查；返回主动刷新；无法可靠读取不猜。接管只从悬浮窗进；设置/搜索/MCP 移除重复接管入口与重复审批入口。
5. **权限/工作区/Skills**：默认“仅可查看/工作区内修改”影响新会话；聊天输入框旁会话级权限只影响当前会话；真实 DSH 文件与 Bash 行为验证；“完全权限/自动审查”在适用入口显示不可用原因（本 Android 版无无沙箱模式）；全局 Skills、项目页项目级 Skills、存储用量、备份恢复。
6. **插件与工具**：官方插件目录、随运行时插件启用/停用、按需安装、更新、卸载、待生效与实际状态；插件索引来源、切换、添加 URL、浏览、索引安装；按包名添加；安装失败/兼容性/重启读回；原生界面逐次确认，MCP 只读；MCP 连接、Bash 实际超时/输出上限/隔离、运行时支持的网页搜索与低频调参。
7. **偏好**：工作步骤四档（简洁/标准/详细/完全展开，默认标准）在真实多工具调用对话上逐档验收；性能与用量基于实际数据；语言、外观、强调色、通知、定时任务免打扰、后台常驻、会话日志（运行时提供时）；高级只放自动收起与收起后回复。
8. **更新与诊断**：应用更新、Harness 更新、更新通道、宿主诊断、运行时维护（手动导入/回滚）；覆盖获取失败、当前版本、待生效、重开读回。
9. **公共验收**：深浅色、大字号、五组排序/留白、三个高频项直达、普通设置两次点击、搜索不执行、高级正确展开、返回栈、单一定义增删改移后页面/搜索/MCP 同步、MCP 写入确认全路径与脱敏。
10. **Bash/真机门禁**：真实 DSH Bash 首次调用（PRoot spawn 阻塞）、冷启动定时任务、项目 Skill 相对路径与脚本、只读/工作区写/项目外/凭据隔离/断网/超时/取消；可复现 `libabwrap.so`；复跑旧 11/2/5/1 项测试与 4 项隔离探针；HyperOS 阻塞 Compose instrumentation 的问题用可确认前台路径或如实报告；latest 与 alpha 分别留候选、摘要、逐项证据与发布资格；未全过保持不可发布。

## 3. 本会话已落的代码（未提交）

### 设置目录/页面（Lead 改）
- `app/src/main/java/com/meixu6693/dshdeck/harness/HarnessSettingCatalog.kt`（重写）
  - 六组枚举保留；`NativeSetting` 新增 `PluginIndex/Mcp/Usage/WebSearch/Tuning/SessionLog/Maintenance`，移除 `Approvals`；
  - 新增 `SettingEditor { ModelDefault, PermissionDefault, WorkSteps }`、`SettingAction { TestConnection, OpenAccessibility, OpenPhoneSetup, OpenShizuku, OpenVendorPopup, OpenVendorBackgroundPopup }`、`section`、`editor`、`action`；
  - 新目录：`model.current/model.accounts/model.test`；手机 9 项（accessibility/assistant/shizuku/notifications/popup/background_popup/apps/keep_awake/mute）；工作区 4 项；工具 6 项（plugins/plugin_index/mcp/bash/web_search/tuning）；偏好 10 项（steps/usage/language/appearance/accent/notifications/dnd/resident/session_log/steps_auto_collapse/steps_collapse_reply）；更新 5 项（app/harness/channel/diagnostics/maintenance）；
  - 删除 `phone.background_screen`、`phone.takeover`、`phone.permissions`、`tools.approval`、`model.provider`；ID `model.credentials` 改为 `model.accounts`（测试已同步）；
  - `home` 五组顺序：`[model.current, model.accounts] / [Phone] / [workspace.files, Workspace, Tools] / [preferences.steps, Preferences] / [Updates]`。
- `app/src/main/java/com/meixu6693/dshdeck/harness/HarnessProductSettings.kt`（重写）
  - 首页五组、无组标题；二级页按 `section` 分卡；高级只用一个“更多显示选项”行展开；搜索直达编辑器/定位；`BackHandler` + 返回优先 choice→editor→destination→group→query；`scrolls` 按页保存滚动；
  - 编辑器/动作/原生页分发；`BashDetailPage` 显示 60 s 超时、64 KB/流保留、abwrap+libdeckrun/断网/清凭据；`DiagnosticsPage`；`PluginsPage` 在无 registry 时显示只读状态。
  - 新增参数 `usage: UsageLedger?`、`mcpStore: McpServerStore?`（MainActivity 已传 `app.usage`、`app.mcpServers`）。
- `app/src/main/java/com/meixu6693/dshdeck/harness/HarnessSettingsEditors.kt`（新增）：默认模型编辑器（配置单选 + 推理强度档位 + 默认项）、默认权限编辑器（两可用+两不可用原因）、工作步骤四档、通用选择页。
- `app/src/main/java/com/meixu6693/dshdeck/settings/ReasoningLevels.kt`（新增）：`ProviderStore.mainReasoningLevels()/mainReasoningEffort()`。
- `app/src/main/res/values/strings_harness_settings.xml`、`values-zh/...`：新增约 70 条设置文案（英文与中文）；其余语言回退英文。
- `app/src/main/java/com/meixu6693/dshdeck/harness/HarnessSettingsMcp.kt`：`describe()` 增加 `open_editor/perform_action`；`nativeEntry()` 覆盖 editor/action；目录同源逻辑未变。

### 工作步骤显示
- `app/src/main/java/com/meixu6693/dshdeck/settings/FeatureFlags.kt`：新增 `WorkStepsLevel`（Concise/Standard/Detailed/Full）与 `workStepsLevel()/setWorkStepsLevel()`、`workStepsAutoCollapse()`（默认 **false**）、`workStepsCollapsedReply()`（默认 true）。
- `app/src/main/java/com/meixu6693/dshdeck/chat/ui/ChatTurn.kt`：完成态在回答下方渲染 `CompletedStepLine`；`StepLine` 按档位决定可见步数（简洁 1、标准 5、详细/完全全部）和是否自动展开动作（完全展开）；`CompletedStepLine` 当前仅当“自动收起”开启时收成一行，Standard 且未开自动收起时会把全部步骤内联（**尚未最终定稿**，见待办）。
- 新增字符串 `hsettings_steps_summary`。

### 构建工具
- `tools/harness/build-android-candidate.sh`（新增）：固定 `JAVA_HOME=17`、`ANDROID_HOME=/opt/android-sdk`、`GRADLE_USER_HOME=~/.cache/deck/gradle`、签名 init、运行时公钥 base64；`TASKS` 可指定任务。

### 测试改动
- `app/src/androidTest/.../HarnessSettingsDeviceTest.kt`：必需 ID 改为新目录；`updates.channel` 断言改为普通行；`preferences.resident`；`model.accounts`；移除 `tools.approval`/`model.provider`。
- `app/src/androidTest/.../HarnessProductSettingsUiTest.kt`：改为“搜索 channel → 进入 Updates 分类 → 行可见”，不再断言高级展开。

## 4. 在途队友产出（未完成，文件已在工作树）

### bash-proot
- 已重写 `deck-android-bash.mjs`：**不再 `ctx.subprocess.spawn`**，在 DSH node 进程内 `net.connect` `/opt/deck-config/sandbox.sock`，自实现 I/C→R/O/D/X/F 帧、stdin、输出 tail、虚拟 ExecutionHandle（result/readOutput/observed/kill/done），保留 danger-full-access 失败关闭与沙箱分类；
- `deck-android-subprocess.mjs` 抽出 `DeckSandboxChannel`（in-process 与 CLI 两种模式）；`deck-android-sandbox.mjs` confine 结果新增 `deck:{socketPath,request}`；
- 宿主侧自测：channel 13/13、executor 29/29（正常/denial/timeout/cancel/F 帧 fail-closed/增量输出/后台/danger-full-access/缺 policy/准备超时）；
- `libabwrap.so` 可复现：根因是 NDK Release DWARF 嵌入源码/构建目录；`tools/device-probes/abwrap/build-arm64.sh` 用两个 `-ffile-prefix-map` 固定 canonical 路径，任意目录可复现 `74bb02324918525baa0cfa537025370761f7b6736b29228a46b4c45c227bec18`；新增 `verify-reproducible.sh`/README；尚未在设备上跑新 Bash 测试（构建被阻塞）。
- 写入白名单仅 Bash/沙箱相关文件；未改设置页。

### dsh-api
- 实测（rc.5，证据在其设备 `files/oob/config/diag.json`）：
  - SDK profile 有 `profileContext`，`pluginManager` 原生加载，`listPlugins()` 123 条、`listBundles()` 24 条；
  - `settings` 可写，命名空间含 `agent-default-model / llm-pi-ai / llm-deepseek / permission / session-log-deepseek / agent-loop / subagent …`；
  - `llm.listProviders()` = deepseek-official/deepseek-account/opencode-go；干净引导默认模型 `deepseek-official/deepseek-flash`，生产传 `OPENCODE_API_KEY` 后 opencode-go 注册；
  - `pluginMarket` 需在 `deck-sdk.yml` insert 一行 `id: plugin-market, name: '@deepseek-ai/dsh-plugin-market'`；插入后 listIndexes/setIndexes/search/readEntryDetail 可调用；当前 indexes=[]，rc.5 不内置索引源；
  - **pnpm 不存在**（`spawnSync pnpm` → ENOENT）；rootfs 有 npm 11.6.4/node v24.22.3。安装/卸载/更新会以 `package_manager_unavailable` 失败，必须如实返回；
  - 启停/需要重启：`setPluginEnabled/setBundleEnabled` 返回 `ChangeResult{changed,application:'applied'|'restart-required',...}`，可读回；
  - `configEditor.edit` 拒绝被 `--patch` overlay 覆盖的条目；计划把 opencode-go provider 从 `deck-sdk.yml` 移到 profile 用户层首次 seed（带 seeded 标记），否则 provider/add、切换默认模型写不动；`agent-default-model`、`sandbox-policy` 不在 overlay。
- 已加 `deck-host-control.mjs` 新 op 与 `HarnessHostControl.kt`（`File` import 已补），并新建（未完成/未编译验证）：`HarnessProviderCatalog.kt`、`HarnessPluginCatalog.kt`、`HarnessManagedProvidersScreen.kt`、`HarnessManagedPluginsScreen.kt`。
- 契约（新会话接手必须按此接线）：
  - `settings/catalog`、`settings/default-sandbox-mode`、`session/sandbox-mode`（get/set，拒绝 danger-full-access）、`provider/catalog|test|set-default|add`、`plugin/list|set-enabled|install|remove|update|versions`、`index/list|set|search|install`、`diagnostics/services`。
  - 响应 `{result:…}` / 失败 `{error:{code,message,hint?}}`；secret 只回 `secret:true,set:bool`，不返回值。
  - `provider/catalog` 路由字段含 `id/name/settingsNs/settingsPath/active/configured/removable/declared/auth{kind,credentialRef,oauth,credential{configured,source,writable}}/baseURL/models/reasoningEfforts/error`，排除 `nativeAuth.oauth===true` 且无 API key 途径的 route。
  - `plugin/list`：`plugins[{entryId,moduleName,enabled,phase,readOnlyReason,patchId}]`、`bundles[{name,version,official,availability,enabled,installed,removable,optional,update,readOnlyReason}]`、`counts`。
  - `index/list`：`indexes[{url,title,pluginCount,error,source}]`、`shipped`、`noteCode`（无内置索引时 `no_shipped_index`）。
  - 插件/索引 UI 自包含、系统设置式分组、无分组标题；不得改 `HarnessProductSettings.kt`/`HarnessSettingCatalog.kt`/strings/MainActivity（Lead 接线）。
- 待办：把新列接入设置目录（`tools.plugins`→`PluginManagementScreen`、`tools.plugin_index`→索引页、`model.accounts`→provider 管理页）；给会话级权限 chip 提供 `session/sandbox-mode` 调用；迁移 provider seed。

## 5. 构建/设备命令

```
# 宿主构建（必须 flock 串行）
ssh -i /home/meixu/.ssh/id_ed25519 meixu@172.18.0.1 \
 'cd /home/meixu/workspace/DSH Deck && flock /tmp/deck-build.lock env TASKS=":app:assembleDebug :app:assembleDebugAndroidTest" bash tools/harness/build-android-candidate.sh --offline --console=plain'

# 设备（先 am start 让应用前台；HyperOS 需要）
adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <serial> install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s <serial> shell am start -W -n com.meixu6693.dshdeck.harness/com.meixu6693.dshdeck.ui.MainActivity
adb -s <serial> shell am instrument -w -r -e class com.meixu6693.dshdeck.harness.HarnessSettingsDeviceTest \
  com.meixu6693.dshdeck.harness.test/androidx.test.runner.AndroidJUnitRunner
# 设备安装/仪器测试用 flock /tmp/deck-device.lock 串行
```

## 6. 当前构建状态（暂停时）

- 最近一次 `:app:compileDebugKotlin` 失败于：
  1. `ChatTurn.kt:401/427`：`LocalContext.current` 放在 `remember {}` 内 → **已修**（`val context = LocalContext.current; val flags = remember(context) { ... }`）；
  2. `HarnessHostControl.kt`：`File` import 缺失、`path.path` → dsh-api 已声明修复（`import java.io.File`、path 为 File）。
- **尚未重新编译验证**；`app-debug.apk` 仍是 16:08 的旧包（`fb22…`），设备未升级。
- 下一步第一条命令：重跑 `:app:compileDebugKotlin`，按报错清尾。

### 暂停后补充（17:42 incremental 编译，bash-proot 汇报）

`ChatTurn.kt` 已通过；当前阻塞转为 dsh-api 的三个文件，接手后先修这些：

```
HarnessPluginCatalog.kt:129:54 Unresolved reference 'contentOrNull'
HarnessProviderCatalog.kt:114:23 Function invocation 'primitive(...)' expected
HarnessSettingsMcp.kt:57:34 / 67:89 Overload resolution ambiguity:
  fun JsonObject.string(key: String): String?
  fun JsonElement.string(key: String): String?
  fun JsonObject.string(key: String): String?
HarnessSettingsMcp.kt:198:9 Conflicting overloads fun JsonObject.string(key: String): String?
```

判断：`string(key)` 扩展重复定义 + 缺 `kotlinx.serialization.json.contentOrNull` import。修完这三个文件后再全量 assemble。

**17:45 再编译仍失败（25s），bash-proot 给出精确根因，接手按此一次修完：**
1. `HarnessProviderCatalog.kt:184` 新增 `internal fun JsonObject.string(key: String)`，与 `HarnessSettingsMcp.kt:198` 的 `private fun JsonObject.string(key: String)` 同包同签名 → `HarnessSettingsMcp.kt:57/67` Overload ambiguity + `:198` Conflicting overloads。修法：删除 `HarnessSettingsMcp.kt:198-199` 的私有重复定义（直接复用 internal 版），或改名。
2. `HarnessPluginCatalog.kt:129` 使用 `contentOrNull` 未 import；文件头加 `import kotlinx.serialization.json.contentOrNull`。
3. `HarnessProviderCatalog.kt:114` `Function invocation 'primitive(...)' expected`：把属性当函数调用；检查 `x.primitive(...)` 调用点（`JsonPrimitive` 是类，通常应为 `x as? JsonPrimitive` 或 `x.jsonPrimitive`）。

bash-proot 的设备验收脚本已备：宿主 `/tmp/deck-bash-verify/run.sh`（内部 `flock /tmp/deck-device.lock`；apksigner 比对已装/新 app/新 test 三签名，`install -r` 后回读 digest，保留 provider/update-channel/runtime 证据，跑 Bash 6 项 + live 模型 + Host cold schedule，采集 logcat 与残留进程）。其超时用例已强化：命令先写 `timeout-started.txt` 再 `sleep 12`，超时 4000ms，断言“标记存在且 leak 不存在”，避免 capability probe 吃掉时间造成假通过。安装前它会再要设备锁窗口。

## 7. 待办（按优先级）

1. **编译通过**：先 `:app:compileDebugKotlin`；修剩余错误（注意 dsh-api 新文件可能仍有编译问题；不要动他们的白名单外文件）。
2. **设置视觉验收**：构建安装新候选，`adb screencap` 检查首页五组、二级页分组、无“常用”标题、组间留白、深浅色/大字号；手工走默认模型/默认权限/工作步骤三个首页直达。
3. **工作步骤定稿**：当前 `CompletedStepLine` 只在 `workStepsAutoCollapse` 时折叠；Standard 默认会把全部完成步骤内联。建议：Standard 默认一行摘要（点开展开全部），Detailed 内联全部，Full 自动展开动作；Concise 不显示；自动收起开启时任何档位都折叠。完成后在真实多工具对话逐档验收。
4. **会话级权限 chip**：接 `session/sandbox-mode`；composer 上方显示当前会话模式，选择只改本会话；默认权限编辑器经 `settings/default-sandbox-mode` 改部署默认并读回；`完全权限/自动审查`禁用原因。
5. **接入 dsh-api 新列**：替换 `RuntimePlaceholder` 的 plugin/index/mcp/websearch/sessionlog/tuning/usage 页；`model.accounts` 打开 provider 管理；删除占位文案前必须确认运行时真实可用性。
6. **逐项验收台账**：按第 2 节要求建表并逐项实测；未实测项标阻塞，不得写成通过。
7. **旧测试**：11/2/5/1 项 + 4 项 abwrap 探针 + Bash/冷启动/项目 Skill；设备单占、flock 串行。
8. **定义增删改移实验**：隔离候选验证页面/搜索/MCP 同步、ID/原值保留。
9. **latest/alpha 门禁**：分别构建、签名、记录 APK/AndroidTest/运行时 payload/abwrap 摘要与实测；门禁未过保持不可发布。
10. **最终报告**：改动、逐项实测、未通过项、证据位置；新旧任务可追踪。

## 8. 证据与约束

- 旧证据：宿主 `/tmp/deck-plan-dsh-handoff.bY09wd/run.log`（末段终稿）、`task.txt`；`docs/integration-notes/2026-11-28-dsh-handoff.md`、`2026-11-28-android-bash.md`。
- 本轮证据：`docs/integration-notes/` 可续写；设备截图、logcat、测试日志、APK/运行时摘要要落盘并给路径。
- 禁止：`git commit/push/reset/clean`、发布、卸载/清数据、输出或存档任何真实凭据/私有连接值；签名不符只报告不安装。
- 用户明确要求：**新会话使用 OPS 模式**；所有任务由新会话继承。
