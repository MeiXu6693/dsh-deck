# abwrap 路径改写写坏 Go 堆：根因与方案决策

2026-12-14｜目标：把「gh 在沙箱里偶发崩溃」这一类问题一次解决，而不是再补一个工具。
本文只写已复现的事实和可直接对照代码的结论；「待验证」的部分单独标注。

## 1. 现象（已复现）

`gh`（Alpine 镜像里的 Go 程序）在沙箱里约 **7–10%** 的运行会崩溃，退出码 2，报的就是 Go 运行时的堆一致性错误：

```
runtime: marked free object in span 0x77255ecaf8, elemsize=704 freeindex=0
        (bad use of unsafe.Pointer or having race conditions? ...)
fatal error: found bad pointer in Go heap (incorrect use of unsafe or cgo?)
```

复现数据（本机，0.1.93，同一命令重复跑）：

| 场景 | 次数 | 崩溃 |
|---|---|---|
| `gh --version`（不联网、runtime 起来前就结束） | 30 | 0 |
| `gh api repos/…/releases`（串行） | 30 | 2 |
| `gh api user`（8 并发 × 4 轮） | 32 | 2 |
| `gh api` + `GODEBUG=asyncpreemptoff=1` | 30 | 5 |
| `gh api` + `GOMAXPROCS=1` | 30 | 17 |
| `git`/`bash` 等 C 程序循环 | — | 0 |

`asyncpreemptoff` 不解决 ⇒ 不是异步抢占；`GOMAXPROCS=1` 更差 ⇒ 与「线程/栈的分配方式」有关，而不是单纯的并发竞争。
`gh --version` 一次都不崩、`gh api` 才崩，说明问题出在 **runtime 起来之后** 的某类系统调用，而不是启动阶段。

## 2. 根因（对着 abwrap 源码）

abwrap（`dukmu/abwrap-android`，仓库 pin 的 `2134e0b1`，版本 3.0.4）用 ptrace 逐系统调用翻译路径。把虚拟路径换成宿主路径后，它需要把新路径**放进被跟踪进程的内存**：

```c
/* src/tracer.c:361 */
static int write_scratch_path(pid_t pid, abw_regs_t *regs, int arg_index, int slot, const char *host_path) {
    size_t n = strlen(host_path) + 1;
    if (n > PATH_MAX) return -ENAMETOOLONG;
    uintptr_t sp = regs_sp(regs);
    uintptr_t base = (sp - (uintptr_t)(PATH_MAX * 3 + 1024)) & ~(uintptr_t)15;   /* 约 sp - 13 KiB */
    uintptr_t addr = base + (uintptr_t)slot * PATH_MAX;
    int rc = abw_remote_write(pid, addr, host_path, n);        /* 写进被跟踪进程 */
    if (rc != 0) return rc;
    regs_set_arg(regs, arg_index, addr);                       /* 让系统调用去读它 */
    return 0;
}
```

它假设「栈指针下面 13 KiB 一定是可安全使用的空闲栈」，只在路径确实需要改写时才走：

```c
if (strcmp(resolved.host_path, raw_path) != 0) {
    rc = write_scratch_path(pid, regs, arg_index, slot, resolved.host_path);
```

而 guest 的 `/etc`、`/usr`、`/lib` 都是从 `files/sandbox/rootfs/...` bind 到 `/etc`、`/usr` 的，**虚拟路径和宿主路径必然不同**，所以 `open("/etc/ssl/certs/ca-certificates.crt")` 这类调用每次都触发这条「写栈」路径。

为什么 C 程序没事、Go 崩：

- bash/git 的调用发生在**主线程/系统线程**的栈上（Linux 默认 8 MiB），`sp-13 KiB` 落在同一块栈里，安全；
- Go 的 **goroutine 栈是堆上分配的小栈**（初始 2 KiB 起，按需复制增长）。goroutine 里发起的 `open`，`sp` 就在那块小栈里，`sp-13 KiB` 很可能落在**别的 goroutine 栈或堆区**，一次几十字节的路径写入就覆盖掉活对象；
- 于是下一次 GC 扫描报 `marked free object` / `found bad pointer`——正是我们看到的三类崩溃信息。
- `gh --version` 不崩，是因为它读证书/配置发生在 Go runtime 启动后？不是：`--version` 在 runtime 里也只走 loader + 少量路径，崩溃需要「小栈 + 路径改写」同时出现；`api` 每次都会读 CA、config、缓存目录，次数多得多。
- `GOMAXPROCS=1` 更差，与「线程少 → 更多 goroutine 复用同一批小栈、GC 更频繁在同栈上 assist」一致（观察，不是证明）。

**结论：这不是 gh 的 bug，也不是「gh 需要特别处理」；是共享的翻译层把数据写进了不确定可写的地址。**
凡是「调用栈不在主线程大栈上」的运行时都可能中招：Go 的全部程序（gh、glab）、JVM 的虚拟线程、Node 的 worker、Rust async 的 future 栈等。现在只是 gh 把它暴露出来了。

**决定性验证**（待做）：按方案 A 修掉 scratch 后，重跑第 1 节的 30 次循环，期望 0 崩溃；修之前也可加一个临时日志，把写入地址和 `/proc/<pid>/maps` 对照，确认落点不在该 goroutine 的栈 span 里。

## 3. 这一类的全貌：宿主/guest 之间只有 5 处接缝

