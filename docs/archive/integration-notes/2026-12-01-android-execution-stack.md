# Deck 在 Android 上的执行栈：问题、证据与选型

> 日期：2026-12-01  
> 范围：Deck（`com.meixu6693.dshdeck`）内 DSH host、bash 工具、文件搜索、终端的执行方式。  
> 结论先行：**放弃 PRoot**。短期走「loader 放 jniLibs + node 直跑 + Android 原生 shell」，长期可评估内嵌 `libnode`。

---

## 1. 问题现象

| 场景 | 现象 | 设备日志 |
|---|---|---|
| 上游 `tool-fs-search` 调 rg | DSH host 消失，插件整体重载，任务显示「DSH 进程在本轮完成前退出」 | `proot info: vpid 1: terminated with signal 11` |
| 换 Termux proot 5.1.107.102 | 同样在第一次 grep 时退出 | 同上，`vpid 1: terminated with signal 11` |

共同点：**host（node）运行在 PRoot 里，PRoot 用 ptrace 追踪它；host 再 `spawn` 子进程时，tracee 被杀。**
这不是 JS 异常，所以没有堆栈；也不是 OOM（没有 `lowmemorykiller` 记录）。

### 已排除

- 不是 Deck 特有的 `libproot.so` 构建问题：换 Termux 官方 proot（同 loader/libtalloc/libandroid-shmem）症状一致。
- 不是 provider 探测路径：去掉 preload、恢复上游 fs-search 后仍复现。
- 不是 rg 本身：单独在设备上跑 `node`（musl loader 直载）再 spawn `rg`，输出 `ripgrep 15.0.0`，一切正常。

---

## 2. 根因：Android 的 exec 模型 + PRoot 的 ptrace 叠加

### 2.1 Android 侧的硬限制

- targetSdk **≥ 29** 的应用进程运行在 `u:r:untrusted_app`，SELinux 只对 **`apk_data_file`（APK 解压出的 native lib）** 授予 `execute_no_trans`；
  应用数据目录（`app_data_file`）与 `memfd` 只有 `execute`，**没有 `execute_no_trans`**，直接 execve 会被拒。
- Deck 的合并 manifest：`android:targetSdkVersion="35"`、`android:extractNativeLibs="true"`。
- 实测：把 musl loader 放在 `files/sandbox/musl/` 执行 → `avc: denied { execute_no_trans } for path=".../files/sandbox/musl/ld-musl-aarch64.so.1"`；
  同一文件挪到 `jniLibs`（`libdeckmusl.so`）后 → `avc: granted { execute }`，node 成功启动 `v24.22.3`。

### 2.2 PRoot 为什么“看起来能用”

PRoot 自己就是 `apk_data_file`（`libproot.so`），它通过 **ptrace** 把 tracee 的系统调用重写，从而执行 app 数据目录里的 ELF（不需要 tracee 自己有 exec 权限）。
代价是：**tracee 的一切都在 ptrace 监督下**；当 host 再 fork/exec 子进程时，PRoot 在 Android 的 SELinux/线程环境下会崩掉 tracee（SIGSEGV，vpid 1）。

两条独立证据：

1. 单独跑（`run-as` + shell 启动）正常，说明 PRoot 机制本身在“非宿主进程”下可用；
2. 作为 host 的启动器时必崩，说明问题在“被 tracee 的是长驻宿主且还要 spawn”这一组合。

### 2.3 abwrap 也不安全

`abwrap 3.0.4` 的 `--backend auto` 说明是 `selective seccomp+ptrace`。实测应用内直跑：

```
host.err: EXIT=159
host.out: Bad system call
```

`159 = 128 + 31` = **SIGSYS**，即 node 在 abwrap 的 seccomp 过滤下被拒。换 `--backend ptrace` 仍未验证，而且它同样是 ptrace 路线，存在和 PRoot 相同的风险。

---

## 3. 可选架构对比

| 方案 | 机制 | 嵌套 spawn | 性能 | 体积 | 结论 |
|---|---|---|---|---|---|
| **PRoot（现状）** | ptrace 重写 syscall | ❌ 崩 | 中 | rootfs 266MB + proot | 淘汰 |
| **A. bionic 用户态直跑** | Termux 式 bionic 二进制，targetSdk ≤ 34 | ✅ | 原生 | node ~100MB + 工具 20–25MB | **短期采用** |
| **B. libnode 内嵌（JNI）** | `libnode.so` 在 App 进程内跑，无 exec | ✅ | 原生 | 与 A 相当 | **长期候选** |
| **C. 真 VM（Podroid）** | QEMU/AVF/UML + Alpine | ✅ | QEMU TCG 慢一个数量级 | VM 2GB 起 | 仅作可选高级能力 |

### 3.1 参考项目（均已核实）

