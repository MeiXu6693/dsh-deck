# 沙箱工具链设计（重做版）

> 历史记录。下文描述的宿主转发脚本和旧路径方案已退出 Appine 开发版。当前入口及验证方式见 tools/sandbox/README.md。不得按旧方案实施调试。

> 目标：沙箱里能跑 bash / git / python3 / node / npm / pnpm / curl 以及常见 Linux 操作，
> 不靠我们手工维护一堆 bionic 二进制，而是照社区成熟模型（Termux + proot-distro）来。

## 1. 现状

| 层 | 位置 | 提供 | 缺口 |
|---|---|---|---|
| 宿主（bionic） | `jniLibs/libdeckbash|node|python|rg.so` + `sandbox/toolbox/bin` | bash、node、python3、rg、pnpm（zip 解压） | 无 npm CLI、无 git |
| 沙箱（Alpine rootfs + PRoot） | `files/sandbox/rootfs`（Alpine 3.22.7，248 个命令） | git、npm、python3、curl、busybox | **无 node、无 bash、无 rg** |

实际运行方式是「guest + 宿主 bind」：命令已经进 PRoot guest，宿主 toolbox 的 bash/node/python/rg 通过 `-b` 挂到 guest 的 `/opt/deck-harness/bin` 并排在 PATH 最前（只在 harness 模式）。

于是问题变成：**guest 自身不完整**——它有 git/npm/python3 却没有 node/bash/rg，npm 要靠宿主 node 才能跑；换一个入口（比如交互终端不走 harness 模式）就缺工具。用户期望的「常见 Linux 操作」全靠自己 `apk add`。

## 2. 社区怎么做（参考模型）

1. **Termux**：bionic 原生包，`pkg install git nodejs python`。优点零虚拟化开销，缺点所有包要针对 Android 重编，且与 /system 有冲突面。
2. **proot-distro**（Termux 插件）：下载发行版 rootfs，`proot-distro login alpine`，进去就是完整 Linux，`apk add` 装一切。开销来自 PRoot（syscall 拦截），但兼容性最好。
3. **PRoot + 自备 rootfs**：就是我们现在这条路。
4. **Waydroid / QEMU**：完整系统，太重，不适合随 App 分发。

结论：**Dedicated app 内嵌场景，proot-distro 模型是唯一务实解**——rootfs 即真理，软件用发行版包管理器装，我们只负责 PRoot 启动与目录注入。

## 3. 新设计

### 3.1 一条主路径：guest 自足，bind 只做兜底

```
agent 的 bash 工具 / 终端
  → libdeckrun.so（PRoot） -r rootfs -w /workspace
  → guest: /bin/bash -l
  → PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
```

- guest 自己装齐 bash/node/python3/git，不再依赖宿主 bind 才可用。
- `/opt/deck-harness/bin` 的 bind 保留，作为兜底与 Harness 运行时用，不参与用户命令的工具承诺。
- **不再为每条命令单独起一次 PRoot**（0.1.57 的 alpine-bin 方式是 per-command，慢且状态不连续）。
- 交互终端与一次性命令都进同一个 guest 环境。

### 3.2 镜像预装（默认可用）

`apk add --no-cache` 预装到 rootfs：

| 分类 | 包 |
|---|---|
| shell | `bash`、`coreutils`、`findutils`、`tar`、`xz`、`less` |
| 版本控制 | `git`、`openssh-client` |
| 代码评审 | `github-cli`(`gh`)、`glab` |
| 语言 | `python3`、`py3-pip`、`nodejs`、`npm` |
| 搜索 | `ripgrep`、`grep`、`sed`、`awk` |
| 网络 | `curl`、`wget`、`ca-certificates` |

不预装编译链（`gcc`/`make`/`musl-dev` 约 40MB+）；需要时 `apk add build-base`。

### 3.3 环境注入（proot-distro 同款）

