# Changelog

## v0.1.122-dev.1

- 可以让获准使用 Android 终端的 Agent 用自选图片、名称或颜色创建和更新桌面快捷方式。首次固定由系统确认，覆盖更新后保留已固定的选择。
- 手机助手重连或切换后，旧文件句柄不能读写、同步或关闭新助手打开的文件。新版助手使用打开的文件执行同步，文件改名或被替换后仍指向原件。
- 修改手机目录显示名和简介不再使授权失效。目录设置改为后台保存，减少重复目录查询、文件截断往返和读缓冲复制。
- 首次安装和运行时更新按下载、空间、校验与兼容性等原因提供恢复提示。
- 整理中英文使用指南，说明手机目录直接操作原件的范围、重连恢复和应用授权入口。

## v0.1.121

- 手机存储的大文件读写改为带长度校验的原始字节分块，并复用会话内打开的文件句柄，减少重复打开与 Base64/JSON 转换。文件内容和属性仍按需从手机读取。
- 修复共享 Shell 释放、助手断开或切换后手机文件访问持续报权限错误的问题。授权策略未同步且请求未执行时会重新核对当前助手与授权并最多同步重试一次；真实文件错误和结果不明的操作不重放。
- 句柄随授权版本、释放、断连和切换失效；旧助手不支持时自动回退到按路径读写。

## v0.1.121-dev.1

- 优化手机存储目录遍历和文件访问，减少重复发送目录授权、查找父目录和传输小包的开销。文件内容和属性仍按需从手机读取。
- 修复共享 Shell 解绑后手机文件访问持续报权限错误的问题。释放、断连、切换助手或授权变化时同步确认失效；策略未同步且请求未执行时，重新核对当前助手与授权后最多同步重试一次，真实文件错误和结果不明的操作不重放。
- 大文件读写改用带长度校验的原始字节分块，并复用会话内打开的文件句柄，减少重复打开与 Base64/JSON 转换。句柄随授权版本、释放、断连和切换失效；旧助手不支持时自动回退到原有按路径读写。

## v0.1.120

- 修复在 DSH 工作区选择器中选择 `/workspace/手机存储` 下的目录时报 ENOSYS、无法创建工作区的问题。

## v0.1.120-dev.1

- 开发线推进到 0.1.120-dev.1，包含 0.1.119 正式版的全部改动和 0.1.119-dev.16 的手机存储工作区修复。

## v0.1.119-dev.16

- 修复在 DSH 工作区选择器中选择 `/workspace/手机存储` 下的目录时报 ENOSYS、无法创建工作区的问题。

## v0.1.119

- 完成引导后从桌面打开 Deck，DSH 宿主在进入 Web 界面前开始启动。复用宿主时首帧提交后即可进入页面。Web 版启用 Node 编译缓存，启动诊断仅在开发版启用。
- 可以通过 Android 目录选择器授权手机目录及子目录。工作区直接访问同一份文件，大目录按需加载并复用未变化的列表。
- Android Use 支持选择主屏或副屏。主屏操作时显示流动光带，触屏接管后暂停，点「完成」交还。主屏窗口截图需要 Android 14 或以上。默认仍使用副屏。
- 无线调试、Shizuku 和 Root 可以独立启用。启用持久终端插件后可设置 Android 终端和 Root 偏好。已有用户请同步更新 Android Use 组合包至 0.6.11 或以上。
- 普通外部链接由系统处理，DSH 登录保留在应用内。分享列表区分工作区和最近会话。新宿主就绪后清理过期 DSH 运行时。

## v0.1.119-dev.15

- Agent 使用主屏时，屏幕边缘显示流动光带。等待接管和用户操作期间光带停在原位，交还后接着流动。任务结束后移除。系统关闭动画时显示静态光带。

## v0.1.119-dev.14

- 主屏操作期间，用户触屏后暂停手机操作，点悬浮窗「完成」交还控制权，Agent 收到重新观察提示。
- 新 DSH Web 宿主就绪后，后台清理过期安装目录，包括此前升级遗留的版本。仍有宿主引用的版本暂时保留。

## v0.1.119-dev.13

- 搭配 Bridge 0.6.11-dev.5，在「自动电脑操作 → Android 设备与权限 → 手机连接」选择主屏或副屏。默认副屏，切到主屏前弹窗确认。主屏操作期间可在通知或会话卡片中交还控制权。主屏窗口截图需要 Android 14 或更高版本。

## v0.1.119-dev.12

- Web 自动电脑操作直接沿用 DSH 插件开关，Android 终端由持久终端插件和终端设置控制。两者不再受 SDK 和定时任务开关影响。包含 dev.11 的无线配对修复。

