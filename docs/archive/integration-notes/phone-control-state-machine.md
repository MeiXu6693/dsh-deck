# 手机操作状态机规范

> 适用：Deck Android 端 HarnessPhoneAccess 处理的所有手机工具调用。
> 证据基线：0.1.87（提交 7cbe19cc3）。本文只描述状态机，不改代码。
> 实现状态说明：现状 = 代码已实现；目标 = 已决定但代码未实现；待核对 = 需读代码确认。
> 本版（v6）已并入五项决策，见 §15。

## 0. 结果类型：五类输出，不是状态

| 类型 | 语义 | 面向模型的表现 |
|---|---|---|
| failure(code) | 本次调用失败，可换策略 | ok:false + error |
| setupRequired(reason) | 归到全局设置提示 | phone_setup_required + 中性文案，reason 只进日志 |
| capabilitySetupRequired(reason) | 同上，附 available/needs | phone_setup_required + 能力清单 |
| pending() | 已发出、无法核实 | phone_execution_unconfirmed |
| instruction | 成功结果附加行动指引 | 成功内容 + instruction 字段 |

Refused(code) 是内部异常，最终表现为 failure(code)。

## 1. 状态维度全集（7 维 + 1 个全局输出标记）

| 维度 | 状态全集 | 语义 |
|---|---|---|
| R 运行 | IDLE / ASSEMBLING / PREPARED / ENDED(done,cancel,failed) | 手机端口是否装配过；IDLE 可再次装配 |
| H 助手 | NONE / BINDING / BOUND / LOST | 内置助手（shell uid）绑定 |
| D 显示 | NONE / CHECKING / WAITING(second_display) / READY(gen) / LOST | 虚拟屏可用性 |
| A 前台 | NONE / TARGET(pkg,user) / INVALID | 受控 App |
| O 观察 | NEED / OBSERVING / OBSERVED(gen) / STALE | 观察契约 |
| U 日志 | CLEAN / SENT / UNCERTAIN | 副作用待核实 |
| C 协作 | FREE / OWNED / OWNED_BY_OTHER / WAITING / PREEMPTED / HANDOFF(waiting,handedOver,failed) | PhoneControl 的本会话投影 |
| G 输出 | G.SETUP(reason) | 不是维度，只在输出侧 |

约定：

- R.PREPARED 只表示装配成功过，不蕴含 H/D/A 此刻就绪（不变量 I5）；
- A.INVALID 表示目标曾成立后被漂移；App 崩溃/回桌面的主动检测仍是未实现；
- C 是全局 PhoneControl 的会话投影，owner/wire 是设备级坐标。

## 2. 全局输出标记 G

### 2.1 进入 G 的来源

| 来源 | 触发 | reason |
|---|---|---|
| G1 | launch/command 缺 shell 通道 | launch_or_command_without_shell |
| G2 | checkConnection 未就绪（含 12 秒首探超时） | not_connected |
| H | BINDING 绑定失败 / 55 秒超时 | not_connected |
| G5 | prepare 未 ready | backend_not_ready:observe / launch / command / action |
| G7 | 重装后仍无 App | retried_no_app_open |
| G7 | 屏缺失（backend 未 ready） | phone_screen_missing |
| G7 | 两次尝试仍断连 | retried_disconnected |

D.WAITING 当前没有超时（决策：不加，见 §15），因此不产生 G.SETUP。若将来加超时，reason 固定为 backend_not_ready:display。

### 2.2 离开 G

```
只有一次调用真正走到 G5 prepare 并成功（H=BOUND 且 D=READY）时，才清 setupPrompt。
G1/G2/G3/G4 短路时不清。run 结束随 run 清理。
```

## 3. 各维度转移表

### 3.1 R 运行

