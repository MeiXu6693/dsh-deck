# DSH Deck 真机验证

此目录保存 2026-11-27 真机验证的源码和调试工具。DSH Deck 项目基准是 `242423d15ef45988cd72457cd34d6c70999a4300`。在 DSH 中使用 `/workspace/DSH Deck` 的 `integration/harness` 分支。

## 当前开发与真机入口

`integration/harness` 的开发副本在 meixu 的 `~/workspace/DSH Deck`。在 meixu 使用 JDK 17、Android SDK 36 和项目锁定的 Gradle 8.11.1 构建。在该机的同一套 ADB 中连接 Redmi，使用手机无线调试页面显示的地址设置 `DECK_ADB_SERIAL`。2026-11-28 下列复测使用 `192.168.43.83:42305`。

2026-11-28 起，Tower 上已有的开发构建和设备记录作为迁移前的备份。下文保留对应时间的验证证据。

Vetro WebView 测试 APK 在 Tower 使用 `docker exec deck-dev bash /src/tools/device-probes/vetro-app/build.sh` 构建，输出位于该容器的 `/tmp/vetro-app-probe/build/Vetro-Probe.apk`。它是独立调试 APK。运行时优先复用 WebView 的缓存，也可将项目官方快照用 ADB 放入测试 APK 的外部文件目录供离线加载。光是快照本地化仍可能从 Vetro 上游读取系统盘数据。Vetro 调试脚本需要 Python 的 `websocket-client` 和转发到本机回环的 WebView DevTools 端口。可通过 `VETRO_DEBUG_PORT` 调整本机端口。测试脚本里的历史设备地址仅用于当时已获授权的 Redmi。

## Harness 宿主恢复测试

在 meixu 的 `~/workspace/DSH Deck` 构建 `com.meixu6693.dshdeck.harness` 调试包。调试签名从 meixu 的 DSH Deck 专用签名目录读取，保留设备上开发包的数据。

```bash
cd ~/workspace/DSH Deck
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ANDROID_HOME=/opt/android-sdk
export GRADLE_USER_HOME="$HOME/.cache/deck/gradle"
export DECK_DEBUG_KEYSTORE="$HOME/.local/share/deck/build-signing/debug.keystore"
toolchain="$HOME/.cache/deck/toolchain"
"$toolchain/gradle-8.11.1/bin/gradle" :app:assembleDebug :app:assembleDebugAndroidTest \
  -PharnessInstall "-PharnessRuntimePublicKey=$(base64 -w0 tools/device-probes/harness-runtime-public.der)" \
  --init-script "$toolchain/debug-signing.init.gradle" --max-workers=2
```

安装两份调试 APK 并运行设备回归。仅在全新安装时将与 APK 公钥匹配的签名运行时放到包的私有缓存 `cache/harness-probe-runtime.zip`。

```bash
: "${DECK_ADB_SERIAL:?使用 meixu 上已连通的 Redmi 序列号}"
pkg=com.meixu6693.dshdeck.harness
main=app/build/outputs/apk/debug/app-debug.apk
tests=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s "$DECK_ADB_SERIAL" install -r "$main"
adb -s "$DECK_ADB_SERIAL" install -r -t "$tests"
adb -s "$DECK_ADB_SERIAL" shell cmd appops set "$pkg" SCHEDULE_EXACT_ALARM allow
DECK_HARNESS_APK_SHA256=$(sha256sum "$main" | cut -d' ' -f1) \
DECK_HARNESS_TEST_APK_SHA256=$(sha256sum "$tests" | cut -d' ' -f1) \
DECK_HARNESS_ABWRAP_SHA256=74bb02324918525baa0cfa537025370761f7b6736b29228a46b4c45c227bec18 \
bash tools/device-probes/run-harness-device-tests.sh /usr/bin/adb
```

测试用 Harness `0.2.2-rc.5` 的官方 `sdk` profile。模型响应由手机上的测试服务提供。测试通过 `session/prompt` 提交请求，由 DSH 的 `schedule_create` 创建任务。Android 通过应用私有套接字向 SDK 宿主读取任务目录和到期时间。宿主使用 DSH 的 `ctx.schedule.catalog()`。宿主应答 `shutdown` 并断开后，测试进程登记 Android 精确闹钟。闹钟唤醒后，SDK 自动恢复定时任务的目标会话。测试核对原会话 ID、项目 skill 内容、重新建立的手机 MCP 调用和该会话的最终回复。