## v0.1.119-dev.11

- 修复 Shizuku 或其他助手已运行时无线调试误报配对成功的问题。配对页、通知和自动读码统一核对 ADB 配对状态。开启连接不再自动打开手机控制总权限。

## v0.1.119-dev.10

- 首次引导始终提供 Root 入口，主动开启时才请求 su。三种连接可同时启用，关闭无线调试保留配对。配套 Deck Bridge 0.6.11-dev.4。

## v0.1.119-dev.9

- 首次引导支持 Root 初始化。启用 DSH 持久终端后，可以在完整访问模式下使用 Android shell。请同时更新 Deck Bridge 至 0.6.11-dev.3。

## v0.1.119-dev.8

- 将启动计时整合到已有预加载文件，沿用现有运行时资源清单。包含 dev.7 的启动分段和卡顿统计。

## v0.1.119-dev.7（未发布）

- 开发版增加 Web 宿主启动分段计时。已开启 DSH 开发者工具时，读取启动期间主线程卡顿的数量和最长时长，不改变工具设置。

## v0.1.119-dev.6

- 手机存储按需展开授权路径。打开大目录时分批返回当前层，短时间内再次打开会复用未变更的目录列表。
- Web 宿主和界面并行启动，减少配置文件复制和重复加载。连接探测不再使用登录链接。

## v0.1.119-dev.4

- DSH 工作区可通过 /workspace/手机存储 直接访问已授权目录。默认只读，可按目录开启原文件修改和删除权限。

## v0.1.119-dev.3

- 从 DSH 打开飞书授权和普通网页时，由 Android 选择对应应用或浏览器。DSH 账号登录仍在 Deck 内完成。

## v0.1.119-dev.2

- 为开发版 Web 宿主启用 Node 模块编译缓存，减少再次启动时的编译工作。新增预加载、缓存准备和兼容校验耗时记录，保留每次启动的插件校验。

## v0.1.119-dev.1

- 缩短启动准备时间。常规 Web 启动将技能恢复、目录准备和配置检查合并到一个 Node 进程，仍逐次检查当前配置。
- 宿主仍在运行时，重新打开页面可在首帧提交后立即淡出启动页。

## v0.1.118

- 分享图片和双击悬浮胶囊截屏时，可先在原应用上方预览。选择新建会话或最近活跃的五个会话之一，确认后才打开 Deck 并加入草稿，无需选择工作区。
- Android Use 适配 DSH 0.4.0-alpha.1，修复插件详情页返回、手机接管交还、滚动和副屏预览收起问题。等待接管时可从通知进入任务。
- 首次安装按 App 通道获取最新 Android Use。已有用户请在 DSH 插件页更新 Android Use。应用与运行时下载支持低速切换镜像并续传。

## v0.1.118-dev.19

- 改进 App 和运行时下载。可续传的资源持续低速时重新测速，即使只剩 GitHub 直连也能切回明显更快的镜像。保留已下载进度和安装前校验。

## v0.1.118-dev.18

- 系统分享与胶囊截图先在原应用上方预览图片并单选会话，确认后才打开 Deck 加入草稿。取消不打开 Deck。
- 首次安装按 App 通道获取最新 Android Use，不再随 APK 固定插件版本。已安装用户请在插件页更新 Android Use，以同步最近会话并避免重复确认。

## v0.1.118-dev.17

- Agent 等待你操作手机时发送系统通知，点击可接管对应任务。接管、取消或任务结束后撤销提醒。
- 更新 Bridge 至 0.6.10-dev.11。接管说明在工具行下方换行显示，「我来操作」按钮单独一行。已安装用户请同时检查 Android Use 插件更新。

## v0.1.118-dev.16

- 修复 dev.15 滚动手势的窗口边界检查。触点在已选窗口外时直接拒绝，只有位于窗口内的请求才会调整滑动轨迹。建议跳过 dev.15。

## v0.1.118-dev.15

- 修复 Android Use 在页面下半部滚动时，手势容易从底部留白处开始的问题。优先在触点所在的滚动列表内滑动，缺少可用列表信息时在授权窗口内预留边距。
- 滚动沿用已有的有效界面信息，每次请求只派发一次手势。输入后不再复用旧列表边界。

## v0.1.118-dev.14

- Android Use 按副屏实际窗口报告应用状态。应用退出后窗口列表返回空，重新选择时由 DSH 按需启动。输入结果不明时仍禁止重放。
- 查询窗口边界时保留当前无障碍树。窗口更换后重新观察，旧引用失效。
- 更新 Bridge 至 0.6.10-dev.8，内含 Android Use 0.1.5-dev.5。