| 当前 | 事件 | 守卫 | 动作 | 目标 + 输出 | 实现 |
|---|---|---|---|---|---|
| IDLE | 手机工具调用 | — | 开始装配 | ASSEMBLING | 现状 |
| ASSEMBLING | prepare 成功 | valid | 记录装配成功（不 gen++） | PREPARED | 现状 |
| ASSEMBLING | prepare 失败 | — | 请求设置提示；清 A/O（目标） | IDLE + G.SETUP(backend_not_ready:*) | 现状（清理为目标） |
| PREPARED | 后续工具调用 | — | 复用端口 | PREPARED | 现状 |
| PREPARED | run 正常结束 | — | 清理（§6） | ENDED(done) | 现状 |
| PREPARED | 取消 | — | 清理（§6） | ENDED(cancel) | 现状 |
| PREPARED | 致命异常 | — | 清理（§6） | ENDED(failed) | 现状 |

结论：单次 prepare 失败回 IDLE，下一次调用可重新装配；ENDED 只由 run 终止产生。

### 3.2 H 助手

| 当前 | 事件 | 守卫 | 动作 | 目标 + 输出 | 实现 |
|---|---|---|---|---|---|
| NONE | 工具调用 | — | readyHelper，上限 55 秒 | BINDING | 现状 |
| BINDING | 绑定成功 | uid 为 2000 或 0 | attachShizuku | BOUND | 现状 |
| BINDING | 超时/失败 | — | 请求设置提示 | NONE + G.SETUP(not_connected) | 现状 |
| BOUND | binder 死/进程重启 | isBinderAlive 为假 | discardHarnessPhone | LOST | 现状 |
| BOUND | 升级（versionCode 变） | 版本守卫 | detachShizuku | LOST | 现状 |
| LOST | 下次工具调用 | — | 重绑 | BINDING | 现状 |

### 3.3 D 显示

| 当前 | 事件 | 守卫 | 动作 | 目标 + 输出 | 实现 |
|---|---|---|---|---|---|
| NONE | prepare | — | bindForHarness(replace) -> connectPhone | CHECKING | 现状 |
| CHECKING | 建屏成功 | dm.getDisplay(id).isValid 且 shell.ownsDisplay(id) | recordWorking、gen++（唯一递增点）、清设置提示 | READY(gen) | 现状 |
| CHECKING | 建屏失败（首次） | — | 重装一次 | CHECKING（重试中） | 现状 |
| CHECKING | 重装仍失败 | — | 放弃本次 | NONE + G.SETUP(backend_not_ready:*) | 现状 |
| CHECKING | 另一 run 占第二块屏 | otherRunHasDisplay | markSecondDisplayFailed、排队 | WAITING(second_display) | 现状 |
| WAITING | display_released | 对方释放 | 继续建屏 | CHECKING | 现状 |
| WAITING | cancel | run 取消 | 放弃等待 | NONE | 现状 |
| WAITING | （无超时） | — | 一直等，由释放事件推进 | WAITING | 决策：保持 |
| READY | display 失效/助手换绑 | oldWorks 为假 | discardHarnessPhone | LOST（触发 §6） | 现状 |
| LOST | 下次工具调用 | — | 重建 | CHECKING | 现状 |

重试成功走 READY(gen)；只有重装仍失败才回 NONE。

### 3.4 A 前台目标

| 当前 | 事件 | 守卫 | 动作 | 目标 + 输出 | 实现 |
|---|---|---|---|---|---|
| NONE | launch 成功且已发出 | — | 记下目标 | TARGET | 现状 |
| NONE | launch 失败/超时 | — | — | NONE + phone_target_unavailable 或 pending | 现状 |
| TARGET | 前台漂移 | foreground 不等于目标 | — | INVALID + phone_target_changed | 现状 |
| TARGET | App 崩溃/回桌面 | — | 无主动检测 | INVALID（下次调用发现） | 未实现 |
| INVALID | 下次 launch/observe | — | 重设或清空 | TARGET 或 NONE | 现状 |

补充：

- 没有「受保护应用」：是否可操作只由权限控制决定，不按包名拦截任何 App。
- launch 发出后最多等 5 秒前台切换；没等到时记录 uncertain 并返回 pending（phone_execution_unconfirmed），不自动重放 launch。随后的一次观察若证明 Android Use 侧没有目标窗口，可清掉 launch 的 uncertain 栅栏（canClearLaunchJournal）；有窗口时必须先在当前窗口观察后再行动。
- 前台判据（A / 目标漂移）：topTaskId → packageOfTask；任务栈重建期间查不到时，回退到无障碍窗口的最上层包名。这个判据只表示“任务在前台”，不等同于 CUA 的 `phone_list_apps.isRunning`：后者要求当前授权屏存在可用的应用窗口，见 §3.4.1。