这里的手机工具使用受控测试数据。闹钟回调运行在 Android 测试进程，覆盖宿主重启。正式聊天的入口、进程死亡后由 Android 重建、系统重启恢复、后台屏操作和接管仍需各自验收。

在这个版本中，SDK 用 `session/resume` 恢复目标，并通过 `session.event` 和 `session/wait` 提供执行结果。宿主通过 Cordis 插件调用 DSH 的 Schedule 服务。任务修改使用 DSH 返回的 `updatedAt` 检测并发修改，立即运行保留原计划时间。SDK 自带的定时恢复支持投递到已有会话，创建新目标会话还需要上游会话控制器。

## 2026-11-27 Redmi 宿主恢复结果

在 Redmi 24122RKC7C（Android 17）上，两份已安装 APK 的 SHA-256 均与 Tower 对应产物一致。两轮 `HarnessHostDeviceTest` 各通过 1 项。首轮解包停滞时打开独立调试应用，解包随后继续并完成。复跑沿用已安装的运行时并在 77.784 秒内通过。

Android 登记了 17:45:18 的 `RTC_WAKEUP`，系统计入一次唤醒。DSH 于 17:45:39 将任务投递给原会话。停机后的落盘会话日志依次包含 `schedule_create`、`skill` 和一次手机 MCP 调用，并保存了两轮已完成的记录及定时回复。定时任务收据中的目标 ID 与会话一致。

在同一版本的 ARM64 运行时上，后续验证覆盖宿主套接字、会话枚举、活动会话取消、任务暂停与恢复、并发修改冲突、立即投递和删除。Redmi 的 PRoot 探针验证了同一个应用 UID 可连接 PRoot 内的 Node 进程绑定到私有目录的 Unix 套接字。后续 Android 集成复跑结果见下节。

### 共享 SDK 宿主与聊天接入

独立 Harness 构建默认将聊天任务送到 SDK 宿主。SDK 进程挂载 Android 的工作区目录，DSH 在创建会话时将对应项目或对话目录写入会话头。SDK 的文件写入策略读取这个目录。Android 手机工具按 SDK 会话 ID 取得对应执行上下文，一次聊天运行从首次调用手机工具起持有后台屏使用权，结束后交给下一个会话。执行模型和文件工具的会话仍可并行。

ARM64 受控测试在一个宿主中打开了两个不同目录，拒绝把已有 ID 绑定到另一个目录，并使两次模型执行重叠。两次 MCP 返回各自回到原会话。重启后定时投递、项目 skill、取消、任务立即运行和目录修改也通过。旧 ACP 原型的会话日志留在原工作区，独立构建的新聊天使用共享 SDK 宿主。

2026-11-27 在同一台 Redmi 上原地更新了两个 APK，并核对手机上安装的文件 SHA-256。`HarnessSharedSessionDeviceTest` 通过，耗时 12.147 秒。用受控模型和手机工具验证了 Android 按会话选取手机执行上下文以及排队。随后 `HarnessHostDeviceTest` 通过，耗时 66.108 秒，覆盖 Android 精确闹钟、项目 skill、任务暂停与恢复、立即运行、删除和投递回原会话。

HyperOS 首轮以 `frozen-foreground` 结束测试进程。复跑时在 instrumentation 开始后打开独立调试应用，两项均完成。真实后台屏操作、锁屏和 Android 应用进程被回收后的唤醒仍各需实证。

### 定时任务页面、通知与分享

独立版任务页通过同一个 SDK 宿主读取 DSH 计划，提供暂停、恢复、立即运行和删除。Android 从宿主推导的下一次到期时间登记闹钟。通知关联收据中的会话和消息 ID，区分已投递和本轮已结束。Harness 设置可选后台常驻。默认关闭，SDK 空闲后退出并保留计划唤醒。

定时版两个 APK 在 Redmi 上原地升级并核对文件摘要。`HarnessHostDeviceTest` 耗时 70.735 秒，验证 SDK 停止后由真实 Android 精确闹钟唤起、项目 skill、手机 MCP 重连、计划管理和按收据读取原会话回复。`HarnessSharedSessionDeviceTest` 随后通过，耗时 13.407 秒。定时测试的 Android instrumentation 进程在唤醒期间持续运行，正式前台服务的冷启动、重启后首次解锁和真实接管需要另测。