## v0.1.118-dev.13

- App 更新默认并行测速 GitHub 和镜像，显示选中来源、速度与预计剩余时间。旧版未修改的预设列表会启用镜像，新版手动关闭后保持关闭。
- APK、Debian 和 Node 共用下载逻辑。持续低速可切换来源，只有大小和 SHA-256 已知的同一文件才断点续传。安装前保留包名、版本与签名检查。

## v0.1.118-dev.12

- 双击主屏悬浮胶囊会把截图放入 DSH 分享草稿，用户选择会话，不自动发送。
- 人工接管期间等待交还，通知 Agent 重新观察后判断是否需要重试。Android Use 组合包更新至 0.6.10-dev.7，提供方更新至 0.1.5-dev.4。
- 按回合结束状态收起副屏预览，避免迟到画面让小窗重现。任务进行中长按小窗不启动语音，结束后长按可关闭保留的画面。

## v0.1.118-dev.11

- 恢复 Web 会话操作期间的原生副屏小窗。Bridge 0.6.10-dev.6 的悬浮窗设置只保留任务结束后自动收起，默认开启。
- 已授权的手机连接就绪时初始化 Deck 的悬浮窗和通知权限。分别核对系统结果，初始化成功后尊重用户后续的手动撤销。

## v0.1.118-dev.10

- 自动电脑操作详情页直接显示手机控制、Shizuku 与无线调试。移除 Deck 设置中的连接分组和独立的无障碍、手机助手入口。移除实时预览偏好同步和客户端预览补丁。Web 会话保留用户主动接管与交还。

- 增加 0.4.0-alpha.1 的自动电脑操作适配。同系列候选支持按插件声明核对关键文件，回退失败时区分默认组合包、来源、依赖与补丁错误。

- DSH 与 Android Use 更新和启动共用组合包声明，检查共享服务、宿主能力与补丁目标。暂不提供插件和运行时连续切换。

- 重新生成 rc.5 依赖锁，避免启动和设置服务使用不同的启动模块副本。内置版本的依赖锁变化时，重新准备运行环境并保留用户配置。

## 0.1.118 开发记录 — 2026-12-21

- Android Use 错误信息改由 Deck App 生成完整可执行说明，经插件固定 `agentMessage` 透传给模型；支付/下单被拒绝时明确说明未执行并引导 `hand_to_user(reason="payment")`，不再只显示错误码。
- 官方 `ui-cua` 页面统一承接 Computer Use 设置、已保存应用权限和总开关；Deck 不再注入旧 CUA 设置插件，Bridge 只把预览偏好同步到 Deck 原生副屏。
- 更新 Android Use 组合包至 0.6.10-dev.3（Android Use 0.1.5-dev.2）：`getApp`/`listApps`/`findApps` 使用真实运行状态，避免重复启动已在受管屏前台的 App；窗口确认不再因任务列表延迟或缺少任务行而误判；显式系统输入按宿主策略允许。
- 修复应用启动失败或自行退出后，手机控制一直认为 App 仍在运行而不再重试的问题：只有当前副屏上存在可用应用窗口才计为运行，陈旧 EXITING 任务不再阻塞重新启动；补充状态说明与 JVM 回归测试。
- dev 包支持在应用内检查并安装新的 dev 预发布：GitHub 发布列表里选择版本最高的 `vX.Y.Z-dev.N`，安装前仍校验包名、版本、SHA-256 和开发签名；dev 构建允许安装更高版本名、但 versionCode 相同的 dev 包。
- Android Use 随插件声明适配的 CUA 精确版本。Web 启动时在内存中同时准备宿主和客户端内容，保留上游安装原件。
- 检查 Android Use 插件更新时，若 DSH 宿主刚退出或正在重启，短暂等待后把插件行标为暂不可用，不再让整个更新检查失败；运行时和 APK 的检查、更新不受影响。
- Bridge 使用 DSH 插件管理器的远程接口检查和更新 Android Use，避免依赖 Android 本机控制套接字。
- 更新 DSH 运行时至 `0.3.0-rc.5`；运行时安装清单扩大上限以容纳 rc.5 的依赖锁。
- 修复旧版 profile 里残留的 `deck-cua-preferences` 注入项：启动时只清理这段旧配置，避免它和新版官方 `ui-cua` 争用 `cuaEnabled`，导致官方 Android Use/CUA 插件从插件列表消失。
- 应用注入的 profile overlay 顶部明确标注自动生成、每次启动覆盖；用户配置继续写入 DSH 自己的 `$DSH_HOME/profiles/<profile>/cordis.patch.yml`。
- 悬浮胶囊单击改成直接回到 Deck App，不再展开额外的悬浮卡片弹窗；双击截屏和长按说话保留。
- 将共享工作根注册为默认工作区，使会话内的 `HOME` 配置写入落在可写工作区。
- 检查更新弹窗新增「Android Use 插件」行；通过 DSH 插件管理器检查并更新，一键更新自动包含，更新后重启 DSH 宿主，不重装运行时，也不启用 HMR。默认 Android Use 组合包更新至 0.6.10-dev.4；已安装用户也可在 DSH 插件页单独更新插件。
- 悬浮胶囊单击暂不执行动作，避免误触打开 Deck；双击截屏和长按说话保留。