前四处已经收敛（本次会话的改动），只剩第五处还是「每个程序各自踩坑」：

| # | 接缝 | 现状 |
|---|---|---|
| 1 | 宿主按名字找 guest 工具 | `Toolbox.registerCommands` 已把 guest `PATH` 全量注册进 `alpine-bin`（不再手写清单） |
| 2 | 宿主直接 spawn（forge 的 gh/glab） | `deck-alpine-tools.sh` 已通用：任意 argv、cwd 按 `DECK_ALPINE_ROOT` 绑定、`DECK_MUSL_MODE` |
| 3 | DSH sandbox provider 的 argv 限制 | `shellArgv` 已接受任意程序 argv，`HarnessBashSandbox` 有通用 argv 通道 |
| 4 | 凭据目录 | 统一 `files/sandbox/gh` → `/deck/gh`，一份 |
| 5 | **路径翻译（abwrap tracer）** | **本文**：把改写后的路径写进被跟踪进程的 `sp-13 KiB`，对 Heap 栈运行时是随机内存破坏 |

所以最终方案要落在第 5 处，一次改共享层 + 一套回归测试，而不是给 gh 加特判。

## 4. 候选方案

| 方案 | 做法 | 根治? | 改动面 | 风险 |
|---|---|---|---|---|
| **A. 修 abwrap 的 scratch** | 路径改写写到「专用 scratch 映射」而不是栈下；exec 用 fd 传递 | 是 | `libabwrap.so`（仓库内可复现构建）+ 测试 | 需要重建 .so；注入逻辑要覆盖多线程 |
| B. 宿主工具改走常驻 guest 进程 | 宿主 exec 一次进 guest，工具在 guest 内 fork/exec | 否 | 大 | 文件 syscall 仍过 tracer，只是把 exec 风险挪走 |
| C. 换执行模型 | mount namespace 代替 ptrace 翻译 | 是 | 极大 | Android 应用不允许 `unshare` mount ns；rootfs 路径无法做成一致 |

**推荐 A**，并把它拆成三层落地：

- **A1（本次）**：在 exec 停止点用 ptrace 注入一次 `mmap`（匿名、64 KiB），把返回地址存进 trace 状态；`write_scratch_path` 改成写 `scratch_base + slot * PATH_MAX`，slot 按 tid 分配（上限 16，冲突则 fail closed 返回 `-EIO`，绝不回退到写栈）。
- **A2（后续）**：exec 的路径改写改走 `/proc/self/fd/<n>` 或 `execveat(fd, "", AT_EMPTY_PATH)`，彻底不写目标进程内存。
- **A3（可选）**：把 `openat`/`statx` 这类有 dirfd 的系统调用改成 fd 传递，进一步减少 scratch 写入。

配套的**回归测试**（这是防「再回到单点修复」的关键）：

1. 真机：`gh api` 串行 50 次 + 并发 8×5，退出码必须全 0；
2. 真机：`git status`/`git log`/`pnpm` 各 20 次，行为与退出码不变；
3. 真机：`--backend ptrace` 与默认 backend 各跑一遍（覆盖嵌套 seccomp 场景）；
4. 构建：`tools/device-probes/abwrap/build-arm64.sh` 可复现 + 摘要校验（现有 README 的流程）。

## 5. 需要你决策的问题

- **Q1 构建与产物**：`libabwrap.so` 继续以二进制提交进 `jniLibs`（现状），还是改成 **CI 构建**、按可复现摘要校验后再进 APK？后者需要在 release/ci workflow 里加 NDK r27d 构建步骤（约 +10 分钟）。
- **Q2 补丁归属**：改在 `dukmu/abwrap-android` 上游（发 PR，长期维护）还是只在本仓库 `tools/device-probes/abwrap/*.inc` 里打补丁（fork 化、pin 住）？我倾向前者 + 本仓库 pin 修订号。
- **Q3 实现选型**：A1（注入 mmap 建 scratch）我推荐；A2（exec 走 fd）是否这次一起做？A3 先不做。
- **Q4 回归测试落点**：只放 `app/src/androidTest`（需要真机/CI 有设备），还是要一个能在 CI 上跑的 harness（镜像里 `apk add go` 加一个最小 Go 程序，镜像 +约 200 MB）？我倾向「真机测试 + CI 里用现成的 gh 做 30 次循环」——CI 没有镜像/真机，所以 CI 只能跑构建校验，行为回归放真机。
- **Q5 失败策略**：注入 `mmap` 失败或 slot 冲突时，是**拒绝该命令**（`-EIO`，fail closed）还是降级为「不改写、让它读宿主路径失败」？我建议 fail closed 并给出明确错误。
- **Q6 版本节奏**：这个修复合进 0.1.94 单独发（推荐，便于对照「修之前/修之后」的崩溃率），还是与插件重构那一版一起？
- **Q7 我能不能在你机器上跑 NDK 构建**：本机没有 NDK（约 1.5 GB），只能提交 patch + 构建脚本；要么你在本机/CI 构建一次，要么我把 CI 构建步骤写好由 Actions 产出 .so。

## 附：证据摘录

崩溃（`gh api`，30 次里第 21 次）：

```
FAIL#21 rc=2
runtime: marked free object in span 0x77255ecaf8, elemsize=704 freeindex=0
0x4000736000 alloc marked
```

`gh --version` 30 次：0 失败；`GOMAXPROCS=1` 的 `gh api` 30 次：17 失败。