系统分享复用 DSH Deck 的授权检查与草稿，可在加入时选择新对话、已有对话或某项目中的新对话。能读取的附件保留原文件副本，发送时放入对应工作区。受控 SDK 测试并行送入两个项目，每个请求包含两个文件。DSH 的 `read` 工具读回正确项目中的两个文件，模拟手机工具结果回到对应会话。16 项分享解析、草稿和文件大小档位单元测试通过。

包含分享和常驻设置的第二版 APK 在 Redmi 上原地升级，安装后的摘要与 Tower 构建产物一致。新增文件读取断言的 `HarnessSharedSessionDeviceTest` 耗时 13.334 秒通过，`HarnessHostDeviceTest` 耗时 72.605 秒通过。实际 Android `ACTION_SEND` 打开目标选择框，确认「新对话」后在草稿中验证了原始文字和链接。大附件持续授权、系统多附件发送方和重启后的常驻恢复未覆盖。

另外向调试包写入一次受控的闹钟时间，确认系统登记了生产用 `HarnessAlarmReceiver`。结束调试包主进程后，Android 在到期时为该接收器创建了新进程。该探针覆盖 Android 进程死亡后的广播冷启动。它使用独立的闹钟输入，DSH 投递与目标会话结果由上面的宿主测试核验。

后续附件版在 Redmi 上原地升级，主包和测试包摘要都经过核对。`HarnessShareGrantDeviceTest` 两项真机用例通过，耗时 2.751 秒。独立发送方通过 `ACTION_SEND_MULTIPLE` 将文字、链接和两个有授权的文档送到目标选择框，确认后两份附件与原文在同一条草稿。另一项通过实际 Android 授权验证两条 17 MiB 文件路径。持久授权在草稿阶段不建立副本，临时授权先复制并在授权撤销后仍能导入。两条路径都保留了文件名，并核对所选项目工作区内逐文件的 SHA-256。30 项分享解析、草稿和文件导入单元测试通过。

### 完整 Skill 导入与审阅