## v0.1.117 — 2026-12-20

- 统一点击会话卡片、通知和预览弹窗里的「我来操作」：把副屏预览移到主屏，并留下「完成」悬浮窗；点击「完成」才把 App 挪回副屏并交还控制权。修复 0.1.116 交到主屏后没有「完成」悬浮窗的问题。
- 保留向主屏移动失败时回退到副屏面板内接管；新增/完善 `DeckHandoff` 日志，记录选任务、`takeToMain`/`moveTask` 结果和失败原因。

## v0.1.116 — 2026-12-20

- 纠正 0.1.115 的「我来操作」行为：会话卡片、通知和预览弹窗里的同名按钮统一先把副屏 App 交到主屏，交到主屏后收起预览小窗，由接管胶囊的「处理好了」归还控制权；只有挪不到主屏时才回退到副屏面板内接管。
- 交到主屏后拦截该任务的后续预览帧，避免预览小窗重新弹出；交接开始、结果、失败原因及任务移动结果写入 `DeckHandoff` 日志，便于排查偶发没有弹到主屏的问题。

## v0.1.115 — 2026-12-20

- 统一会话卡片、通知和副屏预览弹窗里的「我来操作」实现：三个入口都展开副屏面板并在面板内接管，接管后显示「归还控制权」。修复会话入口点击后预览仍停在等待态、没有归还按钮、无法归还控制权的问题。

## v0.1.114 — 2026-12-20

- 修复应用启动结果未确认后，同一会话后续一直返回「应用未就绪」的问题。无窗口观察确认应用没有出现后，清除卡住的启动保护并基于该观察重试启动一次；应用已经出现窗口时不会重复启动，点击、输入等动作仍要求先观察。
- 更新 Android Use 组合包至 0.6.9（Android Use 0.1.4）。已安装用户请在 DSH 插件页将 Android Use 更新至 0.6.9 并重启 Deck。

## v0.1.113 — 2026-12-20

- 关闭 DSH 的宿主 HMR（此前关闭的只是 Web 客户端 HMR）。Android 上的 DSH 插件更新改为保存后重启生效，避免更新 Android Use 组合包时热重载丢失手机通道状态，从而被 DSH 自动回滚到旧版本。
- 已安装用户请更新到本版后，在 DSH 插件页将 Android Use 更新至 0.6.8 并重启 Deck；组合包 0.6.8 同时修复「Deck 设置」不显示的问题。

## v0.1.112 — 2026-12-20

- 修复 Android Use 组合包 0.6.7 在 DSH 严格服务注入下启动失败，导致 DSH 设置页不显示「Deck 设置」的问题。组合包 0.6.8 恢复 `remote` 服务依赖声明。
- 已安装用户请在 DSH 插件页将 Android Use 更新至 0.6.8 并重启 Deck；Deck 0.1.112 的新装组合包已锁定 0.6.8。

## v0.1.111 — 2026-12-20

- 更新 Android Use 组合包至 0.6.7（Android Use 0.1.3、触控 0.2.7）。同应用内切换页面后，读取与截图跟随当前窗口；单个应用的观察失效不再清除其他应用的观察；显式已派发的元素输入可继续，坐标、滚动和返回仍需先观察。已安装用户请在 DSH 插件页更新组合包并重启 Deck。
- 修复手机助手和副屏刚启动时首次启动应用立即失败的问题：应用先等待助手和副屏就绪，再继续需要授权的操作；超时后返回准确状态和提示。
- 沙箱解析器随当前网络变化刷新，忽略带 Android 网卡作用域的不可用 DNS，修复网络切换后模型请求无法解析域名的问题。
- 统一 DSH 宿主、Android Use 与工作区生命周期，修复工作区回滚清理的编译问题；保留原有回合、应用身份、副屏和接管校验。

