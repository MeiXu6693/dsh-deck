# Deck bionic 直跑验收记录（Termux Node / Android arm64）

> 日期：2026-12-01 · 设备：HONOR NCO-AL00（Android 12 / SDK 31 / arm64-v8a）
> 应用：Deck `com.meixu6693.dshdeck` 0.1.53（versionCode 54，debug 签名构建）
> 路线：bionic 直跑（Termux Node + jniLibs 运行时）；musl 直跑保留为对照

## 1. 结论摘要

| 项目 | 结果 | 证据 |
|---|---|---|
| 冷启动 + 官方 Web UI | PASS | `dsh web ready on http://127.0.0.1:<port>`，WebView 显示官方首页；host 进程名 `libnodebionic.so` |
| 原生 addon | PASS | `requireBuiltin("internal/modules/cjs/loader")` 返回真实 internal 模块；SELinux audit 显示 native cache 里的 `require-builtin-android-arm64` 被执行 |
| 一次真实对话 | PASS | 模型经 TLS 返回（`好的，OK` / `OK`），`host-stderr.log` 无 fatal |
| 上游 tool-fs-search ×20 | PASS | 会话 JSONL 断言：20 条 tool 消息、grep 工具调用齐全；命中/空结果与工作区一致；host PID 全程 25984 不变 |
| GNU Bash → Python → 子进程 | PASS | `GNU bash 5.3.20 (aarch64-unknown-linux-android)`、`Python 3.14.10`；CSV→JSON；Python `subprocess` 起 `/system/bin/sh` 返回 `sub-ok` |
| 终端读取同一工作区 | PASS（PTY 层） | node-pty 拉起同一 bash，`cat data2.json` 打印 Python 生成的 JSON；窗口缩放 80×24→100×40、Ctrl-C、exit、重开全部验证（见 §6） |
| JSONL 会话发布语义 | PASS | `renameat2(RENAME_NOREPLACE)`：新目标完整可见、已有目标 `-EEXIST` 不覆盖、并发仅一个成功、中断无半文件（§6） |
| musl 直跑对照 | FAIL | 同一 APK 去掉 bionic 标记后，musl loader 能启动 node，但宿主 `process exited code=159`（SIGSYS，Android seccomp） |
| 交互终端 UI 点击 | 待复验 | 引擎层已通过；UI 点击时手机锁屏/熄屏导致 WebView JS 被冻结，解锁后补一次点击验收 |
| 附件导入/取回、host 崩溃重连 | 未测 | 见 §7；HarmonyOS 拒绝同 uid `kill`，无法注入 host 崩溃 |

## 2. 运行时与打包

- Node：Termux `nodejs-lts 24.22.3` → `libnodebionic.so`；`platform=android`、`arch=arm64`、
  `execPath=<nativeLibraryDir>/libnodebionic.so`（不需要 loader，self-spawn 可用）。
- 依赖闭环（版本与 SHA-256 锁在 `tools/harness/bionic-runtime.json`）：`zlib 1.4`、`libicu 79.1`、`openssl 3.6.5`、
  `c-ares 1.34.9`、`libsqlite 3.54.1-2`、`libc++ 30`；`ripgrep 16.0.0` + `pcre2 10.49` 以 `libdeckrg.so` 随包。
- Android APK 只合并 `lib*.so`：版本化 SONAME（`libz.so.1`、`libcrypto.so.3`、`libicu*.so.79`…）改名打包，
  并用 `tools/harness/elf-replace-needed.py` 原地改写 `DT_NEEDED`/`DT_SONAME`（只缩短，文件大小不变）。
- GNU Bash/CPython：`bash 5.3.20` → `libdeckbash.so`；`python 3.14.10` → `libdeckpython.so` + `libpython3.14.so`；
  `Toolbox.ensure()` 在 `files/sandbox/toolbox/bin` 建 `bash/python3/python/rg` 符号链接（exec 落在 apk_data_file，Android 允许），
  标准库解压到 `toolbox/usr`。
- CA：随包带 Mozilla 根证书，host 环境设 `NODE_EXTRA_CA_CERTS`/`SSL_CERT_FILE`（Termux Node 只认 Termux 私有路径的 CA）。
- `node-pty 1.2.0-beta.15` 的 Android arm64 `pty.node` 由 `tools/harness/build-bionic-nodepty.sh` 用 NDK 编译，
  安装器放进 `node-pty/prebuilds/android-arm64/`；终端 shell 由 `DECK_TERMINAL_BASH` 指向随包 GNU bash。
- 调试包（universal，含 x86 runtime 与 MLKit OCR）约 277 MB；arm64-only 发布包尚未产出。

## 3. 构建 / 测试入口

