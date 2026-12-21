# 设计

## 授权探测

`DarkScreenProbe`(接入 `PhoneServices`)持续合并 `hub.shell`、Shizuku 状态、root 状态和无障碍实例,给出:

- `channel`:Shizuku / root / 无线调试 / USB / 无;
- `shellReady`:助手是否已连;
- `canPowerOff`:助手 API ≥ 2 且 `displayPowerApi()==1`;
- `keyFilter`:无障碍是否真的在过滤按键;
- `overlayPossible`:无障碍在,能画最低亮度透明浮层。

现有 `BuiltinShellEngine` 在 Auto 通道下已经「先 Shizuku,失败再 root,最后无线调试」,不另造启动顺序;用户显式选过通道时尊重选择。

## 真熄屏

- `IDeckShell` 新增 `helperApi/setDisplayPower/displayPowerApi/setDisplayTimeoutRestore`。
- 助手(shell uid)里 `DisplayPowerControl` 先取 services.jar 的 `DisplayControl` 物理屏 token,失败退 `SurfaceControl.getInternalDisplayToken()`,再调 `SurfaceControl.setDisplayPowerMode(token, OFF/NORMAL)`。
- 不改 PowerManager 的交互状态,所以不会锁屏,也不会触发 DSH Deck #638 的「锁屏暂停」。
- 助手 API < 2 时探测为不可用,用户可选择最低亮度透明遮罩,不打断旧助手。

## 超时与崩溃恢复

- 熄屏前把原 `screen_off_timeout` 同时写到 App SharedPreferences 和助手侧文件;助手 `releaseAll()`(DSH Deck 进程死亡/解绑)恢复物理屏和超时。
- 亮屏时只恢复仍等于极大值的记录;用户中途改过就不覆盖。
- App 下次启动时若发现残留记录且助手已连,补一次恢复。

## 按键

- `accessibility_service.xml` 声明 `canRequestFilterKeyEvents`,服务连接时补 `FLAG_REQUEST_FILTER_KEY_EVENTS`。
- `onKeyEvent` 只把音量上/下交给 `VolumeKeyDarkScreen.port`;控制器返回 true 才消费,避免影响正常音量。
- 控制器只在「开关开 + 有任务 Running + 屏幕可交互未锁 + 授权可用(或已暗着)」时接管;按下与抬起都消费,抬起才切换。

## 状态机

`Off → Arming → Dark → Restoring → Off`:

- 进入等待接管/回答/确认、锁屏、无障碍断开、开关关闭、最后一个任务结束、服务销毁:亮屏并恢复。
- 并行任务只记「是否还有任务在跑」;最后一个结束才恢复。
- 用过熄屏的 run 记入 `usedRuns`,结果通知强制弹出。

## 失败与降级

- 选择遮罩时:全屏透明 `TYPE_ACCESSIBILITY_OVERLAY`，窗口亮度设为系统允许的最低值 + `FLAG_KEEP_SCREEN_ON`,不写系统设置。
- 无障碍未开或系统不认按键过滤:设置行置灰并说明,不接管音量键。
- 关屏失败:先把超时还回去,保留用户的方案选择。
