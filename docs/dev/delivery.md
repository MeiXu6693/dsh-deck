# 开发任务的输入、验证与交付

## 任务单

每项开发用一个干净工作树。把任务单放在仓库外，交接时由发起人或复核人保留原件。已给出用户需求时，接手者可以据此整理任务单，开工前固定范围。基线填实际的完整提交哈希，由 `git rev-parse HEAD` 取得。下面以安装失败保护为例。

```json
{
  "base": "<40 位基线提交哈希>",
  "files": [
    "app/src/main/java/com/meixu6693/dshdeck/harness/HarnessNpmInstaller.kt",
    "app/src/test/java/com/meixu6693/dshdeck/harness/DshInstallTest.kt"
  ],
  "acceptance": [
    "校验失败或取消安装后，重启仍能使用先前选定的版本",
    "成功安装后仅激活一次，重启复用同一个目录"
  ]
}
```

- 只列具体文件。新增文件要列出，重命名要同时列新旧路径。任务单不包含 shell 命令、凭据或临时例外。确实需要新增范围时，先报告所需路径和原因，再根据用户或复核人确认的范围更新任务单。禁止照着改动结果反填清单。
- 开工前检查工作树，交付前在相同基线上重复以下命令。工具覆盖已提交、已暂存、未暂存及 Git 未忽略的新文件。它不检查 Git 忽略的产物，也不验证业务行为。复核者应使用可信版本的检查器和原任务单。

```bash
git status --short --branch
python3 tools/maintenance/check_scope.py ../task.json
git diff --check
```

检查器向标准输出写 JSON。退出码 0 表示范围内，1 表示存在越界路径，2 表示输入或 Git 状态不可用。输出中的 changed 是全部变更路径，outside 必须为空。存在与任务无关的改动时保留现场，隔离任务后重试。

## 编译边界

| Gradle 模块 | 输入 → 输出 | 允许的项目依赖 |
| --- | --- | --- |
| core | 业务数据、授权、文件句柄 → 业务端口与策略 | 无 |
| appine | 私有 store、命令参数、目录授权 → 进程、终端、受控快照和写回 | core |
| install | APK 清单、下载字节、通道与校验结果 → 受限参数、进度、原子安装记录 | 无 |
| web-contract | 回环地址、健康事件、文件流 → 允许的来源、恢复决策、暂存结果 | 无 |
| app | Android 生命周期、系统权限与网络 → 页面、下载、平台适配和模块组装 | 上述四项 |

上述 JVM 模块的公开类型保留原 Kotlin 包名。查找实现请按 Gradle 模块定位。WebShellActivity 持有页面状态，DeckShellBridge 每次调用读取当前页面权限。禁止缓存页面授权。ShellEndpoint 同时校验 JVM 与 Android 解析结果，ShellProbe 只探测回环服务。新增项目依赖必须同步更新模块契约、边界测试和相应回归。

重置成功后重新进入通道选择页，重置失败显示原始错误。页面授权在导航开始、切换端口、主文档失败、渲染进程退出和 Activity 销毁时失效。仅当前回环页面提交后允许桥调用，排队操作在执行时再次核对同一页面。连接手机助手和授权手机控制是两个独立操作，只有用户切换总开关才能更改控制状态。镜像测试从 APK 中读取同一份安装清单。工作区无法取得可靠的文件变更时间或链接数时，必须重新读取内容。

## 修改位置

一项行为只保留一个实现。下表按职责定位入口，实际写入仍受任务单限制。

| 模块 | 接收 | 返回或负责 | 边界 |
| --- | --- | --- | --- |
| ChannelSetup 和界面 | 用户所选通道 | 就绪、需安装或不可达，安装进度与可恢复错误 | 不拼命令，不写版本记录 |
| DshRegistry | 通道、当前网络配置 | 精确版本、测速排序、校验过 SHA-512 的 npm 压缩包 | 只处理 HTTP 和镜像回退 |
| DshInstall | 精确版本、registry、锁清单及预期摘要 | 匹配判定、包清单、参数数组、解包与自检命令 | 不访问设备，不持久化状态 |
| AppineDshInstaller | 私有 store、新目录、DNS、代理、包与版本 | 进度、验证通过的锁文件摘要，失败抛错 | 只操作候选目录和运行时 DNS，不切换版本 |
| HarnessNpmInstaller | 通道、版本、进度回调 | 仅预取可与基础环境准备并行，串行安装后返回版本 | 取消、摘要错误、自检失败均不得激活 |
| HarnessRuntime 和 DshSelection | store 代次、目录 ID、版本、摘要、通道 | 当前有效选择，原子替换选择文件 | 不匹配的代次不得复用 |
| Web 插件登记脚本 | 下载目录、Web profile | 首次以 npm 来源登记组合包，迁移旧的本地依赖并移开运行时种子 | 保留用户移除操作及自定义来源；插件更新归 DSH 插件页 |
| appine 的 AppineWorkspace | 目录授权、快照与写回 | 变更集、冲突、撤权、配额和恢复 | 私有目录跳过的大文件不得被覆盖，外部目录保持严格限制 |

