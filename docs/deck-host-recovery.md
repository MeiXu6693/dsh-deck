# DSH host 健康恢复与动态端口（设计 + 补丁）

> 对应 `HANDOFF-android-search.md` 的 B 项。设备：25053RP5CC（violin，`192.168.82.95:34019`）。
> 结论先行：**打不开的根因是固定端口 43199 被上一轮残留 host 占着**；设计上改为端口由 DSH 自己分配，
失败必须显式报出来，绝不再有“静默换端口/静默重试”。

## 1. 现场（2026-11-29 18:0x 实测）

- App `com.meixu6693.dshdeck.harness` 0.1.52，前台停在 `WebShellActivity` 的整页报错：
  「DSH Web 访问地址没能就绪 / 进程在打印访问地址前就退出了」。
- 私有目录 `no_backup/dsh-host/logs/startup-*.log` 两次启动都是同一个错：

```text
dshVersion: 0.2.3-alpha.3
StartupError: dsh: startup failed: 2 required plugins did not activate
  webserver (required)  @deepseek-ai/dsh-host-webserver
  Error: listen EADDRINUSE: address already in use 127.0.0.1:43199
```

- 时间线：17:00:04 起的那轮 host（`app → libdeckrun → libproot → node`，node pid 26772）一直活着并占着 43199；
  App 在 17:08:15、17:09:10 又各起一次，都撞端口退出，于是界面上就是“地址没就绪”。
- 旧 host 本身是好的：`adb forward tcp:43198 tcp:43199` 后 curl 返回 401（token 门禁正常）。
- 处置验证：`am force-stop` 后冷启，新 host 起来、43199 恢复监听、页面正常加载既有会话
  （截图 `artifacts/25053-after-restart.png`）。

## 2. 根因

1. `HarnessHost` 用常量 `WEB_PORT = 43199` 启动，端口是硬编码的；上一轮 host 只要没被收掉，
   下一轮必然 `EADDRINUSE`，而且错误发生在 required 插件 `webserver` 激活阶段，进程在打印 token 地址前就退出。
2. `bootHost()`（错误页的「重试」）直接再起一台，没有先关掉 `host` / 清 `sharedHost`，重试只会叠加失败。
3. 界面只拿到「打印地址前就退出」，看不到 `startup-*.log` 里的 `EADDRINUSE`，用户只能靠猜。
4. host 起来之后没有生命周期观察：进程退出后 WebView 还停在最后一帧（“深度求索中”）。
5. 主线的 `watchHost` 用 `getInputStream()` 探活：DSH 对无 token 的 `/` 返回 401，`getInputStream()` 会抛异常，
   于是“监听正常”被误判成“连接已断开”。

## 3. 设计

### 3.1 端口：不固定、不静默回退

- `HarnessHost` 传 `--port 0`：由 DSH 的 webserver 绑一个系统分配的空闲端口，并把它打进
  `dsh web: http://127.0.0.1:<port>/?token=...`。`WebShellHost.ENDPOINT` 本来就是 `:\d+`，不需要改解析。
- 端口**不落盘、不重试到 43199**：绑不上（权限等）就按启动失败报出来，让用户看到真实原因。
- 每次启动的 origin 会变，WebView 的 localStorage（主题/侧栏等 UI 偏好）会按 origin 重置；
  DSH 的会话与工作区是服务端存储（`~/.dsh` 里的 session/workspace），不受影响。
  若主线要求 UI 偏好也延续，再单独做“上一次 origin 的 localStorage 快照迁移”，不要用固定端口去换。

### 3.2 生命周期：退出可见、失败可诊断

- `WebShellHost` 拿到地址后立刻启动退出监听（`process.awaitExit()`），并对外提供
  `awaitExit(): Int`、`exitCodeOrNull()`、`isAlive()`（退出后为 false）。
- 同时保留最近 40 行启动输出（token 打码），失败时通过 `StartFailure.logTail` 交给界面。
- 地址就绪后再做一次真实 HTTP 探测（`probe()`），确认监听可用才去加载 WebView；探测失败就关进程并报错。

### 3.3 重试：先收干净再起

`bootHost()` 开头调用 `closeCurrentHost()`：关掉旧 host、清 `host` / `sharedHost` / `sharedEndpoint`，
再进入启动。这样「重试」永远不会叠加进程，也不会复用死 endpoint。

### 3.4 UI 状态

