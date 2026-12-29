# Development Status

这里说明能力边界和验收条件。版本变动见[更新记录](../../CHANGELOG.md)，已发布产物见 [Releases](https://github.com/MeiXu6693/dsh-deck/releases)。设备上的实际组合以已安装的运行环境、插件来源和启用状态为准。操作步骤见[用户验收清单](user-acceptance.md)。

## 远程连接

[远程运行位置](remote-connection.md)支持 DSH 官方 HTTPS 直连和 DS Harness Remote。两者都打开主机的完整 DSH Web，与本地共用 WebView 基础设置、手势、附件选择器和 Deck 设置。官方连接可直接登录或经站点前置认证回跳，主机及终止 HTTPS 的代理可读内容。Remote 网页由上游 Worker 分段加密转发，主机和 Worker 可读内容。没有明文 LAN 降级。

| 功能 | 已实现 | 待验证 |
| --- | --- | --- |
| 首次进入 | 从原通道页进入远程，登录后可设置手机助手或跳过。主机列表支持返回和无主机时跳过 | 干净安装下走完配对、跳过、首次切回本地下载 |
| 位置与重连 | 通知和设置共用主机面板，打开时自动探测主机，可改名、重置信任或移除扫码主机。选定后持续重试暂时掉线，手动断开取消自动连接。冷启动提示风险后可取消 | 真机断网、网页单独掉线和后台回收后恢复同一会话，核对手机通道没有重复执行操作 |
| Android Use | 按主机实际提供的手机流和插件授权启用。手机通道跟随会话，应用选择由 DSH 管理。官方连接可发起安装，Remote 缺插件时提示主机安装 | 主副屏实际操作、人工接管、授权撤销和已授权终端的读写 |
| 文件与手势 | 系统选择上传文件，支持同源文件和图片保存。手势沿用本地容器 | 双向内容核对、取消、切主机和断网中断，复测横向滚动与返回冲突 |

上游发布版本号不作为远程网页的上线条件。缺少手机流时仍可聊天。支持范围和测试步骤见[远程验收](user-acceptance.md#远程连接)。

## 本地启动

等待 Web 地址和 HTTP 首次响应共 45 秒后仅提示用时较长，就绪时自动进入。用户可以手动选择默认配置。Web 配置加载失败或进程刚启动就退出时，用独立的默认 Web 配置重试一次。原插件和配置保留，在 DSH 设置中修复。全局补丁非空时单独使用救援目录。远程断线只触发重连。

## 手机目录与反馈

Deck Dev.27 和 Android Use 0.6.14-dev.15 共同提供 DSH 弹窗。只更新一端时，旧插件或旧宿主仍可使用原目录入口。

- **手机目录** 在「手机操控」中编辑目录、简介、读取和写入权限。复用设备的现有授权与挂载。变更本地挂载会重启本地宿主。远程打开同一弹窗，目录不会自动挂到远端。
- **问题反馈** 在「诊断与关于」发送文字、可选的单份原始会话日志和独立选择的附件。提交前显示发送范围。可选附带配置摘要，界面只显示附加状态。提交成功后返回编号，保存 30 天。部分网络无法直连 workers.dev，提交失败时可换网络重试。

## 运行环境升级

- [安装与插件登记](architecture.md#把可变状态交给它的所有者)遵循不同的更新通道。Deck 在更新前、候选安装和 Web 启动时进行[兼容检查](android-use-compatibility.md)。只有声明允许且关键文件一致时才能复用适配。不能仅凭版本号推断兼容，未声明的鼠标相对位移不转成触摸操作。
- 本地 DSH 更新窗口检查运行时、Android Use 和 APK。远程检查当前主机的 Android Use 与手机 APK。用户可逐项更新或点「一键更新」。上游 pluginManager 直接更新活动 profile，各项有独立执行结果，无法作为整体回滚。自动搜索旧版配对、活动任务排空和迁移回退尚未实现。
- 上游插件页和外部修改不经过 Deck 的更新前检查。启动时不兼容会关闭 Deck 手机控制通道，不保证上游已加载的所有扩展都能隔离。上游管理器仍会独立下载和安装，不能保证下载中断后自动恢复原插件。

## Android 终端

Web 的手机命令说明由 Android Use 通过 DSH 的技能目录提供。插件只在加载 `android-terminal` 正文时读取手机状态，不在每一步组装提示时查手机。界面操作继续使用上游的 `computer-use`。App 的终端模块只注册后端，SDK 和定时任务的授权不变。

DSH 的持久终端插件负责工具注册、Agent 归属和关闭清理。Deck 提供 `android` 后端，沿用上游终端面板在打开和写入前读取的会话沙箱策略。Android shell 在 Appine 之外运行，无法落实 DSH 的受限文件策略，因此仅支持 `danger-full-access`。策略变化后旧终端停止接受输入。

无线调试、Shizuku 和 Root 允许同时开启。优先复用当前可用助手，重新连接时优先考虑上次成功的可用通道。终端沿用助手实际身份，开启「优先使用 Root」时直接调用 su。终端可能修改工作区以外的数据，启用后无需逐次确认。用 Root 初始化助手仍要求 su 支持以 UID 2000 启动进程。当前支持行式 shell，起始目录为 `/`。尚未支持 PTY、全屏程序、侧栏接管和进程组信号。断开不能撤销已执行的命令，也不保证终止自行脱离的后台进程。见[用户验收清单](user-acceptance.md)。

## 当前实现

| 能力 | 已覆盖的行为 | 还需验证或补齐 |
| --- | --- | --- |
| 安装与升级 | 选择通道、校验下载、独立候选目录、验证成功后激活。安装失败保留原选择 | 在 arm64 设备上完成首次下载，验证断网、存储不足、切换通道、重启复用 |
| DSH Web | 使用官方 Web 配置和预设。宿主负责本地启动、页面授权和断线恢复 | 用设备检查 WebView 进程回收、前后台切换、端口变化和输入法 |
| Android Use | 通过 DSH Computer Use 选择应用，读取副屏窗口、元素和窗口截图，执行受限输入。支持将操作权交还给用户 | 在真机核对应用副本、对话框切换、受保护窗口、授权撤销、人工接管与恢复 |
| 文件 | [手机目录](#手机目录)直接操作原件。工作副本另行检查写回冲突 | 不同文档提供方的时间戳、链接、权限撤销和大文件行为需要设备验证 |
| 移动交互 | 触摸导航、分享入口、语音审阅和页面生命周期受各自的状态约束 | 需覆盖真机滑动冲突、键盘、语音取消与切后台、分享目标和重复提交 |
| 沙箱 | 使用 DSH 的文件工具和权限策略。工作区外的修改需要评估授权 | 运行环境缺少可用的命令沙箱时，受限命令会被拒绝。须在目标环境验证成功执行与拒绝两条路径 |

## Android Use 与设计目标的差距

按[设计原则](architecture.md)优先处理下列问题。表中的目标仍待用户验收。

| 优先顺序 | 当前限制 | 完成判据 |
| --- | --- | --- |
| 1. 同应用跳转 | 两次观察之间及同应用新窗口的截图可跟随当前窗口；读取中途切页会拒绝混合结果，旧树引用不会沿用到新页面。仍需在真机核对列表、详情、对话框及返回 | 列表、详情、对话框及返回能在同一授权下继续。只读恢复有界，旧坐标不会落到新页面 |
| 2. 局部变化 | 过期引用和单应用的屏幕错误只清除该应用的观察，其他已观察应用保留；列表项复用、消失或歧义仍由设备侧稳定身份拒绝误点 | 无关刷新保留其他可确认目标。列表项复用、消失或歧义时拒绝误点 |
| 3. 连续输入 | 显式 dispatched 后，同目标元素动作可连续发送；坐标、滚动和返回仍需重新观察，结果未知时不会重发或换通道重复输入 | 能确认焦点和有效目标时减少多余读取。结果未知时不会重发或换通道重复输入 |

用户按[验收清单](user-acceptance.md)判断可见行为。整树读取次数、回传量和耗时单独测量，界面流畅不能证明没有重读。

## 下一版待清理项

以下项目仍有测试或共享代码依赖，留待下一版处理。手机工具以 [HarnessPhoneTools.kt](../../core/src/main/kotlin/com/meixu6693/dshdeck/core/assembly/HarnessPhoneTools.kt) 和 [PhoneToolContractTest.kt](../../core/src/test/kotlin/com/meixu6693/dshdeck/core/cap/phone/grant/PhoneToolContractTest.kt) 为准。先迁移检查，再删除无调用的实现，最后清理提示资源。

- [ ] **旧工具目录**　[TaskTools.kt](../../core/src/main/kotlin/com/meixu6693/dshdeck/core/assembly/TaskTools.kt) 和 [PhoneGroup.kt](../../core/src/main/kotlin/com/meixu6693/dshdeck/core/cap/phone/PhoneGroup.kt) 仍为测试组装扩展目录。将旧沙箱、设备文件和手机操作检查逐项对照正式入口。保留仍有效的权限、只读和操作目标断言，删除只服务于下线工具的注册和实现。验收时核对 Web、定时任务与手机调用共用正式目录，受限任务不能额外获得工具。
- [ ] **原生视觉接口**　[VisionService.kt](../../core/src/main/kotlin/com/meixu6693/dshdeck/core/screen/vision/VisionService.kt) 和 [VisionTools.kt](../../core/src/main/kotlin/com/meixu6693/dshdeck/core/screen/uistate/tools/VisionTools.kt) 仍被[旧视觉测试](../../core/src/test/kotlin/com/meixu6693/dshdeck/core/tool/ToolDispatcherVisionTest.kt)引用。移除脚本模型、专用视觉工具和失效配置分支。保留 DSH 图片输入、控件树、OCR 和 Android Use 授权取图。验收时确认普通读屏不额外抓图，受保护窗口不返回画面。
- [ ] **历史画面回看**　[ViewPastScreens.kt](../../core/src/main/kotlin/com/meixu6693/dshdeck/core/general/ViewPastScreens.kt)、[ViewUserScreen.kt](../../core/src/main/kotlin/com/meixu6693/dshdeck/core/general/ViewUserScreen.kt) 与[回看测试](../../core/src/test/kotlin/com/meixu6693/dshdeck/core/tool/ToolDispatcherRecallTest.kt) 仍使用旧工具链。核对 [ScreenSession.kt](../../core/src/main/kotlin/com/meixu6693/dshdeck/core/screen/uistate/ScreenSession.kt) 中的缓存和编号，移除仅供回看的部分。保留用户主动发送的屏幕附件、调试记录和控件快照。验收时确认过期控件引用不能触发操作。
- [ ] **提示与文案**　[提示目录](../../core/src/main/resources/prompts/) 还包含扩展目录的工具说明、角色和反馈。按剩余调用核对动态错误码，删除孤立文件、旧模型分工注释和失效提示。同步[提示快照](../../core/src/test/resources/prompt-surface/)，用 [PromptLayoutTest.kt](../../core/src/test/kotlin/com/meixu6693/dshdeck/core/prompt/PromptLayoutTest.kt) 和 [ToolNamesInTextTest.kt](../../core/src/test/kotlin/com/meixu6693/dshdeck/core/prompt/ToolNamesInTextTest.kt) 核对说明与注册项一致，再检查 APK 资源清单。

## 当前限制

- Android Use 只承诺[提供方声明的操作](https://github.com/MeiXu6693/dsh-cua-android/blob/main/lib/cua/operations.js)。桌面系统级输入、浏览器专用控制和任意 Shell 命令不属于该通道。操作受 Android 版本、系统权限、厂商限制和应用是否允许副屏运行影响。
- 当窗口无法识别、用户身份不明、应用禁止截图或动作结果未知时，可能需要重新观察或人工处理。保留这些停止条件，避免误触。
- 分享导入依赖会话编辑器的附件接口。接口不匹配时停止导入。核对草稿、接管确认和回合绑定时使用设备实际加载的组合。
- 使用工作副本时，仅在能确认删除意图时处理删除。普通文件列表中缺少某项时，保留外部目录中的原件。多个进程共享副本时要等最后一个退出后再查看写回结果。
- 安装通道随上游变化。锁定版本通过测试只代表该组合，不能推断其他版本或特定设备也已通过。真实模型调用、手机权限弹窗、正式签名和在线分发需要独立验收。

## 手机目录

[授权范围与备份](../features.md#手机目录)适用于同一 Deck 实例的所有会话。已有同名非空目录会阻止挂载。[断连恢复](../faq.md#手机目录访问失败)后可能需要重新打开编辑器。不保证文件监听、符号链接或 Unix 权限操作。

验收时分别核对工作区选择、双向读写、重连恢复和撤权后旧句柄失效。独立探针不能代替交付包上的验证。缓存、授权与重试边界见[设计原则](architecture.md#手机存储)。
