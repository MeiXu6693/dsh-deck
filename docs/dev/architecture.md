# Deck 设计原则

Deck 把 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) 带到 Android。用户在手机上打开 DSH，选择工作区，用同一个会话处理文件和操作获准的应用。开发一个功能时，先找到它在这个流程中的责任方。

## 让 DSH 管理会话

| 谁负责 | 负责什么 | 从哪里开始看 |
| --- | --- | --- |
| 上游 DSH | Web 界面、会话、模型、预设、工具调度、插件、计划任务与审批 | [上游 Web 配置](https://github.com/deepseek-ai/deepseek-harness/tree/main/packages/bundle/web-app) |
| Android 宿主 | 进程、权限、前后台、系统分享、可访问的目录与屏幕 | [宿主启动](../../app/src/main/java/com/meixu6693/dshdeck/harness/HarnessHost.kt) 与 [Web 接口](../../app/src/main/java/com/meixu6693/dshdeck/webshell/DeckShellBridge.kt) |
| Linux 运行时 | 在应用私有目录中提供进程与工作区 | [运行时接口](../../appine/src/main/kotlin/com/meixu6693/dshdeck/core/sandbox/GuestRuntime.kt) 与 [工作区](../../appine/src/main/kotlin/com/meixu6693/dshdeck/core/sandbox/AppineWorkspace.kt) |
| Android Use | 把上游 Computer Use 的应用、窗口和输入操作映射到获准的 Android 能力 | [上游协议](https://github.com/deepseek-ai/deepseek-harness/blob/main/docs/subsystems/computer-use.md) 与 [Android 提供方](https://github.com/MeiXu6693/dsh-cua-android) |

优先保留上游功能和交互。App 提供 Android 能力，插件通过公开扩展点接入。能通过标准系统接口、上游配置或插件完成的功能，避免另建一套工具或界面。确需[兼容补丁](android-use-compatibility.md)时，只适配缺失的接口，不改写上游安装文件。多个版本共用已核对的规则，上游开放相应能力后移除补丁。

Android 必须介入时，只在负责该能力的模块转换参数和结果。[Web 补丁](../../app/src/main/assets/harness/deck-web.yml) 只处理宿主差异。用 DSH 实际合成的配置检查预设，避免把工具清单、角色提示或搜索逻辑复制到宿主。仓库中其他执行入口仍有各自的使用场景，手机 Web 会话只运行一套 Agent 循环。

本机 Web 进程在 `/workspace` 启动。首次安装选中的手机目录由现有授权机制映射到 `/workspace/storage/<相对路径>`。按下「体验全新DSH」才提交目录授权并通过一次性启动参数将目录交给 DSH。启动交接完成即清除临时选择。工作区身份、创建与后续目录由上游 `workspaceRegistry.initializeDefault` 和注册表负责，Deck 不按路径重建或重命名。远程主机不使用本机目录。旧版 App 留下的空挂载点只为历史会话复用同样的授权。支持环境资源的 DSH 仅在新旧路径指向同一目录时用上游接口更新工作区。插件在本地验证会话目录，不把路径写入 HTTP 头。

### 手机能力与当前授权

本机和远程都通过 `PhoneServices.interactiveTools` 获取当前工具。可用工具变化会使旧的轮次授权失效。手机助手的连接方式只在手机设置中展示，应用审批、会话、当前屏幕和用户接管仍分别由 DSH 和原有手机通道校验。

用户选择主屏并启用无障碍后，缺少高权限连接时由 `BasicScreen` 实现同一 `ScreenPort`。只向已审批应用的当前窗口派发控件动作。系统无障碍窗口未给出可靠的用户 ID，存在多个可用资料时收起控件操作。能使用数字助理时沿用它的 UID 校验和只读范围。以上能力只面向交互中的 Android Use 会话，不改变 SDK、定时任务或终端授权。

仅设为默认助理时，副屏选择只允许查找本用户的应用。选择主屏且设备解锁后，允许通过系统启动器请求打开已批准的应用。启动请求只回报是否发出。显式读取窗口时使用 [Android AssistState](https://developer.android.com/reference/android/service/voice/VoiceInteractionSession.AssistState)，核对系统提供的包名、UID、签名及唯一前台窗口。只返回系统允许的可见文字，跳过输入框和受保护节点。多窗口、资料不全或上下文被禁用时不提供内容。普通手势不启用上下文，数字助理不能独自获得输入、截图、终端或定时任务操控权限。

### 后台和定时唤醒

系统单独绑定默认数字助理时，只有 `:assistant` 接收系统回调。实际手势的会话服务在主进程恢复原位置。窗口退到后台时暂停可见页面的渲染，保留运行中的宿主、任务和连接。远程断网时按系统默认网络回调恢复，在线连接失败仍走原有退避。

DSH 管理计划、投递和补投。Web 和 SDK 使用同一个 DSH 目录。宿主在启动或 `schedule/changed` 时查询 `schedule.catalog()`，只在下次时间变化或新宿主启动时原子更新唤醒文件。已有标准错误流只传变更信号，Android 忽略日志中的参数并从私有目录读取时间。开机、时间变化和精确闹钟权限变化也会重新读取。优先使用现有 Web 宿主的控制通道，完全退出时取消系统闹钟，用户重新进入后恢复。

### 反馈的数据范围

宿主通过 `supportsAppLogs` 声明诊断能力，Android Use 显示默认开启的「App 诊断日志」开关。仅当用户提交且 `appLogs` 明确为真时，原生侧在反馈包的 app 目录写入 diagnostics.log。最近的常规会话和 DSH 配置摘要在插件内默认选中，各项可分别取消。包含系统 API 级别、构建版本、进程内最近 200 条状态、错误类型和耗时。Android 11 及以上可附本应用最多三条系统退出原因和状态码。日志不返回网页，不采集系统 logcat、原始运行时输出、工具参数、会话内容、路径、地址或身份标识。旧版插件没有该选项，沿用旧的反馈范围。

[Android Use](https://github.com/MeiXu6693/dsh-deck-bridge) 在 DSH 设置中显示当前主机的会话。只有提交时才从当前网页同源读取上游 `session.export`，指定单份会话并关闭子会话导出。Android 按需拉取分块，核对首个根 JSONL 的会话 ID 并原样复制，停止读取其余 ZIP 条目。另选的文件由系统选择器交给 Android，网页只持有临时编号、名称和大小。离开页面取消读取、清空选择。

[反馈打包](../../app/src/main/java/com/meixu6693/dshdeck/webshell/FeedbackArchive.kt)在应用私有缓存中生成单个 ZIP。通过 HTTPS 写入专用 Cloudflare Worker，服务端写入私有 KV 后才返回反馈编号。重试沿用同一个草稿键，公开入口不提供检索和下载。收件箱保留 30 天，不写入公开 Issue。

## 隔离 Linux 运行时

[后端注册](../../app/src/main/java/com/meixu6693/dshdeck/cap/sandbox/GuestBackends.kt)在主进程启动时确定，本次进程内保持不变。默认使用 [Janux](../../tools/janux/README.md)。显式传入 `-PdeckRuntime=appine` 可构建 [Appine](../../tools/appine/README.md)。正式版和开发版保持各自的包名、签名和插件通道。仅显式的 `-PjanuxLab` 联调包使用独立 ID `com.meixu6693.dshdeck.jx` 和 `sign-dev.sh --janux`。Janux 的沙箱与 DSH 选择记录存入应用私有目录 `no_backup/j`，根目录使用短路径 `r`，避免 Bubblewrap 查询的挂载路径被截断。Appine 继续使用 `files/sandbox`。每个 APK 只打包默认引擎。安装记录核对引擎标识、原生库摘要、镜像和版本，只有 Appine 能识别旧版未标明引擎的记录。

默认包只有在本应用存在可用的 Appine 目录和安装记录时才提供旧数据入口。首次切回按 APK 内的固定地址和摘要[下载原生库](../../app/src/main/java/com/meixu6693/dshdeck/cap/sandbox/LegacyAppine.kt)。沿用镜像、代理、进度和断点续传。校验后原子发布到客体目录外的应用私有只读文件，加载前再次检查类型、大小和 SHA-256。启动时若旧环境或引擎不可用则退回 Janux，不创建 Appine 环境。

切换先停止本地宿主并暂停闹钟，再由独立的重启页面等待原进程退出。历史会话、工作区、插件和 DSH 设置保留在各自的 store，WebView 数据、Android 会话索引和最近分享目标按运行时分开。系统权限、授权的手机原件和远程主机不会随之复制。

仅在 Janux 内确认「永久移除 Appine」后，应用在选择运行环境的同一把锁内核对两边的安装记录，将旧目录原子移出可选位置，再按文件句柄清理，进程中断时下次启动继续收尾。安装器在本机 Web 宿主就绪后持安装锁回收自己的 npm 下载缓存，保留运行依赖、用户工作区和插件管理器的存储。重新安装依赖时可能需要重新下载。

安装器、工作区与 DSH 共用 `GuestRuntime`。引擎负责导入已校验的归档、文件访问、命令与进程生命周期。安装和校验使用独立实例，结束时只回收自己启动的进程。每个引擎声明对应的系统镜像、私有目录、原生库和能力。安装时先核对镜像及发行版，再统一验证 Node 的版本、架构、ABI、glibc 和 Bubblewrap。客体交互终端与手机目录挂载按能力启用。

Appine 使用 Debian 13 和 apt。Janux 采用 [Oronix 的 Alpine 引导和 Nix 方案](https://github.com/Era-Nova/oronix/blob/e322d1d7949f916431a029861cd6f0541f711734/app/java/today/honkai/oronix/distro/InstanceProvisioner.java)。[精简安装器](../../app/src/main/java/com/meixu6693/dshdeck/cap/sandbox/JanuxBootstrap.kt) 从 Alpine 的签名仓库获取工具，用 Oronix 锁定的 Nixpkgs 预编译路径获取 glibc、nix-ld 和 Node。设备直接校验并下载二进制依赖，无需展开 Nixpkgs 源码。npm 根据 `/usr/bin/ldd` 选择原生依赖，因此 Janux 默认使用与 Node 配套的 Nix glibc 工具，保留 `ldd-musl` 供 Alpine 工具使用。激活前确认 DSH Web 加载器所需的原生绑定可用。更新 Node 时同步核对 Nix 路径与上游锁文件。

Janux 构建校验并打包 `tools/janux/bwrap`。用[交叉构建脚本](../../tools/janux/build-bwrap.sh)对固定版本的上游 Bubblewrap 应用[设备限制](../../tools/janux/android-devices.patch)。客体只映射 null、zero、random 和 urandom，每次为 shm 创建私有 tmpfs。构建及初始化均检查摘要。首装在原探测后再验证两次沙箱的共享内存隔离、只读根目录与显式授权的可写工作区。Janux 在进程内模拟 PID 和网络命名空间，使用范围限于可信任务。

## 把可变状态交给它的所有者

- 发布一个 arm64 APK。用户选择通道后再下载基础环境与 npm 依赖。DSH 使用 glibc 上的 Node，工具面对 Linux 工作区，Android 的系统权限单独申请。
- [环境清单](../../app/src/main/assets/appine/MANIFEST.json) 记录下载校验信息。[安装计划](../../install/src/main/kotlin/com/meixu6693/dshdeck/harness/DshInstall.kt) 从校验过的[依赖锁](../../tools/harness/package-lock.json)读取固定包。通道决定 DSH 的精确版本。匹配时复用完整依赖锁，其他版本重新解析并核对实际安装结果。
- 在新目录完成下载、原生模块和 Web 配置自检，再原子切换选择记录。取消或失败时保留已选版本。升级运行环境与清空用户数据必须是两个独立操作。
- 兼容的引擎更新复用已安装的镜像。安装进度缺失时，以完整的宿主收据和对应目录识别环境，保留安装时间和 DSH 选择。收据不完整、来源未知或仍有工作区待恢复时，暂停替换现有环境。
- 首装时[按 APK 渠道解析组合包](../../app/src/main/java/com/meixu6693/dshdeck/harness/DshRegistry.kt)，与用户选择的 DSH 通道分开。[安装器](../../app/src/main/java/com/meixu6693/dshdeck/harness/HarnessNpmInstaller.kt)切换 DSH 时沿用已验证的初始组合包。仓库依赖锁用于构建基线和 CI。
- DSH 在 `DSH_HOME` 中维护用户配置、会话和插件。首次[登记组合包](../../app/src/main/assets/harness/deck-register-bundle.cjs)后，尊重用户删除、禁用和更换来源的决定。应用更新不能覆盖插件页里的选择。
- 通过工作副本访问外部目录时，要求明确授权并受控写回。记录读取时的基线，写回前重查授权、路径、冲突和配额。多个同时运行的进程共享工作副本，最后一个退出时再检查写回。普通目录列表里缺少某个文件不足以证明用户想删除它。无法确认目标未变时保留用户文件和可恢复结果。
- 私有工作区在首次启动会话前[记录文件摘要与环境标识](../../appine/src/main/kotlin/com/meixu6693/dshdeck/core/sandbox/WorkspaceRecovery.kt)。写回中断后，只有客体改动的文件留待正常写回。Janux 两侧内容都改过或升级前缺少基线且同名文件内容不同时，先在客体原目录保存带 `.deck-recovered-` 标记的副本。空间不足或路径不可信时停止覆盖。写回前将原内容逐文件存入[回滚日志](../../appine/src/main/kotlin/com/meixu6693/dshdeck/core/sandbox/WorkspaceJournal.kt)，恢复时核对环境与文件摘要。

### 手机存储

[手机目录](../features.md#手机目录)在工作区中直接访问原件。工作区快照跳过挂载内容。保留 FUSE 与 Android 助手之间的授权检查，评估替代方案时同时比较目录遍历、小文件和大文件读写，以及撤权与断连行为。

Janux 在 Android 11 及以上可选择授予管理所有文件权限。系统权限覆盖共享存储，超出 Deck 中的目录清单，只适用于可信内容。只有本地 Web 宿主接收已授权子目录的路径映射。保留路径层级的只读目录树放在工作区外，原件读写由 Janux 处理。授权重叠或挂载点非空时拒绝挂载。变更授权会重新启动 Web 宿主，中断运行中的任务。

- [客体文件系统](../../app/src/main/assets/harness/deck-storage.py)按需读取内容和属性。[目录缓存](../../app/src/main/java/com/meixu6693/dshdeck/cap/phone/shell/WorkspaceDirectories.kt)只用于加速枚举。目录身份、修改、策略或会话变化时失效，命中缓存仍需校验访问权。
- [助手连接](../../app/src/main/java/com/meixu6693/dshdeck/cap/phone/shell/HelperHub.kt)在操作前后核对会话和授权版本。只有实际授权集合或权限变化才推进版本，编辑目录名称或简介不打断文件访问。释放、断连、重绑、助手切换或同步失败都会使同步确认失效。旧会话的延迟释放不能清除新会话的策略。只有助手明确报告策略未同步且请求未执行时，才可复核后同步并重试一次。权限拒绝、超时和结果不明时不重放。
- [文件操作](../../app/src/main/java/com/meixu6693/dshdeck/cap/phone/shell/WorkspaceFiles.kt)固定文件身份，以校验长度的二进制分块传输。[句柄](../../app/src/main/java/com/meixu6693/dshdeck/cap/phone/shell/WorkspaceHandles.kt)绑定会话、授权和访问模式。[挂载端编号](../../app/src/main/java/com/meixu6693/dshdeck/cap/phone/shell/WorkspaceBindings.kt)与助手内部编号分开，旧编号不得操作或关闭新助手的文件。文件被替换后，已有句柄的读写和文件同步仍指向原文件，新打开时重新解析路径。撤权、释放、断连或策略变化会关闭句柄。旧助手不支持句柄时回退到按路径读写，客体不持有真实文件描述符。

## 逐次验证权限

回环地址用于限定服务可达范围。网页调用还要检查[当前页面来源](../../web-contract/src/main/kotlin/com/meixu6693/dshdeck/webshell/ShellOrigin.kt)和页面生命周期。导航开始、端口切换或渲染进程退出后，已排队的操作也要重新验证。正式构建关闭 WebView 调试。同步桥的调用凭据只在配置好的主页面注入，消息接口同时校验主框架和来源。文件选择、媒体授权及配置导出只接受发起页面的结果。上传不能携带凭据跳到其他来源。

手机服务的连接、用户开启控制、应用授权、交互回合取得设备使用权是不同条件。每个条件只允许对应范围内的操作。启动通道只消费一次，连接信息不进入模型上下文、命令行或日志。等待用户、重连或切换窗口后，在实际动作前重新检查权限。权限状态不明时停止。

## 复用 Computer Use 的操作方式

[上游 API](https://github.com/deepseek-ai/deepseek-harness/blob/main/packages/computer-use/cua/src/api.ts) 定义应用句柄、授权、窗口、截图和坐标语义。Bridge 提供宿主连接，Touch 处理触摸导航，Android Use 向 DSH 的 Computer Use 注册表提供 Android 后端。组合安装方便用户管理，各组件只负责自己的能力。

### 控制边界与恢复策略

这里定义目标行为。[Development Status](development-status.md) 单独记录尚未达到的部分。沿用上游的应用与窗口接口，Android 提供方在设备侧解析实际目标。模型只需要决定下一步任务，不承担维护 Android 窗口编号或调度重试的责任。

| 状态 | 由谁确认 | 何时失效及如何恢复 |
| --- | --- | --- |
| 应用授权 | DSH 审批，宿主核验 Android 用户、安装身份和签名 | 换应用、工作资料副本、签名或撤权时停止对该目标的访问。重新选择并按上游决定请求授权 |
| 当前操作权 | 宿主核对会话、交互回合、设备占用和人工接管 | 回合结束、取消或接管后拒绝旧请求。交还后由有效回合观察当前位置，旧回调不能恢复输入 |
| 显示与窗口 | Android 解析副屏实例、前台应用、窗口和可用区域 | 副屏重建后重新绑定。同一应用正常跳转时沿用逻辑窗口，更新底层窗口，清除旧页面的位置依据 |
| 元素与坐标 | 提供方在派发前核对实际目标 | 元素消失、禁用或匹配不唯一时只拒绝依赖它的动作。滚动、旋转或布局变化后重新核实位置。禁止猜测坐标 |
| 动作结果 | 派发端报告是否发出，Agent 依据可见结果判断任务进展 | 确认未发出时可修正前置条件。已发出不能推断成功。结果未知时阻止重放，先只读核实，仍有歧义就交给用户 |

### 何时重新观察

- **同页局部变化。** 倒计时、未读数或旁边一行的刷新无需让整棵树失效。目标仍能唯一解析且语义、状态和所属窗口相符时，保留可用引用。列表复用同一个控件展示另一条记录时，旧编号不足以证明身份。优先在设备侧重新定位，确有必要才向模型返回新树。遵守上游快照约束，不将旧快照冒充新观察。
- **同应用导航。** 从列表进入详情或打开应用内对话框时，下次读取跟随当前获准窗口。一次读取中途切页就丢弃混合结果。身份与控制权仍有效时允许一次有界的只读重取，持续变化就报告暂不可读，保留会话。截图与树在同一有效窗口内可以独立读取。来自其他应用的覆盖层须先确认归属。
- **连续输入。** 每次派发前都检查权限和目标。点击搜索框后，如果焦点、字段身份及后续动作所需条件能在设备端确认，可以继续填入文字。缺少证据才重新观察。提交、发送等动作要核对实际效果。仅因收到派发回执或读到一帧新画面，不能再次执行结果不明的动作。
- **恢复范围。** 按受影响的最小范围处理错误。失效引用不撤销应用授权，页面导航不结束回合，单个窗口异常不清除其他应用的观察。身份或占用不明时停止输入。任何恢复都不能顺带启动应用、重复手势或改用另一条输入通道。

例如，用户授权在备忘录中搜索。列表角标变化时继续定位搜索框，进入详情时读取新页面。若保存时断连，恢复后先查看该条记录。无法确认保存结果就询问用户，保留原任务进度。

[设备控制状态](../../core/src/main/kotlin/com/meixu6693/dshdeck/core/cap/phone/grant/PhoneControl.kt)区分设备使用权、运行暂停和人工接管。一次操作结束可以释放该次占用，交互回合仍可持有设备。只有仍在等待且未被手动操作阻止的会话可以接管。取消等待、归还控制、关闭宿主时释放对应资源。旧回调不能释放新的占用。

[会话绑定](../../app/src/main/java/com/meixu6693/dshdeck/harness/WebSessionRegistry.kt)以宿主和会话共同标识一个 Android 任务。首次并发调用共享创建结果。接管卡片还要核对当前调用，恢复未知动作时只接受原会话对该请求的确认。会话消失后，任何一个新会话都不能继承旧请求。

## 保留手机上的最终决定权

手势和系统返回键优先处理当前弹层，再处理侧栏、标签或页面。分享内容先进入[受限队列](../../app/src/main/java/com/meixu6693/dshdeck/share/ShareInbox.kt)，再由用户选择目标会话。使用 DSH 已有的草稿和附件能力，导入后等用户决定何时发送。语音识别结果供用户审阅。用户确认后只发送审阅过的文字，保留已有草稿与附件。目标失效就停止，不改投其他会话。断线重连不应重复提交用户输入。

## 让验证随行为变化

把版本、能力和默认值只写在实际消费它们的清单或实现里。测试从相同入口取得输入，用独立可观察的结果判断对错。例如检查取消后仍能打开原版本、拒绝后文件内容未变、重复动作只派发一次。保留能证明这些约束的测试。文档说明使用方法、边界和取舍，易变清单链接到来源。

[交付约定](delivery.md)划分测试职责，[用户验收清单](user-acceptance.md)列出可见结果。涉及真实设备或还未具备的上游能力时，在 [Development Status](development-status.md) 中说明可用范围和缺失的证据。
