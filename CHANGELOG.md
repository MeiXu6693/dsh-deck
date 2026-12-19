# Changelog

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
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/v0.1.103/tools/appine)。

## v0.1.101 — 2026-12-16

- 音量键熄屏改为全局功能：不再要求有任务在运行，只保留一个总开关；关闭后不再监听音量键，画面和系统熄屏超时立即恢复。优先物理熄屏，手机助手不可用时自动使用最低亮度透明遮罩。
- 移除熄屏方案选择和任务相关提示、任务结束强制通知；配套 DSH Deck 插件 0.5.5 同步只保留一个总开关，可在 DSH 插件页更新。
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/v0.1.101/tools/appine)。

## v0.1.100 — 2026-12-16

- 修复运行环境把 npm 镜像和网络代理写入所有命令环境的问题：现在只有首次安装下载时按测速/回退镜像和代理使用，正常的沙箱命令、终端和 DSH 宿主不再覆盖用户自己的 npm registry 或代理配置；升级后自动清理旧运行环境里的 `/etc/profile.d/99-deck-mirrors.sh` 和 `/opt/deck/mirrors.sh`。
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/v0.1.100/tools/appine)。

## v0.1.99 — 2026-12-16

- 修复一键更新在开发或测试包上失败并显示 NotNewer 的问题：区分包名不匹配和版本不新，开发或测试包不再尝试应用内安装正式版，此时一键更新只更新运行时，错误提示改为中文说明。
- 修复 DSH 插件页把 Deck 组合包来源显示为本地 `file:` 路径、导致无法更新的问题：Web profile 改为以 npm 来源登记组合包，旧 profile 启动时自动迁移；运行时里的插件种子移出 `node_modules`，不再遮蔽 profile 中已更新的插件。用户移除插件或自定义来源时保留原选择。
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/v0.1.99/tools/appine)。

## v0.1.98 — 2026-12-16

- 首次选择更新通道后，按设备实测速度选择 Alpine 3.25 镜像，下载并校验 minirootfs，在 Appine 中安装 Node.js 26、Git、gh、ripgrep、Python 等工具，再下载 DSH、Deck 插件组合包、pnpm 和 Koffi。首装界面显示镜像、接收字节、软件包数量与百分比，失败显示实际原因。
- 已在 0.1.97 验证过的运行环境可直接复用，保留原有 DSH 选择；重置运行环境会删除工作区文件并回到通道选择，需重新下载环境。
- 工作区连续快照跳过未变化的宿主文件，文件时间戳或硬链接变化时重新读取并校验；失败、撤权或冲突后恢复全量检查和写回保护。
- Web 页面切换、导航失败或销毁时立即撤销桥权限，仅当前本地回环页面可调用原生桥；手机连接前重新读取手机控制授权。
- 将 Appine、安装与 Web 契约拆分为独立 JVM 模块，补充模块边界、交付范围检查与桥接回归测试。
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/v0.1.98/tools/appine)。

## v0.1.97 — 2026-12-15

- APK 保留 Appine、Alpine 和 Node.js 26.15.0，移除预装的 npm 包。首次启动或从上一版升级后，请选择稳定版或开发版，联网下载 DSH、npm、pnpm、Koffi 和 Deck 插件组。建议使用 Wi-Fi，预留至少 4 GiB 可用空间，安装期间保持应用在前台。
- 首次安装会为 Web 登记 Deck 桥接、触控和手机控制组件。安装校验通过后才启用新环境，后续启动可复用已安装的版本。
- 修复私有工作区或 DSH 主目录中单文件超过 64 MiB、同步总量超过 512 MiB 时阻断启动的问题。未同步的文件保留在手机原处，运行环境无法使用或覆盖这些文件。外部授权目录的限制保持不变。
- 仅支持 arm64-v8a。部分设备切到后台后长任务仍可能停滞，请保持前台运行。
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/v0.1.97/tools/appine)。

## v0.1.96 — 2026-12-15

- 修复升级时私有工作区或 DSH 主目录超过 4096 个文件导致 Web 无法启动的问题。每个私有目录最多同步 65,536 个文件，分批导入，写回时仅暂存变更内容。单文件 64 MiB、目录总量 512 MiB 及外部授权目录的限制保持不变。
- 私有目录根下的 pnpm 和 npm 下载缓存、链接和特殊文件保留在原处，不导入运行环境。项目、配置及插件的普通文件继续同步。可直接覆盖安装，无需清除数据。
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/v0.1.96/tools/appine)。

## v0.1.95 — 2026-12-15

- 修复从旧版升级后，应用私有工作区或 DSH 主目录中的符号链接导致“DSH Web host 没能就绪”的问题。启动时跳过这些链接，保留原文件及链接，普通文件正常同步。
- 外部授权目录和运行环境写回仍禁止符号链接。可直接覆盖安装，无需清除数据或重置配置。
- [对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/v0.1.95/tools/appine)。

## v0.1.94 — 2026-12-15

- 单 APK 内置 Appine、Alpine 3.22.7、Node.js 26.15.0、DSH 0.2.2-rc.5 和 Koffi 3.1.3。终端与 DSH 使用同一运行时。
- 首次启动会导入新环境，请预留至少 4 GiB 空间。升级保留旧运行目录和项目数据，旧环境中自行安装的软件及配置不会自动导入。
- 部分机型切到后台时长任务仍可能停滞，重要任务请保持前台运行。仅支持 arm64-v8a。
- Deck 自本版起使用 AGPLv3，第三方组件保留原许可。[对应源码及构建说明](https://github.com/MeiXu6693/dsh-deck/tree/v0.1.94/tools/appine)。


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