| 项目 | 做法 | 对我们的意义 |
|---|---|---|
| [dsh-mobile-apk](https://github.com/kelai141/dsh-mobile-apk) | `targetSdk = 34`、loader 进 jniLibs、内嵌 Termux 快照、无 proot | **结构最接近 Deck** 的可行实现 |
| [dsh-mobile-apk PR #1708](https://github.com/kelai141/dsh-mobile-apk/pull/1708) | 「按 ABI 分档把 glibc loader 打进 APK」，修复 `EACCES` | 与本次对 `execute_no_trans` 的结论完全一致 |
| [nodejs-mobile](https://nodejs-mobile.github.io/docs/guide/guide-android/building-complex/) | 把 Node 编译为 `libnode.so`，JNI 启动 | 最彻底的无 exec 方案 |
| [Termux](https://github.com/termux/termux-app/issues/5185) | targetSdk 28 保留私有目录 exec；APKLF 方案 | Android 10+ exec 限制的公共课题 |
| [rikkahub-agent](https://github.com/ExTV/rikkahub-agent) | proot 只跑用户命令，宿主原生；可 SSH 连 Podroid | 反证：**宿主不能进 proot** |
| [Podroid](https://github.com/ExTV/Podroid) | 真 Alpine VM（QEMU/AVF/UML） | 可选 VM 后端，GPL-2.0，建议用 SSH 对接而非嵌入 |

---

## 4. 轻量方案（推荐）

### 4.1 组成

1. **host**：musl node 通过 loader（`jniLibs/libdeckmusl.so`）**直接执行**，不经过 proot、不经过 abwrap；
2. **bash 工具**：`/system/bin/sh` + toybox（现状已可用）；
3. **搜索**：静态 `rg`（约 5MB）；
4. **终端**：App 内 pty 桥直接起 `/system/bin/sh`；
5. **路径**：不再使用 `/opt/*` 虚拟挂载，统一使用 app 真实目录（配置由我们生成，可控）；
6. **删掉**：`libproot.so`、`libproot_loader.so`、rootfs、`ProcRunner` 的 proot 分支。

### 4.2 设备实测命令盘点（HONOR NCO-AL00 / Android 12）

```
toybox applets: 196
可用：sh grep find sed awk xargs tar gzip unzip curl diff patch file ps top
      killall nohup ping md5sum sha256sum base64
缺失：node npm rg git python3 perl ruby ssh scp rsync jq nc wget zip
      sqlite3 openssl less vi nano tmux make gcc cc ffmpeg
```

补齐策略：

| 档位 | 内容 | 体积 | 说明 |
|---|---|---|---|
| 必备 | node + npm | ~100MB | DSH host 本体 |
| 小工具包 | rg、git、jq、zip、ssh(dropbear)、nc、sqlite3、openssl、wget | 20–25MB | 静态单文件 |
| 可选重包 | python3、gcc/make、ffmpeg、tmux | 30–80MB | 按需下载 |

### 4.3 会退化的能力

- 没有 `apt/pip`，没有 glibc 工具链；
- 依赖 `python3`/`git`/编译器的插件需要工具包；
- agent 的“Linux 常识”（`/usr/bin`、`/etc`、`apt install`）需要系统提示里显式说明环境。

---

## 5. 实施计划

### 阶段 1：host 直跑（去掉 proot）

- `HarnessHost` 的 argv 从 `libproot.so ... /opt/deck-harness/bin/node` 改为 `libdeckmusl.so <真实路径>/bin/node ...`；
- 配置 yml 里的 `/opt/deck-config/*` 改为真实路径；
- `HarnessBashSandbox` 保持 `/system/bin/sh`；
- 验收：host 能起、`dsh web ready` 打印、WebView 能对话。

### 阶段 2：工具与搜索

- 恢复上游 `tool-fs-search`，rg 走直跑；
- 验收：grep 调用不再导致 host 退出，返回真实匹配。

### 阶段 3：清理

- 删除 `ProcRunner` 的 proot 分支、jniLibs 里的 proot 二进制、rootfs 资产与首启解压；
- 文档、设置页文案同步。

### 阶段 4（可选）：libnode 内嵌

- 评估 nodejs-mobile 的 Node 版本与 DSH 的兼容性；
- 若可行，彻底移除 loader/targetSdk 依赖。

---

## 6. 验收标准

1. 冷启动 host 成功，`dsh web ready` 出现；
2. 连续 20 次 grep 调用，host pid 不变；
3. `rg` 返回正确结果；
4. 终端可起 `/system/bin/sh` 并执行 `ls`；
5. APK 体积相比现状减少（rootfs 与 proot 移除）；
6. 全仓无 `proot` 引用（`p3-verify`）。

---

## 7. 未决问题

- targetSdk 保持 35 时，loader 必须常驻 jniLibs；若要更自由（如直接 exec app 数据目录 ELF），需降到 34——与 Play 政策无关（侧载）。
- `npm install` 的原生模块（`.node`）需要 musl prebuild；现状已如此，不是本次引入。
- 若后续需要 Docker/Python 等重能力，优先加“按需工具包”，其次才是可选的 Podroid SSH 后端。

---

## 8. 关键代码位置

| 文件 | 作用 |
|---|---|
| `app/src/main/java/com/meixu6693/dshdeck/harness/HarnessHost.kt` | host argv、资产拷贝、`--require` 注入 |
| `app/src/main/java/com/meixu6693/dshdeck/cap/sandbox/ProcRunner.kt` | 组装 proot argv/env |
| `app/src/main/java/com/meixu6693/dshdeck/cap/sandbox/AndroidSandbox.kt` | 一次性命令、长驻 host、pty 的启动 |
| `app/src/main/java/com/meixu6693/dshdeck/cap/sandbox/DirectHost.kt` | 直跑启动器（abwrap 路线，当前被 seccomp 阻塞，保留作参考） |
| `app/src/main/java/com/meixu6693/dshdeck/harness/HarnessBashSandbox.kt` | `/system/bin/sh` 通道 |
| `app/src/main/jniLibs/arm64-v8a/` | `libdeckmusl.so`（musl loader）、proot 二进制（待删） |
