# WebShell 宿主生命周期（2026-11-30）

DSH Deck 的 DSH Web 宿主（`dsh --profile web`，跑在 PRoot 里）现在只有一个进程级持有者，页面与通知都只是观察者。

## 组件
| 文件 | 职责 |
|---|---|
| `webshell/WebShellHostKeeper.kt` | 唯一启动/关闭宿主的地方；`StateFlow<HostState>`；单飞启动；意外退出自动恢复一次 |
| `webshell/WebShellHost.kt` | 一次宿主进程：`startedAtMs`、`close(CloseReason)`、`awaitExit(): Exit(code, reason, uptimeMs, lastLines)` |
| `webshell/WebShellKeepAliveService.kt` | 前台服务 + 常驻通知，只观察 Keeper 状态；被系统重建没有宿主时立刻停 |
| `webshell/WebShellActivity.kt` | 观察状态、加载 WebView、5s 去抖探活、顶部提示 |
| `webshell/HostHealth.kt` | 去抖计数与退出分类（纯逻辑，可单测） |

## 状态机
```
Stopped --ensureStarted--> Starting --就绪--> Ready
Starting --异常--> Failed        （整页报错，不自动重试）
Ready --意外退出 uptime>=30s--> Starting（自动恢复一次，通知仍是「服务启动中」）
Ready --意外退出 / 第二次退出--> Exited（顶部提示 code + 存活时长，通知停掉）
Ready --stop(Quit/Retry)--> Stopped（静默，无提示）
```

## 探活
- 间隔 5s，连接/读超时各 2s；连续 `HostHealthTracker.FAILURES_TO_DOWN`（3）次失败才算无响应（约 15s）。
- 任意一次成功清零并清掉“没有响应”的提示；宿主真的退出由 `awaitExit()` 给出，探活只兜底“进程还在但不响应”。
- 只在 Activity `STARTED` 时探活；`onResume` 立刻补探一次（`probeNow`），后台不探、不误报。
- 401/403/5xx 都算“监听还在”，只有连接异常/超时才计失败。

## 通知
- 频道 `deck_webshell_host`，IMPORTANCE_LOW，无声、无角标；`setOngoing(true)`、`setShowWhen(false)`、`CATEGORY_SERVICE`。
- 标题：「服务运行中」/「服务启动中」；正文：`webshell_service_running_detail`。文案在 `app/src/main/res/values*/strings_webshell.xml`。
- 生命周期跟宿主，不跟页面：关掉 WebShell 页面而宿主仍在跑时通知保留；`DeckQuit` 会 `Keeper.stop(Quit)` 并停服务。
- 通知权限被拒时照常 `startForeground`（系统隐藏），只记日志。

## 退出分类（`hostExitAction`）
| 情形 | 处置 |
|---|---|
| 我们自己 `close(reason)` | `Expected`：静默 |
| 意外退出且存活 ≥ 30s | `RecoverOnce`：自动重启一次；第二次退出改成提示 |
| 刚启动就退（< 30s） | `Report`：如实提示，避免掩盖运行环境/启动问题 |

## PRoot 内嵌 spawn 守卫
`app/src/main/assets/harness/android-session-publish.cjs` 通过 `--require` 预载，给 `node:child_process` 的
`spawn/exec/execFile/spawnSync/execSync/execFileSync` 加一层：

- `DECK_NESTED_SPAWN=observe`（默认）：只记录，不改变行为；
- `DECK_NESTED_SPAWN=block`：抛 `DECK_NESTED_SPAWN_BLOCKED`，把「宿主被打死」降级成「该工具报错」；
- `DECK_NESTED_SPAWN=allow`：关闭守卫。

记录写到 `DECK_SPAWN_LOG`（默认 `/opt/deck-dsh-home/logs/nested-spawn.log`），一分钟最多 20 行。
对应测试：`node tools/harness/test-nested-spawn-guard.mjs`。

## 验收
`SERIAL=<serial> bash tools/harness/verify-deck-web-host.sh`：

1. 冷启后等 `dsh web ready on ...`（`--port 0` 动态端口）；
2. `dumpsys notification` 里能找到「服务运行中」；
3. `kill -TERM` node：记录退出码，30s 内自动恢复（ready 行数 +1）；
4. 再 `kill -9`：记录 `code=137`，之后不再自动重启（交回用户「重新连接」）。