## v0.1.110 — 2026-12-20

- 更新 Android Use 组合包至 0.6.7（Android Use 0.1.3、触控 0.2.7）。同应用内切换页面后，读取与截图跟随当前窗口；单个应用的观察失效不再清除其他应用的观察；显式已派发的元素输入可继续，坐标、滚动和返回仍需先观察。已安装用户请在 DSH 插件页更新组合包并重启 Deck。
- 修复手机助手和副屏刚启动时首次启动应用立即失败的问题：应用先等待助手和副屏就绪，再继续需要授权的操作；超时后返回准确状态和提示。
- 沙箱解析器随当前网络变化刷新，忽略带 Android 网卡作用域的不可用 DNS，修复网络切换后模型请求无法解析域名的问题。
- 统一 DSH 宿主、Android Use 与工作区生命周期，修复工作区回滚清理的编译问题；保留原有回合、应用身份、副屏和接管校验。

## v0.1.109 — 2026-12-20

- 更新 Android Use 组合包至 0.6.7（Android Use 0.1.3、触控 0.2.7）。同应用内切换页面后，读取与截图跟随当前窗口；单个应用的观察失效不再清除其他应用的观察；显式已派发的元素输入可继续，坐标、滚动和返回仍需先观察。已安装用户请在 DSH 插件页更新组合包并重启 Deck。
- 修复手机助手和副屏刚启动时首次启动应用立即失败的问题：应用先等待助手和副屏就绪，再继续需要授权的操作；超时后返回准确状态和提示。
- 沙箱解析器随当前网络变化刷新，忽略带 Android 网卡作用域的不可用 DNS，修复网络切换后模型请求无法解析域名的问题。
- 统一 DSH 宿主、Android Use 与工作区生命周期，修复工作区回滚清理的编译问题；保留原有回合、应用身份、副屏和接管校验。

## v0.1.108 — 2026-12-20

- 长按悬浮胶囊或副屏气泡，松手后可在浮窗查看语音文字和发送目标。点「发送」才会提交。点卡片外或取消可恢复浮窗，原草稿不受影响。
- 胶囊优先当前运行会话或唯一运行会话。多个任务时可选择，没有任务时点击发送才新建会话。副屏只发给对应任务。运行中的会话按队列处理。
- 已安装用户请在 DSH 插件页将 Android Use 更新至 0.6.6 或更高版本并重启 Deck。需要启用官方语音输入插件并准备识别服务。

## v0.1.107 — 2026-12-20

- 悬浮胶囊和运行中的副屏气泡支持长按说话。请先在 DSH 插件页安装并启用官方「语音输入」插件，按其设置准备识别服务。已安装 Deck 的用户请同时将「Android Use」组合包更新至 0.6.5 或更高版本后重启 Deck。
- 打开目标会话，长按时按提示允许录音。授权后重新长按，看到「松手转写」再说话。松开只插入原会话草稿，滑开再松手可取消。识别期间编辑了草稿，可以选择手动插入。
- 任务结束后默认自动关闭副屏预览，保留用户原来的手动设置。
- 首次安装并行预取 npm，优化 Debian 镜像测速和慢源重试。版本完全匹配时使用经过校验的依赖清单。所有 npm 包仍在选择通道后下载。

## v0.1.106 — 2026-12-19

- Android Use 0.1.2 统一窗口观察和元素定位。同一应用内切换窗口可继续操作，截图保留元素引用，输入后需要再次观察。桥接包 0.6.4 同步会话运行状态，支持任务结束时自动隐藏副屏预览。已安装旧插件组的用户请在 Deck 内重新安装所选 DSH 通道以更新插件。
- 首次安装新增华为云北京四区下载源（渡渡鸟镜像站提供），并加入毫秒镜像（1ms）。与原有地址并行测速，按实际下载速度选源，失败后自动切换，无需 Docker 账号。
- 新安装使用 Debian 13.8 ARM64。各压缩版本分别断点续传，导入前核对完整文件长度与 SHA-256。
- 从 0.1.105 可以直接更新，已就绪的环境无需重装。若首次安装尚未完成，更新后请重试。使用 0.1.104 或更早旧环境的用户仍需先备份重要数据，再卸载并全新安装。卸载会删除应用私有数据。

## v0.1.105 — 2026-12-18