| 项 | 值 |
|---|---|
| HOME | `/root`（首个工作区另有 /workspace 挂载） |
| PATH | 见上 |
| LANG | `C.UTF-8` |
| `/etc/resolv.conf` | App 写入，跟随网络设置 |
| `/etc/apk/repositories` | 官方源 + 可选镜像，跟随「更新镜像」设置 |
| TMPDIR | `/tmp`（rootfs 内） |

### 3.4 npm / pnpm 分工（避免两套 store 打架）

| 用途 | 工具 | 运行面 |
|---|---|---|
| 项目依赖（package.json） | pnpm（随包 zip） | 宿主 node |
| 全局命令 / 临时脚本 | npm / npx | guest node |
| 系统工具 | apk | guest |

规则写进设置页说明，不隐式切换。

### 3.5 镜像来源与更新

- rootfs 作为 asset 随 APK 分发（现有做法），版本号写进 `etc/deck-image`。
- 首次启动解压；之后增量修改（apk add）保留在 `files/sandbox/rootfs`。
- 大版本升级：新镜像解压到 `rootfs.new`，成功后原子替换，旧目录保留一份用于回滚。

## 4. 改动清单

| # | 改动 | 位置 |
|---|---|---|
| 1 | rootfs 预装表补齐（bash/nodejs/ripgrep 等） | 镜像构建脚本 |
| 2 | 命令统一走 `bash -l`，去掉 per-command PRoot | `ProcRunner`、`deck-android-bash.mjs` |
| 3 | 注入 resolv.conf / apk 源 / 环境变量 | 新增 SandboxGuest |
| 4 | 设置页展示「沙箱工具」与 apk 网络开关 | 设置 UI |
| 5 | 验收：bash/git/python3/node/npm/pnpm/curl/rg 各跑一条 | androidTest |

## 4.1 落地结果（2026-12-08）

- 镜像：`3.22.7-83320669dd1c`，压缩 62MB / 解开 262MB / 8847 条目（原 47MB，涨 15MB）。
- 新增预装：bash、ripgrep、wget、openssh-client-default（Alpine 里 `openssh-client` 是虚包名，实际包是 `-default`）。
- node 保留在镜像里（musl 版），npm/npx 不再依赖宿主 bind；宿主 bionic node 仍通过 `/opt/deck-harness/bin` 优先。
- 新增 `/usr/local/bin/deck-sandbox`：`info` / `list` / `install <pkg>`。

## 4.2 落地结果（2026-12-11）

- 镜像：`3.22.7-ee484e40b313`，压缩 75,104,440 B / 解开 333,474,456 B / 8849 条目（原 62,384,940 B、8847 条目，涨 12.7 MB）。
- 新增预装：`github-cli`（GitHub CLI `gh` 2.72.0-r6）、`glab`（GitLab CLI 1.58.0-r5），都在 community 仓库，依赖只有 `git` 与 musl。
- 为什么：代码评审页由 `dsh-experimental-forge-github` / `dsh-forge-gitlab` 在**宿主**上 spawn `gh` / `glab`；
  `Toolbox.registerCommands` 会把 guest `/usr/bin` 里可执行的条目软链进 `alpine-bin` 并追加到宿主的 `PATH`，
  所以装进镜像就能被 forge 找到，不用改插件、也不用改 Kotlin。此前两者都不存在，页面只报 `spawn gh EACCES`。
- 认证仍归两个 CLI 自己管（`gh auth login` / `glab auth login`）：forge 插件会把名字含 KEY/TOKEN 的环境变量剔掉。
- 随 `--resolve` 一并带上的点升级：`libffi` 3.8.3-r0、`openssh-client-*` 10.0_p1-r12。

## 4.3 落地结果（2026-12-12，0.1.90 / 0.1.92）

- 0.1.89 删掉 `alpine-bin` 整目录后，宿主上 spawn 的 guest 工具全都找不到（forge 的 `gh`/`glab`、
  环境面板的 `git`），表现为 `spawn gh EACCES`、「无可用安装包」以外的各种 ENOENT。