### 3.4.1 CUA 启动前状态：`phone_list_apps.isRunning`

`isRunning` 不属于 A 维度（A 是已经选中的受控目标），但它是外部 CUA 决定是否调用 `launchApp` 的输入。它只应表示：目标 App 当前在 deck-agent 授权屏上有可用的应用窗口。

| 当前设备状态 | isRunning | CUA 行为 |
|---|---|---|
| 当前屏存在目标包的应用窗口 | true | 视为已打开，不重复 launch |
| 无窗口，但 topTaskId/packageOfTask 仍指向目标（EXITING、进程已死、窗口刚移除） | false | 走 launchApp 重新打开 |
| 当前屏没有目标包窗口 | false | 走 launchApp |

实现：`HarnessPhoneAccess.markForegroundApp` 使用 `ScreenCapture.foregroundWindowPackage()`（无障碍应用窗口的 topPackage）；不再用可回退到陈旧任务的 `foregroundTaskPackage()` 作为 `isRunning` 依据。这样 §11 的“App 崩溃/回桌面”缺口不会在 CUA 启动入口被当成“应用仍在运行”，从而阻止重试。

### 3.5 O 观察

| 当前 | 事件 | 守卫 | 动作 | 目标 + 输出 | 实现 |
|---|---|---|---|---|---|
| NEED | 观察工具 | A 可为 NONE（0.1.81 起） | 读屏 | OBSERVING | 现状 |
| OBSERVING | 可读 | readable | 写 observedGeneration、清 needsObservation | OBSERVED(gen) | 现状 |
| OBSERVING | 空屏且 A=NONE | — | 附加行动指引 | NEED + instruction | 现状 |
| OBSERVED | 动作调用 | gen 相等 | 放行 | NEED | 现状 |
| OBSERVED | gen 变化 | gen 不等 | — | STALE | 现状 |
| STALE | 下一次动作 | — | — | NEED + phone_screen_changed | 现状 |

动作守卫优先级（顺序不可交换）：

```
1) observedGeneration 与当前 gen 不等        -> STALE，返回 phone_screen_changed
2) 当前 gen 与 arrival 不等（本次调用期间屏被重建） -> 返回 phone_screen_changed
3) needsObservation 为真                    -> 返回 phone_screen_changed
4) 全部通过                                 -> 进入分发
```

### 3.6 U 不确定日志

| 当前 | 事件 | 守卫 | 动作 | 目标 + 输出 | 实现 |
|---|---|---|---|---|---|
| CLEAN | 分发前 | — | 写 journal | SENT | 现状 |
| SENT | 核实通过 | 未断连、非歧义、valid | 清 journal、uncertain=false | CLEAN | 现状 |
| SENT | 断连/歧义/取消 | — | recordUncertain | UNCERTAIN + pending | 现状 |
| UNCERTAIN | 非观察调用 | 尚未读回 | — | UNCERTAIN + pending | 现状 |
| UNCERTAIN | 观察成功且可读 | — | 打上“已读回”标记 | UNCERTAIN + instruction：上一步可能已执行，先看当前页面 | 现状 |
| UNCERTAIN | 非观察调用 | 已读回 | 目标：由 agent 自行据当前屏幕判断，不再询问用户 | — | 现状为弹用户确认卡；目标为自动判断 |
| UNCERTAIN | 判断为已执行或无副作用 | — | 清 journal、uncertain=false | CLEAN | 现状（经确认卡）/目标（自动） |
| UNCERTAIN | 判断仍不确定 | — | 保持 | UNCERTAIN + pending，并附“继续观察后再行动” | 目标 |

决策：恢复阶段应由 agent 自己读副屏状态来确认，而不是让用户点“是否确认”。用户确认卡在目标态删除；只有连续读回仍无法判断时，才以 pending 结束本轮（不阻断下一次观察）。

### 3.7 C 协作（PhoneControl 投影）

