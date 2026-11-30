# Android 侧 grep/glob：纯 JS、零 spawn

> 对应 `HANDOFF-android-search.md` 的 A 项。设备：25053RP5CC（violin，`192.168.82.95:34019`），
> App 0.1.52，DSH `0.2.3-alpha.3`。

## 1. 为什么不能用内置 tool-fs-search

DSH 的 `grep` / `glob` 由 `@deepseek-ai/dsh-tool-fs-search` 提供，内部通过 `ctx.subprocess` 启动
打包的 `@vscode/ripgrep-linux-x64/bin/rg`。RedMi/25053 上 host 跑在 PRoot 里，实测：

```text
17:11:21.605 grep tool/call path=/root pattern=workspace
17:11:21.609 node / libproot / libdeckrun 全部消失    # PRoot 收掉 tracee
无 tool/result，43199 无监听，页面冻住
```

结论：只要 host 在 PRoot 内 spawn/exec，就会自杀。搜索必须留在 Node 进程内完成。

## 2. 交付物

| 文件 | 作用 |
|---|---|
| `app/src/main/assets/harness/deck-fs-search-core.mjs` | 纯 `node:fs` 搜索核心：glob 编译、遍历、grep 匹配、限额与错误码。无任何外部依赖、无子进程 |
| `app/src/main/assets/harness/deck-fs-search.mjs` | DSH 插件壳：`defineTool` + `ctx.tools.register`，只做参数/结果/渲染 |
| `tools/harness/test-fs-search.mjs` | 宿主单测（不需要设备、不需要 DSH 运行时） |
| `docs/patches/0001-dynamic-port-and-fs-search.patch` | 把两个 mjs 加进 asset 清单、在 `deck-web.yml` 里注册插件 |

## 3. 工具语义

### glob

参数：`pattern`（必填）、`path`（可选，相对 workspace）。

- 支持 `**`、`*`、`?`、`{a,b}`、`[abc]`；其它字符按字面量处理。
- 与内置工具一致：pattern 里没有 `/` 时只匹配 basename（任意深度）。
- 结果是相对 workspace 的 POSIX 路径，按字典序排序。
- 返回 `{ root, paths, truncated, truncatedReason?, scanned:{files,dirs}, skipped[], skippedTotal }`。

### grep

参数：`pattern`（必填，JS 正则）、`path`（可选）、`include`（可选的单条 glob 过滤）。

- 逐行匹配，行号从 1 开始；结果按 `path`、`lineNumber` 排序。
- 返回 `{ root, matches[{path,lineNumber,line}], truncated, truncatedReason?, scanned, skipped[], skippedTotal }`。
- 单行超过 `maxLineBytes` 时只截显示文本，并在末尾加 `…`（不影响匹配本身）。

## 4. 限额与跳过（全部显式）

| 项 | 默认值 | 行为 |
|---|---|---|
| 根目录 | `/workspace` | 越界直接 `FS_ROOT_OUTSIDE_WORKSPACE` |
| 最大深度 | 24 | 超过的目录记 `max-depth` 到 `skipped` |
| 扫描文件/目录上限 | 20000 / 5000 | 达到后返回已有结果并置 `truncated` + `truncatedReason` |
| 单文件大小 | 1 MiB | 跳过并记 `file-too-large` |
| 单行显示 | 400 字节 | 截断显示，附 `…` |
| 匹配上限 | 200 | 置 `truncated` + `maxMatches` |
| 结果上限（glob） | 200 | 置 `truncated` + `maxResults` |
| 超时 | 10s | `FS_TIMEOUT`（不是空结果） |
| 跳过目录 | `.git`、`node_modules`、`.dsh`、`.deck-*` | 记 `excluded-directory` / `deck-internal` |
| 符号链接 | 不跟随 | 记 `symlink`，避免跳出 workspace |

## 5. 错误码

| 错误码 | 触发条件 |
|---|---|
| `FS_ROOT_OUTSIDE_WORKSPACE` | `path` 解析后不在 workspace 内 |
| `FS_PATH_NOT_FOUND` | 起始路径不存在 |
| `FS_NOT_DIRECTORY` | glob 的 `path` 不是目录；grep 的 `path` 既不是文件也不是目录 |
| `FS_INVALID_GLOB` | 空/过长/绝对/含 `..`/括号不配对/编译失败 |
| `FS_INVALID_REGEX` | 空/过长/JS 正则编译失败 |
| `FS_TIMEOUT` | 超过 `timeoutMs` |

这些错误直接作为工具调用失败抛出，模型与界面都能看到原因；**不会**退化成“没找到”。

## 6. 接线（交给主线）

```bash
cd ~/workspace/DSH Deck
git apply docs/patches/0001-dynamic-port-and-fs-search.patch
bash tools/harness/build-android-candidate.sh --offline --console=plain --no-daemon
```

注意：`deck-web.yml` 底部仍保留 `tool-fs-search: disabled`。新插件注册的是同名 `glob` / `grep`，
若内置工具未禁用，`ctx.tools.register` 会抛错——这是刻意的声张，不是静默覆盖。

## 7. 测试

```bash
node tools/harness/test-fs-search.mjs
DECK_DSH_TOOLS_MODULE=/app/node_modules/@deepseek-ai/dsh-tools/lib/index.js \
  node tools/harness/test-fs-search.mjs --plugin
```

2026-11-29 本机结果：核心 14/14、插件冒烟 14/14；插件冒烟分别对 `/app` 与
`build/x86-runtime/runtime-pack/root` 两份 `dsh-tools` 各跑一次，均通过。

再加一层**运行时**证明：

```bash
node --permission --allow-fs-read='*' --allow-fs-write='*' tools/harness/test-fs-search.mjs
# 14/14 passed
```

Node 权限模型没有开 `--allow-child-process`，整套用例里任何一次 spawn 都会直接 `ERR_ACCESS_DENIED`。
也就是说“零 spawn”不只是源码静态断言，是在禁用子进程的运行时里跑通的。

覆盖点：递归匹配与排序、basename 匹配、跳过目录可见、不跟随符号链接、行号与排序、
`include` 过滤、二进制/超大文件跳过可见、`maxMatches` 截断显式、非法正则/非法 glob/越界路径/超时
四类错误、核心源码零 `child_process`/`spawn`/`execFile`、插件注册与渲染。

## 8. 已知限制

- 不实现 `.gitignore` 语义：只按固定目录名跳过，避免一次搜索里再解析忽略规则。
- 不做多行匹配；`pattern` 里的 `\n` 无意义（逐行匹配）。
- 正则回溯防护靠“时间预算 + 行/文件上限”，不是静态正则分析；超时是显式错误，不是静默截断。
- 只读文本：按 UTF-8 解码，含 NUL 的前 8 KiB 视为二进制并跳过（记 `binary`）。
