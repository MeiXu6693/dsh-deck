# Deck / DSH-Android 执行栈问题调查汇报

> 日期：2026-12-01  
> 设备：HONOR NCO-AL00（Android 12 / SDK 31，arm64，192.168.3.37:5555）  
> 应用：Deck `com.meixu6693.dshdeck`，内嵌 DSH `0.2.3-alpha.3`  
> 配套文档：`docs/integration-notes/2026-12-01-android-execution-stack.md`（选型 ADR）

---

## 0. 摘要

1. **主问题**：DSH 的 `tool-fs-search` 一调用就导致 host 进程消失（任务显示「DSH 进程在本轮完成前退出」）。
2. **根因**：host（node）运行在 PRoot 里，PRoot 依赖 ptrace；host 再 spawn 子进程（rg）时 tracee 被杀（`vpid 1: terminated with signal 11`）。换 Termux 版 PRoot 复现同样问题。
3. **第二层根因**：Deck 的 `targetSdk = 35`，Android 只允许执行 `apk_data_file`（APK 解压出的 native lib），应用数据目录的 ELF 被 SELinux 拒绝（`execute_no_trans`）。PRoot 正是为绕开这一限制而引入的，但代价是 ptrace。
4. **结论**：放弃 PRoot。短期用「loader 放 jniLibs + node 直跑 + Android 原生 shell」；长期可评估内嵌 `libnode`（nodejs-mobile 路线）。
5. **外部验证**：该结论与 `dsh-mobile-apk`（PR #1708）、Termux（#5185 / APKLF）、nodejs-mobile 的做法一致，属于 DSH-on-Android 的公共课题。

---

## 1. 背景与目标

- Deck 是 DSH 的 Android 壳：WebView 显示 DSH Web UI，host 在 App 内以子进程运行。
- 原设计用 PRoot + Alpine rootfs 提供 Linux 环境（`/opt/deck-harness`、`/workspace` 等）。
- 目标：让 agent 的 bash、文件搜索、终端在同一套执行栈里稳定工作，且不再出现「一搜索就整进程退出」。

---

## 2. 问题清单（按发现顺序）

### 2.1 首启 npm 安装链路的 5 个 bug（已修复）

| # | 现象 | 根因 | 处置 |
|---|---|---|---|
| 1 | 点通道直接失败 | 下载 Node 在主线程 → `NetworkOnMainThreadException` | 下载/解压/npm 移到 `Dispatchers.IO` |
| 2 | 解压报 `EISDIR ... /mini` | tar 硬链接被当普通文件写 | 补 `'1'` 硬链接与 pax/GNU 扩展头处理 |
| 3 | `Invalid environment variable name` | 给沙箱 env 传了保留项 `PATH` | 从 npm 环境变量中移除 |
| 4 | 代理端口一变整体失败 | VPN 本地代理拒绝后无兜底 | 直连兜底 + 8 秒熔断（`proxyBroken`） |
| 5 | 进度永远 `0 B / 0 B` | 走代理时响应无 `Content-Length` | total 未知时显示「已下载 X」 |

### 2.2 运行时缺包（已修复）

- `ERR_MODULE_NOT_FOUND: semver` → 手工组装的 arm64 包树不完整；
- `node-addon-require-builtin/.../napi-v9-linux-arm64-musl/require_builtin.node` 缺失 → 宿主 npm 安装必须带 `--libc=musl`，重建后正常。

### 2.3 主问题：搜索一调就崩（未修复，方案已定）

**现象**：agent 调用 `tool-fs-search`（rg）后，界面报「任务已停止：DSH 进程在本轮完成前退出」，插件整体重载。

**关键日志**（Deck 原 PRoot）：

```
proot info: vpid 1: terminated with signal 11
dsh web exited code=0 reason=null uptimeMs=25972
```

**关键日志**（换 Termux PRoot 5.1.107.102 后，去掉 preload）：

```
proot info: vpid 1: terminated with signal 11
```

→ 与 PRoot 构建无关，PRoot 本身在「host 作为 tracee 且再 spawn」时必崩。

### 2.4 界面「连接已断开」/ host 重启

- 观察到：host 退出后 keeper 会重启（插件重新 evaluate、端口变化），WebView 仍指向旧端口，页面显示「连接已断开」。
- 已做的测试期改动：固定测试端口 + 打印未脱敏 endpoint（仅 debug），便于宿主侧直连与 CDP 自动化。

### 2.5 附件写入失败（fsync）

- 用户要求延后到 P2 之后处理，尚未开始。

---

## 3. 我们实际验证过的实验（重点）