| 当前 | 事件 | 守卫 | 动作 | 目标 | 实现 |
|---|---|---|---|---|---|
| FREE | claim(wire) | 未暂停且其他 wire 门为 Automatic | 登记 owner | OWNED | 现状 |
| FREE | 其他会话持有 | — | — | OWNED_BY_OTHER | 现状 |
| OWNED | 再次 claim | 同 owner | depth++ | OWNED | 现状 |
| OWNED | releaseHost | depth 归零 | 清 owner | FREE | 现状 |
| OWNED | preempt | — | 只唤醒被抢 wire | PREEMPTED | 现状 |
| PREEMPTED | 重新 claim | 队列轮到自己 | — | WAITING | 现状 |
| WAITING | claim 成功 | 前 owner 释放或 handoff 结束 | 登记 | OWNED | 现状 |
| WAITING | 30 秒超时 | 等待预算耗尽 | — | FREE + phone_unavailable_for_session | 现状 |
| OWNED | openHandoff | — | phase=waiting | HANDOFF(waiting) | 现状 |
| HANDOFF(waiting) | confirmHandoff | — | phase=handedOver，阻断 claim | HANDOFF(handedOver) | 现状 |
| HANDOFF(任意) | failHandoff | — | 记录问题 | HANDOFF(failed) | 现状 |
| HANDOFF(任意) | clearHandoff | — | 原 owner 恢复 | OWNED（无则 FREE） | 现状 |
| OWNED_BY_OTHER | 对方释放 | — | — | FREE | 现状 |

## 4. 工具调用管线：固定短路顺序

### 4.1 现状顺序（等于代码顺序）

```
G1 能力 -> G2 连接 -> G3 目标App -> G4 不确定 -> G5 prepare(H,D) -> G6 观察门槛 -> G7 分发核实
```

| 闸门 | 判定 | 输出 |
|---|---|---|
| G1 | launch/command 需要 shell | capabilitySetupRequired |
| G2 | checkConnection：null 为 12 秒首探超时；false 时按 valid、uncertain 分三支 | phone_unavailable_for_session 或 pending 或 G.SETUP(not_connected) |
| G3 | 非 launch、非 command、非观察，且 A=NONE | no_app_open（此时不知道 D） |
| G4 | 非观察且 uncertain | 未读回则 pending；已读回则进入确认流程（目标：自动判断） |
| G5 | prepare | 未 ready 则 G.SETUP(backend_not_ready:*) |
| G6 | 见 §3.5 三步守卫 | phone_screen_changed |
| G7 | 分发 + 核实 | 见 §4.3 |

### 4.2 掩盖效应（现状，明确登记）

- G3 在 G4 之前：A=NONE 与 UNCERTAIN 同时成立时，模型看到 no_app_open 而不是 pending；
- G2 在 G3 之前：连接未就绪会掩盖目标缺失；
- G2 的 uncertain 判断与 G4 的恢复流程是两处不同判断。

### 4.3 G7 重试语义

```
总尝试次数不超过 2 次（首次 + 最多 1 次重试）。
每次尝试前写 journal；重试默认保留 journal。
例外：首轮 no_app_open 且 backend 已 ready 时，先清 journal 再重装（见 §8.2）。
重试触发仅两类：断连；no_app_open 且 backend ready。
第二次仍失败：断连 -> retried_disconnected；歧义 -> pending；no_app_open -> retried_no_app_open。
分发抛 RemoteException -> phone_connection_lost。
```

## 5. 快照与竞态

| 量 | 写入时机 | 校验 |
|---|---|---|
| arrival | 工具调用入口（进入管线前）取一次 displayGeneration | G6 第二步：与当前 gen 比较，不等说明本次调用期间屏被重建 |
| backend.generation | G5 prepare 返回时 | — |
| observedGeneration | 仅观察可读成功时 | G6 第一步：动作调用时与当前 gen 比较 |
| gen++ | 仅 D 的 CHECKING -> READY（建屏成功） | R 不写 |

## 6. 跨维清理规则