更新通道时使用 latest 或 alpha 解析精确版本。锁清单只优化精确匹配的安装，不得固定通道。激活时读取设备实际安装结果，使用 npm ci 时还要核对安装前后摘要一致。命令参数逐项传递，安装期间禁止依赖生命周期脚本。网络回退沿用 MirrorRoute，取消立即向上返回。运行环境的身份变化、缓存和工作区数据必须分开处理。

## 文档范围

| 变更 | 维护位置 |
| --- | --- |
| 任务输入输出、验收门槛或模块职责 | 本页。仓库入口规则有变化才改根目录 AGENTS.md |
| 原生库与首次安装清单、上游来源、初始化和摘要校验 | [Appine 构建说明](../../tools/appine/README.md) |
| 手机首次安装时机、随包工具或运行时组成 | [沙箱说明](../../tools/sandbox/README.md) |
| 开发环境或构建命令 | [中文开发入口](README.md)和[英文开发入口](README.en.md)对应段落 |
| 版本发布 | [发版流程](release.md)、本次更新日志及当前版本源码链接。仅流程变化时改发版流程 |

只修内部实现且契约不变时，无需改文档。用户可见行为变化时按受影响的专题最小更新。严禁在文档写入设备地址、身份凭据、私有日志或个人工作路径。

## 验收顺序

1. 用可重复的输入复现旧行为，记录期望值、实际值和失败位置。补正向、失败和恢复测试。仅修改文档时运行文档检查和范围检查。仅修改开发工具时运行工具测试及实际调用。
2. 运行时变更先按 [Appine 构建说明](../../tools/appine/README.md) 准备输入。有本地缓存时优先离线校验。以下命令从仓库根目录执行，任意一项失败就保留日志并修复。可将 Gradle 任务拆开串行执行。

```bash
set -eu
python3 -m unittest discover -s tools/maintenance -v
python3 -m unittest discover -s tools/appine -v
node tools/harness/test-register-bundle.mjs
./gradlew --max-workers=1 --no-parallel :core:test :appine:test :install:test :web-contract:test :app:testDebugUnitTest
./gradlew -PdevInstall --max-workers=1 --no-parallel :app:assembleDebug :app:assembleDebugAndroidTest
python3 tools/appine/verify-apk.py app/build/outputs/apk/debug/app-debug.apk
sha256sum app/build/outputs/apk/debug/*.apk app/build/outputs/apk/androidTest/debug/*.apk
```

3. 涉及手机行为时，在授权设备核对序列号、包名、签名和摘要。使用同一提交生成的开发包及测试包。正式包为 com.meixu6693.dshdeck，开发包追加 .dev，配套测试包追加 .dev.test。没有指定设备或安装授权时，保留可运行的产物，并明确列出待验收项。
4. 从选择通道开始，观察实际下载、校验、进入 Web、重启复用及故障恢复。只在首次登记的测试 profile 上检查默认插件。逐项运行下列仪器测试，核对每项都有成功结果。仪器测试会停止开发版进程，最后重新打开开发版确认页面。不得替用户确认条款或越权测试。

```bash
set -eu
: "${ANDROID_SERIAL:?请指定已授权的测试设备}"
suite=com.meixu6693.dshdeck.cap.sandbox.AppineRuntimeDeviceTest
runner=com.meixu6693.dshdeck.dev.test/androidx.test.runner.AndroidJUnitRunner
for method in installedNpmExecLoadsWebWithoutWorkspaceSync dshKoffiAndTargetDirectoryArePresent offlineToolVersions installedDshConfigurations downloadedDeckBundleIsRegisteredInWeb
do
    result=$(adb -s "$ANDROID_SERIAL" shell am instrument -w -e class "$suite#$method" "$runner")
    printf '%s\n' "$method"
    printf '%s\n' "$result" | tr -d '\r' | grep -x 'OK (1 test)'
done
```

5. 涉及工作区时，额外验证超限文件保留、同名覆盖拒绝、撤权、冲突、失败恢复。涉及通道时记录实际通道与版本，不把一个通道的结果外推到另一通道。涉及后台行为时分开报告前台和后台结果。涉及真实业务时以有授权的可观察结果为准。
6. 只有明确要求发版才走正式发布。对照同一提交的 CI、标签、签名校验、构建证明、Release 可见性、APK 文件名、大小和 SHA256SUMS。发布与用户设备更新分别验收。

## 交付格式

每个验收条件对应一行。报告和日志放在仓库外，脱敏后提供路径。交接时附完整提交或包含删除清单的可应用变更包。未运行、阻塞和跳过必须如实列明，不计入通过。

```text
基线提交 / 交付提交 / 分支
变更模块 / 实际文件清单 / 范围检查结果
验收条件 | 输入与环境 | 执行命令 | 预期 | 实际 | PASS、FAIL、BLOCKED 或 SKIPPED | 证据路径
构建产物 | 包名版本 | 字节数 | SHA-256 | 签名类型
数据影响 / 回退方法 / 测试包清理结果
未完成项 / 阻塞原因 / 下一条可执行操作
```

功能验收条件全部满足才可报告端到端通过。仅构建成功时写明构建通过。失败后重跑要同时保留失败原因和修复后的结果。