2026-11-27 Redmi 安装的 Skill 库从 Android 文件选择器接收 ZIP。生产入口在审阅页列出新增的 `scripts/check`，显示「保存技能」，按返回取消。项目默认使用 `.dsh/skills`，同名且已在 `.agents/skills` 的内容在实际目录审阅修改。全局库位于独立的 DSH 数据目录。[Agent Skills 目录规范](https://agentskills.io/specification)

15 项 JVM 测试通过。Redmi 的 5 项设备回归核对了文件字节、目录和脚本执行位、同名草稿冲突、全局目录替换中断后的恢复、分享及定时投递。定时用例启动后停止 SDK，通过 Android 精确闹钟重开，DSH 重新读到项目技能和手机 MCP，再将结果交回原会话。应用的 PRoot 命令探针运行导入脚本并读取相对路径引用。

同一次回归将 DSH 的 `bash` 结果单独记录为 `BackendUnavailable`。该 Redmi 的 Android 内核未启用 `CONFIG_USER_NS` 或 `CONFIG_SECURITY_LANDLOCK`，DSH 拒绝在 `workspace-write` 下无约束运行。向 `HarnessHostDeviceTest` 传入 `-e requireDshShell true` 时，缺少可用的 DSH shell 后端会使该用例失败。[DSH 进程沙箱](https://deepseek-harness.github.io/deepseek-harness/reference/subsystems/sandbox)

示教沿用 DSH Deck 的记录界面，保留按序的原始动作和最后一次观察到的界面标签。独立版通过 SDK 的 `ctx.llm.prepareCall` 将这些内容送给当前 DSH 模型，模型调用不带工具。确认后才把草稿应用到完整的 DSH skill 目录。Redmi 上用受控页面实际完成录制、暂停与恢复、切换应用、点击、展开原始记录和确认保存。所选 OpenCode Go `deepseek-v4.1-flash` 草稿保留了探针成功后的可见标签。真实支付宝签到、锁屏与操作中断后的恢复另行验收。

同一台 Redmi 的后续 8 项设备测试包括真实后台屏操作和运行时替换前的等待。受控 DSH MCP 在后台屏打开探针页，实际点击按钮，读取完成标签和截图。主屏的设置应用焦点、窗口和任务在全过程保持原样。运行时签名损坏时保留现用版本。

独立的 SDK 冷启动测试在 Redmi 耗时 27.705 秒。先在原会话创建定时任务，停止 SDK，再用宿主控制接口重开。到期时没有聊天运行。手机 MCP 通过生产 `TaskService` 取得执行上下文，调用 `phone_list_apps` 读到 Android 已装应用，并通过 DSH 把最终结果写回同一个会话。模型端使用手机上的受控测试服务。

另在 ARM64 Linux 上验证了 SDK profile 的 `new_once` 目标，分别使用 `0.2.2-rc.5` 和 `0.2.3-alpha.2`。宿主通过 DSH 的会话创建接口持久化保留的会话 ID，原有 SDK 仍负责加载会话和选择模型。停止并重开宿主后，两版均保留目标项目目录，读取原项目的 skill，把受控手机 MCP 的结果写入新目标会话。Redmi 上的通知打开新对话、应用项目绑定和重开续聊另行验证。

同一条 `new_once` 链路额外覆盖 `latest → alpha → latest`。稳定版预约新会话，Alpha 冷启动后创建目标会话并完成任务，切回稳定版后可以重开该会话、核对原目录并读到 Alpha 保存的最终答案与定时收据。这是 ARM64 Linux 上的宿主迁移证据，Android 运行时切换仍使用独立真机门禁。

### 2026-11-28 设备回归与文件隔离探针

Tower 构建了独立版 `0.1.52` 和它的测试 APK。主包在 Redmi 原地升级，手机上安装的 SHA-256 与 Tower 制品一致。后续 ADB 传输中断。Tower 重启 `adb-tools` 后仍无法连接，完整回归等待设备恢复。

Tower 使用 Android NDK r27d 编译了 `abwrap` ARM64 探针，源提交为 `2134e0b1ac571db0bb54b7c6a695686c35d43092`。临时验证包与测试包位于 `deck-dev` 的 `/tmp/deck-abwrap-arm64-probe/`。探针需要在普通 Harness 应用 UID 和 SELinux 域中运行，分别验证 `seccomp` 和 `auto` 后端。用例检查项目文件读写、只读目录保护以及项目外文件经绝对路径和符号链接的访问限制。隔离结果待 Redmi 实测。网络和 IPC 限制仍需单独验证。[abwrap 的安全模型](https://github.com/dukmu/abwrap-android/blob/2134e0b1ac571db0bb54b7c6a695686c35d43092/docs/SECURITY.md)

### meixu 构建迁移与 `abwrap` 实证

2026-11-28 已核对 `integration/harness` 的 Git 提交、索引、103 个改动路径和未跟踪文件摘要。meixu 使用匹配的调试签名独立构建两份 APK，经本机 ADB 在 Redmi 上原地升级并核对安装摘要。定时任务 `new_once` 可交付到同项目的新会话。Android 等到已完成计划的手机工具绑定释放后，能在该会话接着聊天。

Redmi 上的 `abwrap` 探针使用 `untrusted_app_34` 域。`auto` 和 `seccomp` 两项均通过。项目内写入成功，只读文件、项目外绝对路径和符号链接访问均在文件系统检查中受到限制。探针结束后已恢复并核对两份普通验收 APK。临时探针库的 4 KB ELF 对齐触发过 HyperOS 调试警告。普通验收 APK 的 ARM64 ELF LOAD 段均为 16 KB 对齐。

复现入口为 `tools/device-probes/abwrap/build-arm64.sh`。该脚本使用 Android NDK r27d 和固定的 `abwrap` 提交。已在 meixu 构建启用 flexible page size 的探针 APK，并确认 ARM64 ELF LOAD 段均为 16 KB 对齐。设置 `DECK_ABWRAP_PROBE_DIR` 后，在专用调试构建追加 `--init-script tools/device-probes/abwrap/probe.init.gradle`，只在 Redmi 运行 `com.meixu6693.dshdeck.harness.HarnessAbwrapProbe`。Redmi 的对齐版探针通过四项用例，覆盖 `auto` 和 `seccomp` 文件隔离，以及由 DSH Deck 的 `libdeckrun.so` 控制的 IPv4 回环接入和超时后清理子进程。测试后恢复两份普通验收 APK，并核对安装摘要。DSH 的 Bash 接入仍待完成。[Android 16 KB 页大小](https://developer.android.com/guide/practices/page-sizes)

同一轮 Redmi 普通包回归通过 11 项，包含语言确认、Android 分享、宿主、会话和计划。宿主用例报告 `androidProjectScript=Executed` 及 `dshShell=BackendUnavailable`。当前记录用 `DECK_REQUIRE_DSH_SHELL=false` 运行，发布用的严格 Bash 门禁尚未通过。

### Android 受限 Bash 后端（源码已接入，Redmi 门禁待实测）

DSH 仍运行在 PRoot。`deck-sdk.yml` 禁用自带的 `sandbox`/`bash-sandbox`，插入 `deck-android-sandbox.mjs`/`deck-android-bash.mjs`，并把 `tool-bash` 的 `promoteOnTimeout` 设为 `false`（超时杀进程，不转后台）。由它把原生 `bash -c` 包装成 `deck-android-subprocess.mjs` 连接器；连接器经私有 Unix 套接字把请求交给 Android。`HarnessBashSandbox` 用 `HarnessHostControl.sessionCwd` 从持久会话取可信 cwd，再次校验会话与工作区后，在 PRoot 外用 `libdeckrun.so --net off` + `libabwrap.so` 启动 `/system/bin/sh -c`。只绑定当前项目（只读或可写）、`/system`、`/apex`、少量只读 `/dev` 节点、合成 `/proc` 和临时 `/tmp`；环境清空后只给 `PATH`、`HOME`、`TMPDIR`、`LANG`、`SHELL` 和受信的 `DSH_*` 事实。危险全权限 Bash 在 `deck-android-bash.mjs` 中失败关闭。

探针构建脚本 `tools/device-probes/abwrap/build-arm64.sh` 固定 `abwrap` 提交 `2134e0b...` 与 3.0.4 版本。把它产出的 `libabwrap_probe.so` 安装为应用库，产物 `app/src/main/jniLibs/arm64-v8a/libabwrap.so` 的 SHA-256 为 `74bb02324918525baa0cfa537025370761f7b6736b29228a46b4c45c227bec18`：

```bash
ANDROID_NDK_HOME=/opt/android-sdk/ndk/android-ndk-r27d \
DECK_ABWRAP_PROBE_DIR="$HOME/.cache/deck/abwrap-aligned-20261128" \
    bash tools/device-probes/abwrap/build-arm64.sh
install -D -m 755 \
    "$HOME/.cache/deck/abwrap-aligned-20261128/jni/arm64-v8a/libabwrap_probe.so" \
    app/src/main/jniLibs/arm64-v8a/libabwrap.so
```

严格门禁额外要求：

```bash
: "${DECK_HARNESS_ABWRAP_SHA256:?packaged libabwrap.so digest}"
# optional, default 3.0.4
export DECK_HARNESS_ABWRAP_VERSION=3.0.4
export DECK_REQUIRE_DSH_SHELL=true
```

脚本会先核对已安装 APK 摘要，再核对设备 `nativeLibraryDir` 中的 `libabwrap.so` 摘要；`HarnessBashDeviceTest` 覆盖项目 skill 相对引用与随包脚本、读写策略、跨项目/符号链接隔离、合成凭据环境、断网、超时和取消清理。未在 Redmi 上运行前，不得把该组合记为发布通过。

2026-11-28 的 meixu → Redmi 实测记录见 [`docs/integration-notes/2026-11-28-dsh-handoff.md`](../../docs/integration-notes/2026-11-28-dsh-handoff.md)。该轮确认 `libabwrap` 的四项隔离探针通过，但 DSH 在 PRoot 内首次启动 Bash 子进程时宿主被 PRoot 终止，严格 Bash 门禁仍未通过，`latest` 与 `alpha` 均不放行。

### 双渠道预检

2026-11-27 的 npm 渠道为 `latest=0.2.2-rc.5` 和 `alpha=0.2.3-alpha.2`。在 ARM64 Linux 上用隔离的宿主数据执行 `latest → alpha → latest`。稳定版创建两个项目会话及定时任务。Alpha 在宿主重启后读取项目 skill、通过受控 MCP 投递到原会话，并完成两项目各两份附件的读取。切回稳定版后仍能枚举两个会话并按收据读取 Alpha 写入的定时结果。此预检在独立目录运行，手机仍使用已安装的签名运行时。Android 上的双渠道切换、空间不足和安全替换仍待实测。

两个候选构建工作流需要带 `meixu` 标签的自托管 GitHub Actions runner。候选包构建后使用 Redmi 真机记录签名目录需要的兼容证据。

`tools/harness/build-runtime.py` 可以用 `--lock-dir` 读取另一个渠道的精确 npm 依赖锁，使用 `--channel` 和 `--build-info` 记录候选包、版本、大小和摘要。用同一 Alpha 依赖锁和临时测试密钥校验了运行时签名、压缩包摘要及包内依赖锁。测试密钥生成的包只用于本地验证。

设置将独立 APK 更新和 Harness 渠道分开。`tools/harness/sign-release-catalog.py` 在生成签名目录前核对已安装 APK、测试 APK、运行时摘要和实测设备的 ABI/SDK，并要求真机 DSH shell 执行通过。版本转换按源和目标运行时的内容摘要匹配。临时制品签名和缺少有效 shell 证明时的拒绝路径通过。尚无通过该门槛的 Redmi 正式发布组合。

本地 JVM 探针用真实 RSA 签名和应用的运行时安装代码验证了源、目标摘要核对。模拟读取中断后现有运行时和会话文件保留，成功安装只保留新运行时。Android 文件入口和宿主生命周期使用替身。签名目录测试另外覆盖当前 APK 已有兼容运行时，同时还应显示依赖新版 APK 的 `rc.10`，以及 `rc.10` 和 `rc.9` 的版本顺序。

验证迁移时使用发布测试设备，安装源签名运行时，再把目标签名包放在调试应用私有缓存 `harness-probe-migration.zip`。设置 `DECK_REQUIRE_DSH_SHELL=true`、`DECK_VERIFY_RUNTIME_MIGRATION=true` 及目标版本与摘要，运行同一套设备测试。用例在源运行时创建项目会话和任务，停止 SDK，经应用的运行时替换入口安装目标，再等待 Android 唤醒并从目标会话读回原项目 skill、脚本与手机工具结果。将每次成功迁移的测试目录列入发版配置的 `migrationDeviceLogs`，目录记录须与目标 APK、测试 APK、运行时和基准设备 SDK 一致。

### 首次设置与 OpenCode Go

2026-11-27，语言偏好弹窗改为内容区滚动，确认和取消留在独立操作区。Redmi 上的 `LanguagePromptDeviceTest` 使用实际生产入口，依次打开语言偏好、聚焦搜索、输入和触屏确认，检查弹窗关闭并记录确认状态。测试未改变设备原先选定的语言。耗时 3.877 秒通过。

SDK 初始化及已存在会话恢复使用所选 OpenCode Go 主模型。手机上的主模型设为 `deepseek-v4.1-flash`，轻量模型跟随主模型。使用有效订阅完成一条真机聊天，界面返回 `FLASH_OK`，落盘的 DSH 会话也记录了同一个供应商和模型。DSH Deck 通过 DSH 的 `llm-pi-ai/request-headers` 扩展为官方 Go 地址附加会话标识。

## 2026-11-27 来宾实验记录

- Vetro 在 Redmi 上实测可以从快照恢复 Android 15 桌面，前台点击可以打开图库。加前台服务之后，独立测试 App 在后台还能短时间出帧，随后帧与来宾指令计数停滞，来宾 ADB 未就绪。App 内部采样也复现了停滞。
- Wayondroid 开发版加 Android 13 Vanilla 在 Redmi 默认系统设置下启动两次，运行引擎均被系统以 `Trimming phantom processes` 终止。其上游开发版有仅限调试使用的内部控制入口，`wayondroid-phone-probe.py` 复用了这个入口。
- 两仪来宾执行端、配对和涉及其他容器的脚本是历史实验。当前两仪正式版的公开来宾 ADB 入口仍未验证。方向是 DSH Deck 只安装在宿主上。
- Vetro 无界面 Rust 运行器的 Android arm64 交叉编译及嵌入未验证。现行开发沿用 DSH Deck 宿主和 PRoot。
- 通过标准是两轮各 10 分钟，主屏保持在其他 App，来宾持续出新帧并完成点击、输入和读回。两款当前都未通过，其原生嵌入尚未实现。