```bash
tools/harness/build-bionic-runtime.sh          # Node + 依赖闭包 → jniLibs（SHA256 锁 + SONAME 改写 + 闭环检查）
python3 tools/harness/build-bionic-toolbox.py  # GNU bash/CPython 闭包 → jniLibs + assets/toolbox/python3.14.zip
tools/harness/build-bionic-narb.sh             # Android N-API addon（require-builtin + flock/renameat2）→ assets/harness/android
tools/harness/build-bionic-nodepty.sh          # node-pty android-arm64 pty.node → assets/harness/android
tools/harness/build-android-candidate.sh       # APK

tools/device-probes/deck-bionic-probe.sh --launch   # 安装后 nativeLibraryDir / node probe / 冷启动
tools/device-probes/deck-search-20.sh               # 20 轮上游 grep，会话 JSONL 断言工具名/结果/host PID
. build/pty-test.js 见 §6 命令                           # node-pty 输入输出/缩放/Ctrl-C/退出/重开
```

## 4. Android 适配与维护边界

| 适配 | 形态 | 何时需要动 |
|---|---|---|
| `node-addon-require-builtin-android-arm64` | NDK 从上游源码编译的 N-API addon（运行时 probe 能识别 Termux Node 符号） | DSH 升级该 addon 或 Node ABI 变化时重编 |
| `@deepseek-ai/node-addon-system-android-arm64` | 自编 `flock(2)` + `renameat2(RENAME_NOREPLACE)` N-API addon；上游 `flock.js` platform 守卫放宽到 android | DSH 升级该包时 |
| `@vscode/ripgrep-android-arm64` | 平台包 + `bin/rg` → `libdeckrg.so` 符号链接 | 仅当 `@vscode/ripgrep` 解析方式变化 |
| `dsh-session-persistence-jsonl` | 两处 `link(2)` 换成 `renameat2(RENAME_NOREPLACE)`（保留两条发布语义） | 上游改动这两行时；安装器验证缺补丁会拒绝激活 |
| `node-pty` | 只补 `prebuilds/android-arm64/pty.node`，不改 JS | node-pty 版本变化时重编 |
| CA / shellPath | 资产 + 环境变量 | 不需要 |

`HostRuntimePatches.apply()` 在每次 host 启动和每次 npm 安装后幂等执行；`verify()` 检查 addon、pty、rg、补丁是否齐全，
安装器在激活前调用 `verify()`，缺项直接安装失败（已可用版本保留）；host 启动时的失败只记录日志，不阻断已装好的运行时。

## 5. 两个官方 DSH 版本实测

同一 APK（0.1.53 / versionCode 54）、同一 bionic Node 24.22.3、同一份 `libnodebionic.so` 与依赖闭包。

| | `0.2.3-alpha.3` | `0.2.2-rc.5` |
|---|---|---|
| 运行时目录 | `no_backup/harness/3f9c2e1a…` | `no_backup/harness/d78b5e70…` |
| 入口 | Deck 图标冷启动 → `WebShellActivity` | 同一 APK，`am start` 冷启动 |
| host | `libnodebionic.so`，PID 29125/25984 | `libnodebionic.so`，PID 19252（round 1） |
| Web UI | `dsh web ready on http://127.0.0.1:45195` | `dsh web ready on http://127.0.0.1:43507` |
| 真实对话 | PASS | PASS（round 1） |
| 上游 grep | PASS（20 次工具级断言，见 §6） | PASS（单次命中，round 1；20 次工具级复跑待解锁后补） |
| Bash→Python | PASS | PASS（`bash 5.3.20` → `Python 3.14.10`，round 1） |
| 终端 | PTY 层 PASS；UI 待复验 | 未跑（同一 APK/pty 产物，预期一致） |
| 旧会话/配置/工作区 | 保留可读（同一 DSH_HOME，会话列表可见） | 保留可读（同一 DSH_HOME） |

### 5.1 安装链与 host 运行方式（重要）

- **安装链**：`HarnessNpmInstaller` 仍然在 PRoot/Alpine 里用 musl Node 执行 `npm install`（历史路径，未改）；
  它产出的官方包树放进运行时目录，然后由安装器/启动器应用 Android 适配。
- **host 运行**：`DirectHost` 用 bionic Node（`libnodebionic.so`）直接跑同一份包树，`LD_LIBRARY_PATH=nativeLibraryDir`，
  不使用 PRoot。两者版本必须一致，否则 native addon 与 Node ABI 不匹配。
- **本轮版本切换方式**：宿主机 `npm install --ignore-scripts --os=linux --cpu=arm64 --libc=musl` 取得官方包树，
  作为独立运行时目录侧载，只切换 `active` 指针；**没有**驱动 App 内 ChannelSetup 下载界面。正常安装入口的验证仍待补
  （见 §7）。

### 5.2 首个失败点（按修复顺序，均已解决）