| 触发 | 强制连带 | 说明 | 实现 |
|---|---|---|---|
| H -> LOST | D -> LOST，A -> NONE，O -> NEED | 助手没了 | 现状 |
| D -> LOST | A -> NONE，O -> NEED | 防 A=TARGET 且 D=LOST | 现状 |
| A -> INVALID/NONE | O -> NEED | 旧观察作废 | 现状 |
| O -> STALE | 仅 O | 观察失效不等于连接失效 | 现状 |
| R -> IDLE（prepare 失败） | A -> NONE，O -> NEED；U 保持；C 不变 | 屏不可用，旧目标无意义 | 目标（决策） |
| R -> ENDED(任意) | A=NONE，O=NEED，D=NONE，U=CLEAN，C 释放，G 清 | run 终止 | 现状 |
| C -> PREEMPTED/HANDOFF | 不改 R/H/D/A/O | 协作态不破坏设备态 | 现状 |

## 7. 超时 / 取消 / 终止

| 场景 | 预算 | 结果 | 实现 |
|---|---|---|---|
| 冷启动首探 | FIRST_READY_MS（12 秒） | phone_unavailable_for_session | 现状 |
| 助手绑定/恢复 | HARNESS_RECOVERY_MS（55 秒） | H=NONE + G.SETUP | 现状 |
| 会话占用等待 | TURN_WAIT_MS（30 秒） | phone_unavailable_for_session | 现状 |
| 第二块屏等待 | 无超时 | 一直等，由对方释放推进 | 决策：保持 |
| 工具取消且已发出 | — | U=UNCERTAIN + pending | 现状 |
| run 结束 | — | R=ENDED，按 §6 清理 | 现状 |
| 进程被杀 | — | 各维隐式归零，下次冷启动重建 | 现状 |

终止态：R=ENDED(任意)、C=FREE、U=CLEAN（或随 run 丢弃）。

## 8. 错误分类与恢复

### 8.1 no_app_open 的两个来源

| 来源 | 时机 | 已知 | 输出 |
|---|---|---|---|
| G3 静态前置 | prepare 之前 | 只知道 A=NONE，不知道 D | no_app_open |
| G7 分发回码 | prepare 之后 | 知道 backend 是否 ready | 见 §8.2 |

### 8.2 G7 分支

```
no_app_open 且 backend ready   -> 清 journal，重装一次；仍失败 -> G.SETUP(retried_no_app_open)
no_app_open 且 backend 未 ready -> 写诊断日志 -> G.SETUP(phone_screen_missing)
两次尝试仍断连                 -> G.SETUP(retried_disconnected)
分发抛 RemoteException          -> phone_connection_lost
```

### 8.3 Refused 全表

| 触发点 | code | 维度影响 | U 归属 | 进 G |
|---|---|---|---|---|
| 权限失效 | phone_permission_changed | 无 | 发出前 CLEAN；发出后 SENT 残留 | 否 |
| 断连 | phone_connection_lost | H 可能转 LOST | 同上 | 否 |
| 前台不符 | phone_target_changed | A -> INVALID | 同上 | 否 |
| journal 不可用 | phone_action_journal_unavailable | 无 | CLEAN | 否 |
| App 访问被拒 | phone_permission_denied | 无 | CLEAN | 否 |
| 目标恢复失败 | phone_target_unavailable | A -> NONE | CLEAN | 否 |
| prepare 权限失效 | phone_permission_changed | 无 | CLEAN | 否 |

补充：launch 未在 5 秒内确认会记录 uncertain 并返回 pending；断连或取消也会 pending（见 §3.4）。审批卡片重复点击或卡片晚到时，按「已答复」幂等处理（不报错）。

决策：Refused 抛出时应清 journal，令 U -> CLEAN，避免下一次误判为 UNCERTAIN（目标，待实现）。

### 8.4 恢复矩阵

| 错误码 | 可重试 | 升 G | 恢复动作 |
|---|---|---|---|
| phone_setup_required | 用户修复后 | 是 | 完成内置助手/无障碍/设备所有者设置 |
| phone_unavailable_for_session | 是 | 否 | 立即重试（后台仍在连） |
| no_app_open | 是 | 否 | 先打开目标 App |
| phone_screen_changed | 是 | 否 | 先观察 |
| phone_target_changed | 是 | 否 | 重新打开目标 App |
| phone_target_unavailable | 是 | 否 | 换包名或冷启动 |
| phone_permission_changed | 是 | 否 | 重新授权 |
| phone_permission_denied | 否（本次） | 否 | 下次重新询问 |
| phone_connection_lost | 是 | 否 | 下次调用重绑 |
| phone_execution_unconfirmed | 是 | 否 | 强制先观察 |

