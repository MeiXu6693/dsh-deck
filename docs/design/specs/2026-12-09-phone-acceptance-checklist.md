# 手机控制真机验收清单

设备回来后的执行顺序。每条都给出「怎么点」和「看什么日志」。

## 0. 装包

```bash
adb install -r -d app/build/outputs/apk/debug/app-debug.apk
adb shell monkey -p com.meixu6693.dshdeck -c android.intent.category.LAUNCHER 1
```

## 1. 基础链路（已通过一次，回归确认）

在会话里发：「open settings」。期望：`phone_list_apps` → `phone_launch_app` → `phone_observe` 拿到 @eN 引用。

日志：`adb shell logcat -d --pid=$(adb shell pidof com.meixu6693.dshdeck) | grep -E "DeckPhone|DeckWebPhone"`

## 2. 授权卡片（新增）

第一次让 agent 点某个应用（INPUT 组未授权时）。期望：工具返回 `phone_permission_required`，会话里出现授权卡片。

- 点「允许一次」→ `DeckShellBridge.approvePhoneRequest` → agent 重试成功
- 点「本次会话都允许」→ 写长期授权，后续同组同应用不再问
- 点「拒绝」→ 再试返回 `phone_permission_denied`

日志：`permission required: key=… group=… app=…`

## 3. 会话独占与强行接管（新增）

1. 会话 A 发一个耗时任务（多步操作手机），保持 turn 不结束
2. 会话 B 发「open calculator」
3. 期望：B 的工具调用**挂起不返回**（不是报错），B 的会话里出现接管卡片
4. 点「强行接管」→ B 立即执行，A 的后续调用转为等待

日志：
```
phone busy: session <wire> waits for takeover (owner=<wire>)
phone takeover granted to <wire> (owner was <wire>)
```

注意：挂起是**无超时**的，B 的调用会一直等到 A 释放或你点接管。

## 4. 中断语义

- 读屏前中断：agent 刚 observe 完，你手动切换应用 → 下一次带坐标的操作应返回 `phone_screen_changed`
- 点击后中断：操作执行后屏幕变了 → 结果带 `may_have_executed: true`，agent 应先 observe 再决定

## 5. 副屏重建

让目标应用崩溃或被杀掉，重新 launch。旧 `@eN` 引用应返回 `phone_screen_changed`，generation 递增。

## 6. 零重复提交

`phone_tap` 执行中途断网（关掉 agent 侧连接）后重试同一 callId：应在幂等表里回放结果，屏幕上只发生一次点击。
日志：无重复 `DeckPhone` 执行记录。

## 一次抓全量日志

```bash
PID=$(adb shell pidof com.meixu6693.dshdeck | tr -d '\r')
adb shell logcat -d --pid=$PID > phone-$PID.log
grep -E "DeckPhone|DeckWebPhone|DeckA11y" phone-$PID.log
```