| # | 假设 | 方法 | 结果 | 结论 |
|---|---|---|---|---|
| E1 | Deck 的 PRoot 构建有问题 | 用 Termux 官方 proot 5.1.107（proot+loader+libtalloc+libandroid-shmem）替换 | 同样 `vpid 1 … signal 11` | 排除构建因素 |
| E2 | 单独跑 PRoot 可行 | 设备上 `run-as` 手工起 proot → node → spawn rg | `node v24.22.3`、`ripgrep 15.0.0`，正常 | PRoot 只在「非宿主」场景可用 |
| E3 | musl loader 能否直跑 node | `run-as` + `LD_LIBRARY_PATH=... libdeckmusl.so .../bin/node --version` | `v24.22.3`，exit 0 | **直跑可行** |
| E4 | app 数据目录能否 exec | loader 放 `files/sandbox/musl/` | `avc: denied { execute_no_trans }` | targetSdk 35 禁止 |
| E5 | loader 放 jniLibs 能否 exec | `libdeckmusl.so` 打进 jniLibs | `avc: granted { execute }`，node 启动 | **loader 必须进 jniLibs** |
| E6 | abwrap 直跑 host | deckrun + abwrap bind `/opt/*`，loader 直跑 node | 手工：`v24.22.3` exit 0；应用内：`EXIT=159` / `Bad system call` | abwrap seccomp 拦截（SIGSYS），未采用 |
| E7 | abwrap 里能否跑 DSH CLI | 手工 bind 配置目录后跑 `bin.js --profile web` | node 报 `Cannot find module '/opt/deck-config/android-session-publish.cjs'` | 证明 CLI 能执行，只差配置绑定 |
| E8 | Android 自带命令够不够 | `toybox` 计数 + 逐命令 `command -v` | 196 个 applet；`curl/grep/find/sed/awk/tar/unzip/diff/patch` 均在 | 轻量方案可行 |
| E9 | CDP 能否遥控测试 | 固定端口 + 未脱敏 endpoint + `adb forward` + CDP 脚本 | 能发消息、读回结果、判断 host 存活 | 已形成自动化测试手段 |

### 3.1 设备命令盘点（E8 明细）

```
可用：sh grep find sed awk xargs tar gzip unzip curl diff patch file ps top
      killall nohup ping md5sum sha256sum base64
缺失：node npm rg git python3 perl ruby ssh scp rsync jq nc wget zip
      sqlite3 openssl less vi nano tmux make gcc cc ffmpeg
```

补充分档：必备 node(~100MB)；小工具包 20–25MB；可选重包 30–80MB。

### 3.2 测试基础设施（本次新增）

- `files/web-test-port`：debug 构建可把 host 固定到指定端口，便于 `adb forward`；
- `dsh endpoint raw=` 日志（仅 debug）：拿到带 token 的真实地址；
- CDP 驱动脚本：`node drive.mjs <targetId> <text> <waitMs>`，自动输入、发送、等待、读取页面文本。

---

## 4. 开源方案调研