| 状态 | 触发 | 界面 |
|---|---|---|
| 启动中 | `bootHost()` | 整页“正在启动 WebShell” |
| 失败 | `StartFailure(stage, detail, logTail)` | 整页标题=阶段、正文=原因+日志尾巴、「重试」「关闭」 |
| 断线（进程真的没了） | `WebShellHostKeeper` 的 `awaitExit()` | 顶部提示“连接已断开（code=…、已运行多久）”，「重新连接」重启宿主 |
| 无响应（进程还在） | `watchHost` 每 5s 探活 | 连续 3 次失败才提示；恢复后提示自动消失 |
| 正常 | 地址就绪且探测通过 | WebView 加载 |

## 4. 补丁

| 文件 | 内容 | 状态 |
|---|---|---|
| `WebShellHost.kt` | 退出监听、`probe()`、`logTail`、`StartFailure.logTail` | **已改**（该文件不在交接禁改名单） |
| `docs/patches/0001-dynamic-port-and-fs-search.patch` | `HarnessHost.kt`：删 `WEB_PORT`、`--port 0`、加 fs-search 资源；`deck-web.yml`：注册 `deck-fs-search` | 待主线合并 |
| `docs/patches/0002-webshell-host-lifecycle.patch` | `WebShellActivity.kt`：`closeCurrentHost()`、`failBoot` 带日志尾巴、`watchHost` 用 `responseCode` 探活 | 待主线合并 |

应用顺序：0001 → 0002。`0002` 与主线正在改的 `watchHost`/`awaitExit` 逻辑是叠加关系，不替换其结构。

## 5. 验证

- 设备：`force-stop` → 冷启 → 新 host 链（pid 9056）、43199 监听、DSH 页面加载既有会话（截图见 `artifacts/`）。
- 设备侧确认 `--port 0` 在当前内置版本可用：25053 的
  `no_backup/harness/f7c18e…/node_modules/@deepseek-ai/dsh-host-webserver/lib/index.js` 里明确写着
  “the OS-assigned value when config.port is 0”；`WebShellHost.ENDPOINT` 用 `:\\d+` 解析，端口变化无需改解析。
- 复现补丁效果的设备验证需要重编 APK（`tools/harness/build-android-candidate.sh`），按交接约定由主线做；
  本会话只做只读检查、强停/冷启与截图取证。

## 6. 待确认

- 端口动态化后，若页面确需保留“上次选的工作区”这类 origin 级偏好，需要额外的迁移方案（见 3.1）。
- `watchHost` 每 2s 一次 HTTP 探活：对 43199 是毫秒级开销，可接受；若要省电可放宽到 5s 或改成事件驱动。
  事件驱动版本已经由 `awaitExit()` 提供，`watchHost` 作为“进程还在但不响应”的兜底。

## 7. 2026-11-30 更新：宿主生命周期治理（常驻通知 + 断线误报）

- 宿主改由进程级 `WebShellHostKeeper` 持有，`WebShellActivity` 只是观察者：启动、重连、自动恢复都收在一处，重连不再 `recreate()` 整页。
- 通知跟着宿主走：`WebShellKeepAliveService` 观察宿主状态，就绪时通知栏常驻「服务运行中」，启动中显示「服务启动中」；文案在 `strings_webshell.xml`（13 种语言），点击回到 WebShell。
- 探活去抖：5s 一次、2s 超时、连续 3 次失败才算「无响应」；任何一次成功立刻清掉提示；只在页面 STARTED 时探，回到前台立即补探。
- 退出分类：自己关的不提示；正常跑过 30s 的意外退出自动恢复一次（新端口，同一 WebView 重新加载，DSH 会话在 `~/.dsh` 不丢）；第二次退出或刚起来就退，才如实提示 code 与存活时长。
- `AndroidSandbox.hostKeeper` 单实例字段改为每台宿主各自的局部值：并发启两台时，`close()` 不再借 keeper 线程打断另一台（`deckrun.c` 的 `PR_SET_PDEATHSIG` 会把线程死亡变成宿主 SIGTERM）。
- 新增 PRoot 内嵌 spawn 守卫（`android-session-publish.cjs`，`DECK_NESTED_SPAWN=observe|block|allow`，默认 observe 只记录到 `nested-spawn.log`），用来定位并最终消除「一 spawn 就打死宿主」的路径。
- 细节（状态机、参数、验收项）见 [docs/dev/webshell-host-lifecycle.md](dev/webshell-host-lifecycle.md)。

