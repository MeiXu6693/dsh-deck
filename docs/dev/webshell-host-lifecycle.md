# Web 宿主与页面恢复

[宿主管理器](../../app/src/main/java/com/meixu6693/dshdeck/webshell/WebShellHostKeeper.kt)在进程内持有一个 DSH Web 实例。页面订阅它的状态，重复打开页面时复用已有实例。启动过程只报告一份进度。就绪后由[前台服务](../../app/src/main/java/com/meixu6693/dshdeck/webshell/WebShellKeepAliveService.kt)维护运行通知。关闭页面与主动退出宿主分开处理。

| 事件 | 行为 |
| --- | --- |
| 首次启动失败 | 显示错误和恢复入口，保留可诊断的失败原因 |
| 主动退出或重启 | 结束对应实例，忽略已结束实例的旧回调 |
| 宿主意外退出 | 按[退出策略](../../web-contract/src/main/kotlin/com/meixu6693/dshdeck/webshell/HostHealth.kt)判断是否自动恢复一次。持续失败时由用户决定是否重连 |
| 进程仍在但连续探测失败 | 前台页面提示连接异常，恢复响应后清除。后台暂停探测 |
| 渲染进程退出 | 销毁失效的页面与桥接，页面重新加载后再建立连接 |

## 页面边界

[页面](../../app/src/main/java/com/meixu6693/dshdeck/webshell/WebShellActivity.kt)只在当前宿主的回环地址提交后允许原生调用。页面跳转、故障或销毁时使旧请求失效。文件、媒体、语音和手机控制结果需属于原页面。系统分享和接管还需匹配用户选择的会话。

修改后先运行[离线验证](README.md)。在[获授权的开发设备](../../tools/device-probes/README.md)上检查冷启动、后台恢复、主动退出、断连提示与重连。分别记录页面、宿主和通知的实际状态。一次 HTTP 响应只能说明服务可达，不能证明会话、文件或手机控制可用。