- 最终做法（0.1.92 起）：不再手写工具清单。`Toolbox.registerCommands` 把 **guest PATH 里所有可执行项**
  软链进 `alpine-bin`，宿主 PATH 只追加这一个目录（原生 toolbox/bin、config/bin、/system/bin 仍在前）；
  任何只在 guest 里存在的命令，宿主按名字就能调到。条目由镜像内容决定，装新工具不用改 Kotlin。
- 入口由 旧版宿主工具转发脚本 经 `libdeckrun` + `libabwrap` + `/deck/ld-musl` 进入与 agent bash 相同的
  Alpine 视图（不用 PRoot）；它运行前给 libabwrap 设 `DECK_MUSL_MODE`（guest 里 unset），否则 guest 再 exec
  自己的工具会被 Landlock 拦成 EACCES。
- shim 按调用方的 cwd 动态绑定：cwd 在任一工作区（`DECK_ALPINE_ROOT` 下）就 bind 该目录并 chdir，否则回落到
  配置的工作区；DNS/时区/网络开关由 `DECK_ALPINE_*` 注入；
  凭据不经环境变量传递：所有 `gh`/`glab` 调用共享 `files/sandbox/gh`，挂到 `/deck/gh` 并设
  `GH_CONFIG_DIR`（终端可写，agent bash 与宿主工具只读），`GIT_CONFIG_GLOBAL` 也落在同一目录。
  agent 的 bash 与终端不走这条入口，但看到的是同一份凭据。

## 5. 已定（2026-12-08）

1. 预装表=第 3.2 节所列，**不含编译链**。
2. `apk add` 网络**跟随「联网」总开关**，不设独立开关。
3. 体积变大可接受（预计 80–100MB）。

## 6. 对外接口：不新增 MCP

agent 现在就有 bash——它走 DSH 的 SandboxBashExecutor，由 `deck-android-bash.mjs` 接到 Deck 的沙箱通道，最终进 PRoot guest。**执行面已经存在，再加一层 MCP 只是把同一条命令包两遍**，还要重新做授权、排队、幂等，违背单一路径。

要补的是**可发现性**，三处：

| 位置 | 内容 | 何时可见 |
|---|---|---|
| runtime context（会话注入） | 三五行：这是 Alpine、`/workspace` 是工作区、装工具用 `apk add`、联网受总开关控制 | 每个会话开头 |
| guest 内 `deck-sandbox` 命令 | `info`（镜像版本/已装工具）、`list`（常用可装工具）、`install <pkg>`（包一层 apk 并把结果写回状态） | agent 随时可查，用户终端也能用 |
| MCP resource（非 tool） | 一份沙箱说明文档，客户端按需拉取 | 需要时 |

实现：[deck-sandbox-context.mjs](file:///home/meixu/workspace/Mika/app/src/main/assets/harness/deck-sandbox-context.mjs) 通过 `systemPrompt.context` 注入（order 20），
内容只讲事实：Alpine、/workspace、`apk add`、`deck-sandbox`、网络跟随用户设置。

这样「有哪些工具/怎么装」是**沙箱自己回答**，不依赖我们写死在提示词里。

后续如果确实需要「安装进度可见/需要用户批准」的结构化安装，再单独加一个 `sandbox_install` 工具；现在不加。

## 镜像内容核对（直接读 tar，不经设备）

```
FOUND    usr/bin/{curl, git, node, npm, python3, rg, ssh, wget}
         /bin/bash（regular file，Alpine 的 bash 不在 usr/bin）
         etc/ssl/certs/ca-certificates.crt（178 KB）
         usr/local/bin/deck（bridge 客户端）
         etc/apk/repositories → v3.22 main + community
TOTAL    8847 entries
```

`etc/resolv.conf` 镜像里**不存在**：联网由运行时写入、断网时写空文件，所以「不联网就不会解析」是默认状态。
APK 内实测：`assets/runtime/rootfs.tar.xz` 62,384,940 B，`assets/sandbox/deck-sandbox` 与 `assets/harness/deck-sandbox-context.mjs` 均在包内。