1. `CANNOT LINK EXECUTABLE: library "libz.so.1" not found` → 依赖闭包缺失；补 zlib/ICU/OpenSSL/c-ares/sqlite。
2. `cannot find "libcrypto.so" from verneed[0] in DT_NEEDED list` → 只改 NEEDED 未改 SONAME；`elf-replace-needed.py` 同时改 `DT_SONAME`。
3. `host preparation failed: No usable native binding found for node-addon-require-builtin-android-arm64` → 用 NDK 编 addon。
4. `flock is not supported on android-arm64` → 自编 flock addon + 放宽 platform 守卫。
5. `EACCES ... link()`（SELinux 拒绝 app_data_file 的 `link`）→ `renameat2(RENAME_NOREPLACE)`。
6. `unable to get local issuer certificate` → 随包 CA + `NODE_EXTRA_CA_CERTS`。
7. `abwrap: invalid working directory`（直跑没有 abwrap）→ 直跑 bash 用 App 进程内执行（见 §7 边界说明）。

## 6. 证据细节

### 6.1 20 次上游 search（0.2.3）

- 脚本：`tools/device-probes/deck-search-20.sh`；每轮一个 pattern，命中 10 个、空结果 10 个。
- 会话 JSONL 断言（不是模型口述）：`tool_calls_grep=40 total_calls=40 tool_messages=20`，`fixture_hit_present=True`、
  `miss_pattern_present=True`；`host_pid_before=host_pid_after=25984`。
- 命中样例：`notes.md:3`、`sub/nested.txt:1`；空结果 pattern 如 `DECK_MISSING_0001`。

### 6.2 GNU Bash → Python → 子进程（0.2.3）

```text
GNU bash, version 5.3.20(1)-release (aarch64-unknown-linux-android)
Python 3.14.10
[{'id': '1', 'name': 'alpha', 'value': '10'}, {'id': '2', 'name': 'beta', 'value': '20'}]
sub-ok
command -v bash python3 rg → toolbox/bin/{bash,python3,rg}
```

### 6.3 终端（node-pty，PTY 层）

`build/pty-test.js` 用运行时里的 `node-pty` 拉起 `libdeckbash.so -l`，结果：

```json
{"gotFile":true,"size80":false,"size100":false,"ctrlCRecovered":true,"reopenOk":true}
```

（`stty size` 实际输出 `24 80` → `40 100`，脚本里的布尔断言条件写错了，日志已保留：`firstTail` 同时包含
`cat data2.json` 的 JSON、`24 80`、`40 100`、`^C`、重开的 `REOPEN-2`。）**UI 点击验收因手机锁屏未完成**。

### 6.4 JSONL 发布语义（renameat2）

在真实工作区目录（`files/sandbox/work/h-…/default-workspace`）用 `system.node` 的 `renameNoReplace` 实测：

```json
{"newRc":0,"newContent":"A-COMPLETE","tmpGone":true,"existRc":-17,"existContent":"A-COMPLETE","existTmpKept":true,
 "race":[{"rc":0},{"rc":-17}],"raceContentLen":600,"raceContentHead":"oneone","interruptFinalMissing":true}
```

即：新目标一次性完整可见；已有目标 `EEXIST` 不覆盖；两进程并发只有一个成功且内容完整；中断不产生最终文件。
补丁上线后真实会话继续可写（对话正常、无 host 错误）。

## 7. 未通过 / 未测 / 边界

1. **交互终端 UI 点击**：锁屏/熄屏时 WebView 页面 JS 被冻结，CDP 点击超时；PTY 层已验证。解锁后需补一次点击验收。
2. **musl 直跑**：`process exited code=159`（SIGSYS），Android seccomp 拒绝 musl 直跑；维持 PRoot/abwrap 路线。
3. **host 崩溃重连**：HarmonyOS 拒绝同 uid `kill`，无法注入崩溃；仅验证了 `am force-stop` 冷启动后 WebView 重新加载。
4. **附件导入/取回**：本轮未跑（附件 fsync 保持原排期）。
5. **工作区边界**：直跑 bash 以 App uid 在 App 进程内执行（无 abwrap namespace），`read-only` 模式不再有内核级写保护；
   边界由会话 workspace + DSH 审批层约束。这是 bionic 主线的发布阻断项，需要产品决策或轻量沙箱。
6. **正常安装入口**：本轮版本切换走「官方 npm 树 + active 指针」；App 内 ChannelSetup 下载安装未驱动。

## 8. 换线结论（回答三个问题）

1. **同一 APK + 基础运行时实际跑通的官方版本**：`0.2.3-alpha.3`（完整：冷启动/对话/20 次 search/Bash→Python/终端 PTY），
   `0.2.2-rc.5`（冷启动/对话/单次 search/Bash→Python，round 1；20 次工具级复跑待解锁）。
2. **下一次发版要做什么**：只安装官方 `@deepseek-ai/dsh` npm 包（精确版本），Android 适配由安装器幂等应用；
   只有 DSH 升级 `node-addon-require-builtin`/`node-addon-system` 或 Node ABI 变化时才重编 addon；
   `node-pty`/`rg` 平台产物按各自上游版本重编；**不需要重发 APK**（前提是安装器补丁模式仍匹配）。
3. **剩余失败/未测**：终端 UI 点击（锁屏阻塞）、附件链路、host 崩溃重连注入、read-only 内核级写保护、正常安装入口。