## 9. 不变量

| 编号 | 不变量 | 违规输出 |
|---|---|---|
| I1a | A=TARGET 蕴含 H=BOUND | phone_connection_lost |
| I1b | A=TARGET 蕴含 D=READY | D=LOST 时 phone_connection_lost；D=NONE/CHECKING/WAITING 时 G.SETUP(backend_not_ready) |
| I1c | 动作调用且 A=NONE | no_app_open |
| I2 | O=OBSERVED(g) 蕴含 gen=g | STALE + phone_screen_changed |
| I3 | U=UNCERTAIN 时非观察调用必须 pending | pending |
| I4 | C=HANDOFF 时拒绝 claim | 等待或拒绝 |
| I5 | R=PREPARED 不蕴含各维此刻就绪 | §6 清理 + I1 兜底 |
| I6 | 守卫顺序固定为 §4.1 | 由错误码回归用例约束 |

## 10. 死锁复盘（回归用例）

```
旧（0.1.80 及更早）：
  observe -> G3 未放行观察 -> no_app_open（错误，无信息）
  -> 模型再 observe -> 再 no_app_open
  -> launch 豁免 G3，但 D 未 ready -> pending
  -> 回到 observe，形成闭环

新（0.1.81 起）：
  observe -> G3 放行 -> G5 建屏 -> 空屏返回指引：先打开目标 App
  -> launch -> A=TARGET -> observe 可读 -> O=OBSERVED(gen) -> 点击
```

回归断言：一次会话里，观察不得在 A=NONE 且从未尝试连接时连续返回 no_app_open 两次以上。

## 11. 差距清单（规范 vs 代码）

| 编号 | 差距 | 位置 | 处置 |
|---|---|---|---|
| 1 | 执行中/确认中没有独立状态，仅靠 journal 等价 | §3.6 | 记录，暂不改 |
| 2 | 动作失败无上下文（次数、参数、前后屏） | §3.6 | 记录，暂不改 |
| 3 | App 崩溃/回桌面无主动检测（A 维度）；CUA 启动前的 `isRunning` 已改为可用窗口判定 | §3.4、§3.4.1 | A 维度记录，暂不改；启动入口已修复 |
| 4 | 无单动作超时 | §7 | 记录，暂不改 |
| 5 | A=INVALID 无自动降级 | §3.4 | 记录，暂不改 |
| 6 | 恢复确认由用户点卡完成，不是 agent 自行判断 | §3.6 | 目标：改为自动（§12） |
| 7 | Refused 后 journal 残留 | §8.3 | 目标：清 journal（§12） |
| 8 | R 回 IDLE 时未清 A/O | §6 | 目标：清（§12） |

## 12. 目标态变更清单（已决定，待实现）

| 编号 | 变更 | 依据 |
|---|---|---|
| C1 | 恢复阶段改为 agent 自动读副屏判断，删除用户确认卡；读回仍不能判断时以 pending 结束本轮 | 用户决策 §15-D1 |
| C2 | Refused 抛出时清 journal，U 直接回 CLEAN | 用户决策 §15-D2 |
| C3 | R 回 IDLE 时清 A、O | 用户决策 §15-D4 |
| C4 | 第二块屏等待保持无超时（不改代码） | 用户决策 §15-D3 |
| C5 | 删除「受保护应用」拦截：不按包名拒绝任何 App，只看权限控制 | 用户决策 §15-D6 |
| C6 | 审批重复点击幂等：队列记录已答复 key，晚到/重复点击不再报错 | 用户决策 §15-D7 |

## 13. 验收清单