- **需要全新安装。** 已安装旧版的用户请先自行备份配置、会话、附件和工作区中的重要文件，卸载旧版后再安装。卸载会删除应用私有数据，本版不迁移旧运行环境及数据，勿直接覆盖安装。
- 运行环境改用 Appine、Debian 13 ARM64、glibc 和 Node.js 26，移除原生插件的本地编译适配。首次选择通道后在线下载基础环境、DSH 及插件组，建议连接 Wi-Fi 并预留至少 3 GiB 空间。
- 首次安装分别实测 Debian 基础镜像、Node 和 Debian 软件源的下载速度，下载失败自动换源。系统工具通过 Debian 签名仓库安装。交互终端和本地语音插件使用上游 Linux ARM64 原生模块，语音模型按需下载。
- Android Use 与组合包 0.6.3 同步更新。目标校验按窗口和目标证据决定是否派发，重复失败时停止，倒计时和进度变化不算操作成功。分别记录判定、派发尝试和目标事件。
- 改进首次配置、DSH 用户目录持久化和手机控制恢复，保留音量键及窗口校验改进。

## v0.1.103 — 2026-12-18

- 音量键熄屏支持短按切换、长按连续调节音量，长按不会再误触熄屏或亮屏。
- 手机屏幕快照补充可点击、可编辑、聚焦、禁用、勾选、选中、展开状态及可点击祖先引用，手机操作按同一份快照判断目标。
- 手机操作在屏幕准备期间只对只读观察做一次短探测；启动结果未确认时不再自动重发，改为返回受控原因并交给后续观察或用户处理。
- Deck 设置页移除无实际配置的「画中画」「Teach」「无障碍」和「悬浮窗权限」入口，后端设置快照去掉写死的 `pip` / `teach` 字段。
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/d9a289845079a4a34e855f4e1a64e42ddd79ebb9/tools/appine)。

## v0.1.101 — 2026-12-16

- 音量键熄屏改为全局功能：不再要求有任务在运行，只保留一个总开关；关闭后不再监听音量键，画面和系统熄屏超时立即恢复。优先物理熄屏，手机助手不可用时自动使用最低亮度透明遮罩。
- 移除熄屏方案选择和任务相关提示、任务结束强制通知；配套 DSH Deck 插件 0.5.5 同步只保留一个总开关，可在 DSH 插件页更新。
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/fe175e4ea5517a302fb6060b5f16b746c3661503/tools/appine)。

## v0.1.100 — 2026-12-16

- 修复运行环境把 npm 镜像和网络代理写入所有命令环境的问题：现在只有首次安装下载时按测速/回退镜像和代理使用，正常的沙箱命令、终端和 DSH 宿主不再覆盖用户自己的 npm registry 或代理配置；升级后自动清理旧运行环境里的 `/etc/profile.d/99-deck-mirrors.sh` 和 `/opt/deck/mirrors.sh`。
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/d9578dc17831bb7c0a92eef7d7929700c7a11543/tools/appine)。

## v0.1.99 — 2026-12-16

- 修复一键更新在开发或测试包上失败并显示 NotNewer 的问题：区分包名不匹配和版本不新，开发或测试包不再尝试应用内安装正式版，此时一键更新只更新运行时，错误提示改为中文说明。
- 修复 DSH 插件页把 Deck 组合包来源显示为本地 `file:` 路径、导致无法更新的问题：Web profile 改为以 npm 来源登记组合包，旧 profile 启动时自动迁移；运行时里的插件种子移出 `node_modules`，不再遮蔽 profile 中已更新的插件。用户移除插件或自定义来源时保留原选择。
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/0dfa51e0d8c8ac4b2dba972018e173a323a8a0ab/tools/appine)。

## v0.1.98 — 2026-12-16

- 首次选择更新通道后，按设备实测速度选择 Alpine 3.25 镜像，下载并校验 minirootfs，在 Appine 中安装 Node.js 26、Git、gh、ripgrep、Python 等工具，再下载 DSH、Deck 插件组合包、pnpm 和 Koffi。首装界面显示镜像、接收字节、软件包数量与百分比，失败显示实际原因。
- 已在 0.1.97 验证过的运行环境可直接复用，保留原有 DSH 选择；重置运行环境会删除工作区文件并回到通道选择，需重新下载环境。
- 工作区连续快照跳过未变化的宿主文件，文件时间戳或硬链接变化时重新读取并校验；失败、撤权或冲突后恢复全量检查和写回保护。
- Web 页面切换、导航失败或销毁时立即撤销桥权限，仅当前本地回环页面可调用原生桥；手机连接前重新读取手机控制授权。
- 将 Appine、安装与 Web 契约拆分为独立 JVM 模块，补充模块边界、交付范围检查与桥接回归测试。
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/39a1aaf8a21db3ba7aac825081794f657ed888ad/tools/appine)。

