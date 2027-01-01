---
name: deck-dsh-upgrade
description: 核对 Deck 对 DeepSeek Harness 上游新版本的适配。用于 DSH 通道升级、回退失败、Android Use 或自动电脑操作设置报错、组合包与补丁声明审查。也适用于用户已自行更新 DSH 的现场排查。
---

# Deck 上游升级检查

先确认 Deck、dsh-deck-bridge 和 dsh-cua-android 的项目根、指令、基线、未提交改动和交付范围。查阅 Deck 的 docs/dev/android-use-compatibility.md、development-status.md 与 user-acceptance.md。仅适配插件时无需重编 APK。涉及 App 联调时按[开发包交付](../deck-android-dev/SKILL.md)构建、签名和安装。功能验收由用户执行。技能本身不授权操作设备、发布或修改配置。

## 先分清实际生效的组件

- 查询 npm 的 latest、next、alpha 标签，记下检查时间、目标精确版本和摘要。不能根据通道名称判断新旧。核对手机包名、APK 版本、已选 DSH、运行中的 Web、profile 实际选择的组合包、插件来源、启用状态与 Android 提供方版本。注意测试包可能固定了通道或使用未发布的种子。
- 分清从旧版升级、用户已经自行升级、同版本换锁和回退。记录失败阶段，包括仓库查询、候选准备、激活前检查和启动复核。用户授权诊断时只读取相关应用日志和错误文本，避免记录会话、凭据或整个配置。不得以清数据、改授权、自动重装插件来掩盖问题。
- 设置中多个“重试”先看同一进程的 deck-cua-compat、deckPhoneBridge、dsh-cua-android 及 cuaEnabled。预加载未通过会导致通道未发布，提供方等待注入，系统权限、偏好和已保存授权可能一起失败。不要据此要求用户重新授予 Android 权限。
- 回退时分别检查当前 profile、旧运行时隐藏种子和候选种子。对照真实 npm 归档，核对组合包、子插件、清单和补丁来源。旧归档可能没有新增文件。临时覆盖应区分首次创建和摘要已知的旧文件替换，保留用户独立安装、停用和卸载状态。候选准备不得写入活动 profile。

## 评估上游差异

查看[WebView 回归](../../../docs/dev/upstreams.md#webview-回归)中与目标 DSH 版本和依赖锁对应的报告。区分原生对照也失败、旧内核单独失败和未完成检查。报告缺失时列为待验收。网页回归不代替下列组合包与设备检查。

在技能目录使用 Python 3.9+ 运行以下只读资料收集命令。参数用实际版本和提供方清单路径替换。

    python3 scripts/review.py VERSION /path/to/dsh-cua-android/lib/deck-compat.json --patch external

分别收集基线和候选。脚本按精确版本读取 npm 元数据，核对归档 SHA-512，在内存中计算已审查文件和补丁摘要，不执行下载代码、不更改清单。默认各包同版本。遇到拆包、缺文件、独立版本或非唯一替换时，回到实际锁与发布物逐项审阅。输出只能作为审查材料。

- 追踪 DSH CLI、Web、base、配置编辑器和插件的真实解析目录。共享启动状态与服务注册表必须同实例，普通工具库可独立升级。检查 Node 引擎、原生库、模块导出、peer 范围对预发布版本的处理。换 CLI 不沿用旧依赖树，同版本换锁需要重新准备。
- 对照 CUA 宿主与客户端、客户端资源读取和缓存刷新、补丁输入输出、导出和权限协议。审阅 installCua、createChannel、能力集合、窗口身份、截图和树引用、坐标单位、鼠标位移与系统输入默认值。上游已换算坐标时禁止二次换算，未支持的输入不能降级为点击。
- 对比实际 npm 包的 `dsh-cua/assets/computer-use.md`、`installCua` 和 `getGuidance`。官方技能、工具声明与审批随 DSH，禁止复制到 Deck 后长期维护。上面的摘要未覆盖技能正文与全部终端模块。额外核对 `system-prompt/assemble`、当步工具声明、`terminal_open` 和 Android 后端注册是否仍适用。若接口改变，优先修正 Android Use 的状态提示与 Android CUA 的方法说明。
- 交给用户验收时区分手机界面、手机命令和主机命令。关闭持久终端应保留已授权的界面能力，只有任务确需手机命令时才提示所缺条件。手机连接来源不写入 Agent 提示。读取已有能力不申请权限，沿用 DSH 审批，不能改走其他通道绕过拒绝。
- 检查设置页「打开配置文件」的实际按钮。核对 ui-settings-general 的 settings.action 注册 ID（open-document）和 slots 同 ID 优先级。仅在 DeckSettingsDocumentBridge 可用时由 Bridge 接管。用户从标题栏进入，核对只有一个入口、能读取、编辑、保存和重新打开。直接调用弹窗方法无法验证入口。
- 核对 pluginManager 的列表、更新、注册来源和回执，检查官方 ui-cua 详情页是否仍提供 plugins.detail.section，Android 权限区只在该页直接显示手机控制、Shizuku 和无线调试，Deck 设置不重复展示连接分组，不接入上游实时预览或虚拟指针动画。Deck 原生副屏小窗独立显示，任务结束默认收起。检查 Bridge 设置、分享草稿、会话编辑器和 Touch。管理器若直接写活动 profile，不做伪联合激活。用户自行升级后仍需启动复核。
- 区分精确声明、允许下载核对和等待适配。只有组合包显式声明范围、唯一基线、关键文件和所需能力均匹配才可复用补丁。拒绝仅按 semver、补丁命中次数或安装成功放行。检查实际发布包中包含清单和全部子插件。正式交付先发布提供方，再固定组合包。App 首装按 APK 通道解析组合包，插件单独发版无需改 APK。正式发布需明确授权。

交接时列出证据、推断、待验收项和恢复路径。用户验收涵盖已升级后冷启动、设置各分区、欢迎确认、单项升级、回退、停用后升级、候选不匹配时保留原环境、同应用跳转及一次授权的无敏感操作。不能从设置页可见推断控制授权或功能已通过。