| 项目 | 机制 | 可借鉴 | 不可照搬 |
|---|---|---|---|
| [dsh-mobile-apk](https://github.com/kelai141/dsh-mobile-apk)（1159★） | targetSdk 34；loader 放 jniLibs；内嵌 Termux 快照；无 PRoot | **结构最接近**：host 跑在 App 内 Linux 用户态 | 运行时烤进 APK，升级需重装/刷新十余分钟 |
| [PR #1708](https://github.com/kelai141/dsh-mobile-apk/pull/1708) | 「按 ABI 把 glibc loader 打进 APK」修复 EACCES | 与 E4/E5 结论完全一致 | — |
| [nodejs-mobile](https://nodejs-mobile.github.io/docs/guide/guide-android/building-complex/) | Node 编译为 `libnode.so`，JNI 启动，无 exec | **长期最优**：彻底绕开 exec 限制 | Node 版本受其发布节奏限制 |
| [Termux](https://github.com/termux/termux-app/issues/5185) | targetSdk 28 保留私有目录 exec；APKLF 新方案 | 解释了 targetSdk 与 exec 的关系 | 28 无法长期维持 |
| [rikkahub-agent](https://github.com/ExTV/rikkahub-agent) | proot 仅跑用户命令，agent 原生；SSH 连 Podroid | 反证「宿主不能进 PRoot」 | 它的 proot 方案我们不能照搬到 host |
| [Podroid](https://github.com/ExTV/Podroid)（3949★，GPL-2.0） | 真 Alpine VM（QEMU TCG / AVF / UML） | Docker/LXC 等重能力的可选后端 | QEMU 软件模拟慢、体积大；GPL 不宜嵌入 |
| [sparkles 研究](https://github.com/PetarKirov/sparkles/blob/main/docs/research/android-dev-env/termux-play-store/examples/exec-route.d) | targetSdk ≥ 29 的 exec 路径建模 | 方法论佐证 | — |

---

## 5. 技术结论

1. **PRoot 不能承载 host**：ptrace + Android SELinux 的叠加导致 host 在 spawn 子进程时被 SIGSEGV；
2. **exec 限制是硬约束**：targetSdk ≥ 29 只有 `apk_data_file` 可 `execute_no_trans`；
3. **abwrap 同样不是出路**：其 seccomp 后端直接 SIGSYS，ptrace 后端与 PRoot 同源；
4. **可行路径**：loader 进 jniLibs 直跑 node（B），或内嵌 libnode（C）。

---

## 6. 方案对比与选型

| 方案 | 嵌套 spawn | 性能 | 体积 | 结论 |
|---|---|---|---|---|
| PRoot（现状） | ❌ | 中 | rootfs 266MB + proot | 淘汰 |
| **B. loader + 直跑** | ✅ | 原生 | node ~100MB + 工具 20–25MB | **短期采用** |
| C. libnode 内嵌 | ✅ | 原生 | 与 B 相当 | 长期候选 |
| D. 真 VM（Podroid） | ✅ | QEMU 慢一个量级 | VM 2GB 起 | 可选高级能力 |

---

## 7. 实施计划

| 阶段 | 内容 | 验收 |
|---|---|---|
| 1 | host argv 改为 `libdeckmusl.so <真实路径>/bin/node`；配置路径去掉 `/opt` 虚拟挂载 | `dsh web ready` 出现，能对话 |
| 2 | 恢复上游 `tool-fs-search`，rg 直跑；bash 走 `/system/bin/sh` | 连续 20 次 grep，host pid 不变，结果正确 |
| 3 | 删除 proot 二进制、rootfs、首启解压；文档/设置文案同步 | 全仓无 proot 引用；APK 体积下降 |
| 4（可选） | 评估 nodejs-mobile/libnode | Node 版本与 DSH 兼容性报告 |

---

## 8. 风险与未决问题

1. **targetSdk**：保持 35 则 loader 必须常驻 jniLibs；若要直接 exec 应用数据 ELF 需降到 34（侧载 APK，不受 Play 限制）。
2. **原生模块**：npm 的 `.node` 需 musl prebuild；现状已如此。
3. **能力退化**：无 `apt/pip`；`python/git/编译器` 需工具包；agent 的 Linux 常识需在系统提示中说明。
4. **界面重连**：host 重启后 WebView 仍指旧端口的问题尚未修，建议后续改成事件驱动重载。
5. **附件 fsync**：按用户要求延后到 P2 之后。

---

## 9. 附录：证据与命令

### A. 关键日志原文

```
proot info: vpid 1: terminated with signal 11
dsh web exited code=0 reason=null uptimeMs=25972
avc: denied { execute_no_trans } for path=".../files/sandbox/musl/ld-musl-aarch64.so.1"
avc: granted { execute } for name="ld-musl-aarch64.so.1"
host.err: EXIT=159
host.out: Bad system call
```

### B. 手工验证命令（设备）

```sh
# E3：loader 直跑 node
LD_LIBRARY_PATH=$D/files/sandbox/musl exec $LIB/libdeckmusl.so $R/bin/node --version
# → v24.22.3

# E6：abwrap + loader
$LIB/libdeckrun.so --nice 0 --max-procs 4096 -- $LIB/libabwrap.so --backend auto \
  --state-dir ... --log stderr --quiet --die-with-parent --new-session \
  --ro-bind /system /system --ro-bind /apex /apex --proc /proc --tmpfs /tmp \
  --bind ... /opt/deck-harness --bind ... /opt/deck-musl --ro-bind $LIB /opt/deck-applibs \
  --clearenv --setenv LD_LIBRARY_PATH /opt/deck-musl:/opt/deck-applibs \
  -- /opt/deck-applibs/libdeckmusl.so /opt/deck-harness/bin/node --version
# → v24.22.3, EXIT=0
```

### C. 参考链接

- https://github.com/kelai141/dsh-mobile-apk
- https://github.com/kelai141/dsh-mobile-apk/pull/1708
- https://github.com/termux/termux-app/issues/5185
- https://termux.dev/en/posts/general/2024/11/11/termux-selected-for-nlnet-ngi-mobifree-grant.html
- https://nodejs-mobile.github.io/docs/guide/guide-android/building-complex/
- https://github.com/ExTV/Podroid
- https://github.com/ExTV/rikkahub-agent
- https://github.com/PetarKirov/sparkles/blob/main/docs/research/android-dev-env/termux-play-store/examples/exec-route.d