## v0.1.97 — 2026-12-15

- APK 保留 Appine、Alpine 和 Node.js 26.15.0，移除预装的 npm 包。首次启动或从上一版升级后，请选择稳定版或开发版，联网下载 DSH、npm、pnpm、Koffi 和 Deck 插件组。建议使用 Wi-Fi，预留至少 4 GiB 可用空间，安装期间保持应用在前台。
- 首次安装会为 Web 登记 Deck 桥接、触控和手机控制组件。安装校验通过后才启用新环境，后续启动可复用已安装的版本。
- 修复私有工作区或 DSH 主目录中单文件超过 64 MiB、同步总量超过 512 MiB 时阻断启动的问题。未同步的文件保留在手机原处，运行环境无法使用或覆盖这些文件。外部授权目录的限制保持不变。
- 仅支持 arm64-v8a。部分设备切到后台后长任务仍可能停滞，请保持前台运行。
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/aeafbf6e2ae050d0afc5418ad50ce35af7bfe0e2/tools/appine)。

## v0.1.96 — 2026-12-15

- 修复升级时私有工作区或 DSH 主目录超过 4096 个文件导致 Web 无法启动的问题。每个私有目录最多同步 65,536 个文件，分批导入，写回时仅暂存变更内容。单文件 64 MiB、目录总量 512 MiB 及外部授权目录的限制保持不变。
- 私有目录根下的 pnpm 和 npm 下载缓存、链接和特殊文件保留在原处，不导入运行环境。项目、配置及插件的普通文件继续同步。可直接覆盖安装，无需清除数据。
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/c803f1062a84d81c7c3c1d124fb3831de8bc2933/tools/appine)。

## v0.1.95 — 2026-12-15

- 修复从旧版升级后，应用私有工作区或 DSH 主目录中的符号链接导致“DSH Web host 没能就绪”的问题。启动时跳过这些链接，保留原文件及链接，普通文件正常同步。
- 外部授权目录和运行环境写回仍禁止符号链接。可直接覆盖安装，无需清除数据或重置配置。
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/2cef373602d9683106e73e42483753a372a6c5d7/tools/appine)。

## v0.1.94 — 2026-12-15

- 单 APK 内置 Appine、Alpine 3.22.7、Node.js 26.15.0、DSH 0.2.2-rc.5 和 Koffi 3.1.3。终端与 DSH 使用同一运行时。
- 首次启动会导入新环境，请预留至少 4 GiB 空间。升级保留旧运行目录和项目数据，旧环境中自行安装的软件及配置不会自动导入。
- 部分机型切到后台时长任务仍可能停滞，重要任务请保持前台运行。仅支持 arm64-v8a。
- Deck 自本版起使用 AGPLv3，第三方组件保留原许可。[对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/26f7cc852ac300932d89d370b32647d106f27a77/tools/appine)。


- 删掉 `deck-web.yml` 里 `- id: hmr / disabled: true` 这条 Deck 私有覆盖，直接用 DSH 默认：`dsh-base` 在带 `profileContext` 的 Web profile 里开启 HMR（`root: []`，只监听 profile 配置与 patch）。
- 效果：插件页里的启用/停用/更新、profile patch 改动会热重组生效，不用重启整个 DSH 宿主；文件监听开销沿用上游默认，不扫描模块源码。

## v0.1.93 — 2026-12-14

- 修环境面板的 `无法读取 Git 信息：Deck sandbox [argv] expected bash -c or an interactive Bash terminal`：沙箱执行面不再只放行 `bash -c`，宿主通过 sandbox provider 启动的任意程序（`git`、`gh`……）都用原来的 argv 在同一个 Alpine 视图里执行，工作区绑定与权限模式不变；`danger-full-access` 的一次性审批仍然只对 `bash -c` 生效。

- Deck 只认一个组合包 `dsh-deck-bridge`：首启把它装进 runtime 并登记到 Web profile，之后插件的安装、更新、启停都由 DSH 插件页完成，APP 不再追踪 bridge/touch/phone 的版本，也不再在更新弹窗里列插件。
- 组合包内部按 DSH 官方 bundle 机制组装：`dependencies` + `bundleDependencies` + `cordis.patch.yml` 插入三行，插件列表只出现一个「DSH Deck」，详情里可以逐行启停。三个插件仍是独立仓库、独立版本。
- 删掉 APP 内置的 `deck-phone-sessions.mjs` 静态手机工具：phone 能力只由 `dsh-deck-phone` 插件提供给 agent，APP 只暴露本机 MCP 端点与 `DECK_PHONE_*` 环境变量。
- 壳子不再按 `dsh-deck-touch` 判断导航：`window.DeckShellNav` 存在就交给页面处理，不存在就静默忽略，移除「内部导航插件未加载」「导航插件出错」两条提示。