1. G 为全局输出标记，不出现在维度目标列；
2. 每维先有全集，转移表只用全集值，并标实现状态；
3. C 的 PREEMPTED/WAITING/HANDOFF(failed) 都有出边；
4. D.WAITING 有释放与取消两条出边，且明确无超时；
5. 跨维清理覆盖 H->LOST、D->LOST、A->任意、O->STALE、R->IDLE、R->ENDED；
6. 固定短路顺序明确，并列出掩盖效应；
7. arrival、observedGeneration、gen++ 三处快照唯一；
8. G2/G7 表达式与总尝试不超过 2 次的语义精确；
9. Refused 有触发表与维度、U 影响；
10. I1 按违规类型拆分输出；
11. 差距行内标注并在 §11 汇总；
12. 死锁复盘可作回归用例；
13. U 的恢复路径完整（读回、确认、仍不确定三支）；
14. no_app_open 的 G3 与 G7 两来源互不冒充；
15. Refused 每种 code 都有发出前/发出后的 U 归属；
16. §2.1 来源表与各维失败分支一一对应（含 H 绑定失败）；
17. G7 重试语义写明 journal 例外；
18. O 守卫顺序含 arrival；
19. 五项决策在 §15 有记录，目标变更在 §12 有清单。

## 14. 附录 A：代码索引

| 主题 | 位置 |
|---|---|
| 工具入口、journal、arrival | `app/src/main/java/com/meixu6693/dshdeck/harness/HarnessPhoneAccess.kt` |
| 分发许可（sent、refusal、journal） | `app/src/main/java/com/meixu6693/dshdeck/harness/PhoneDispatch.kt` |
| prepare、readyHelper、显示 | `app/src/main/java/com/meixu6693/dshdeck/task/RunPhoneStage.kt` |
| 懒连接屏幕端口 | `app/src/main/java/com/meixu6693/dshdeck/cap/phone/a11y/LazyPhoneScreen.kt` |
| 显示、目标、事件 | `app/src/main/java/com/meixu6693/dshdeck/cap/phone/a11y/AndroidScreen.kt` |
| 助手绑定 | `app/src/main/java/com/meixu6693/dshdeck/cap/phone/shell/HelperHub.kt` |
| 协作状态机 | `core/src/main/kotlin/com/meixu6693/dshdeck/core/cap/phone/grant/PhoneControl.kt` |
| 会话侧映射 | `app/src/main/java/com/meixu6693/dshdeck/task/WebPhoneTurns.kt` |
| persona 规则 | `app/src/main/assets/harness/deck-web.yml` |

## 15. 附录 B：决策记录

| 编号 | 决策 | 影响 |
|---|---|---|
| D1 | 恢复阶段由 agent 自行确认副屏状态，不询问用户 | §3.6 目标态；§12-C1 |
| D2 | Refused 时清 journal | §8.3；§12-C2 |
| D3 | 第二块屏等待保持无超时 | §3.3、§7；§12-C4 |
| D4 | R 回 IDLE 时清 A、O | §6；§12-C3 |
| D5 | 本文写入仓库并跑文档一致性测试 | 本文件 |
| D6 | 没有任何 App 是例外：移除受保护应用与风控拦截，按权限控制执行 | §3.4 补充、§12-C5 |
| D7 | 审批卡片重复/晚到点击按成功处理 | §8.3 补充、§12-C6 |

## 16. 变更记录

| 版本 | 变更 |
|---|---|
| v1 | 初稿（L0 到 L3 分层草图） |
| v2 | 改为 7 维积状态；G 移出维度；补 C 出边、D 等待态、跨维清理、守卫顺序、快照规则 |
| v3 | 补 U 恢复路径；拆 no_app_open 两来源；纠正 G7 终态；补 Refused 全表；O 守卫优先级 |
| v4 | 合并为完整文档；arrival 更正为调用入口快照；补附录 |
| v5 | 补 H 绑定失败来源；拆建屏失败与重装失败；补 journal 例外；守卫顺序补 arrival；I1b 细化 |
| v6 | 并入五项决策：自动读回替代用户确认、Refused 清 journal、R 回 IDLE 清 A/O、第二块屏不超时；G.WAITING 超时边删除 |
| v7 | 新增 §3.4.1：CUA `phone_list_apps.isRunning` 只认可授权屏上的可用应用窗口；同步 launch 未确认时返回 pending 的现状 | 