## v0.1.92 — 2026-12-12

- 修代码评审页的 `env: 'gh': Permission denied`：宿主上的 `deck-alpine-tools.sh` 现在给 libabwrap 设置 `DECK_MUSL_MODE`，
  这样 guest 里的 `env` 去 exec `gh` 时会改写成经 `/deck/ld-musl` 启动，而不是被 Landlock 的 EXECUTE 限制拦住；
  guest 里仍然 unset 这个变量，工具看不到它。
- 宿主侧工具入口改成通用方案：不再逐个登记工具，guest PATH 里的可执行项全部经 `deck-alpine-tools.sh` 暴露给宿主（`git`、`gh`、`glab`……），装进镜像就能用，不再出现 `command "git" was not found on PATH` 这类逐项缺失；调用方在任一工作区时按它的目录绑定。

## v0.1.91 — 2026-12-12

- 修沙箱任务额度：`RLIMIT_NPROC` 按整个 App 身份计数，之前只给「当前已有 + 128」，`gh` 这类 Go 程序一次开几十个线程就会在 `pthread_create` 上 `EAGAIN` 直接 abort（`gh auth login`、`gh auth token`、`git push`、git 的 threaded lstat 都会因此崩）。
- 现在每个沙箱命令按「已有 + 512」且不少于 1024 个任务设置上限（仍然有上限，不是无限），宿主侧 gh/glab shim 与 `AlpineRunner` 同步。

## v0.1.90 — 2026-12-12

- 代码评审页（`dsh-experimental-forge-github` / `dsh-forge-gitlab`）重新能在宿主上找到 `gh` / `glab`：只把这两个命令挂进宿主 PATH，经 `deck-alpine-tools.sh` 进同一个 Alpine 沙箱视图，不再恢复整目录 `alpine-bin`。
- 这个宿主工具入口按调用方的工作区动态绑定 cwd、注入 DNS，不再因为「工作目录不在宿主启动工作区」而拒绝；也因此不会再出现 0.1.87 那句旧报错。
- `gh`/`glab` 凭据收敛成一份：`files/sandbox/gh` 挂在 `/deck/gh`，终端、agent 的 bash、宿主上的 forge 插件共用 `GH_CONFIG_DIR`；终端登录一次，`gh auth setup-git` 写的 `gitconfig` 也落在同一目录。
- 修复 0.1.89 去掉 `alpine-bin` 后代码评审页只能显示陈旧错误的回归。

## v0.1.55

- 系统分享的文件进入选定会话的输入框草稿。修复 Android 附件保存失败。
- Load updated Deck plugins from the DSH web profile after a restart.
- Edit or export the DSH configuration from the Bridge settings dialog.
- Enable volume-key screen-off during DSH web phone-control tasks.
- Start the DSH composer’s microphone by holding the floating phone preview.
- Open the DeepSeek sign-in page in one in-app browser tab.

## v0.1.54

- Share files into DSH Deck from Android apps and choose which workspace receives them.
- Download the DSH runtime on first launch and switch between npm channels from settings.
- Use the on-device search and terminal with the updated Android runtime.
- Use DSH's native OpenCode Go provider.
- Use the DeepSeek Harness mark across the Android app and desktop task desk.
- Install the latest `dsh-deck-bridge` and `dsh-deck-touch` packages from npm with the DSH runtime. Mnemon is available from the DSH Plugins page.

## v0.1.53 — 2026-11-30

First public release as **DSH Deck**, rebranded from Mika.

- Android package and applicationId renamed to `com.meixu6693.dshdeck`;
  the app installs alongside the old Mika build.
- All code, assets, native launcher, docs and tooling renamed from
  `mika` to `deck`; the AIDL interface is now `IDeckShell`.
- The bundled DSH settings plugin is now **dsh-deck-bridge**; touch
  navigation lives in **dsh-deck-touch**.
- The app's MCP server identifies itself as **dsh-deck-mcp**.
- Display name **DSH Deck**, publisher **MeiXu6693**.
- README, NOTICE, docs and CI updated for the new name; upstream Mika
  attribution is kept in NOTICE (Apache-2.0).
- Brand artwork (launcher icon, splash art, README media) is still the
  original Mika artwork and will be replaced separately.

## Earlier history

Releases up to `v0.1.52-harness.1` were published as Mika. See the
[upstream project](https://github.com/wangzan101/Mika) for the original
changelog.
