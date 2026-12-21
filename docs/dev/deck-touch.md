# 触摸导航

[Android 手势容器](../../app/src/main/java/com/meixu6693/dshdeck/webshell/EdgeGestureHost.kt)识别横向滑动。[宿主页面](../../app/src/main/java/com/meixu6693/dshdeck/webshell/WebShellActivity.kt)将手势和返回事件交给 [Touch 插件](https://github.com/MeiXu6693/dsh-deck-touch)。当前可见层、标签、侧栏和弹窗的行为由插件与 DSH 页面决定。

一次手势只能有一个处理者。有原生手势宿主时，插件不再同时接管浏览器滑动。用户正在拖动滑块、选择文本、滚动内容或使用多指时，保留页面原有操作。取消手势和销毁页面时释放本次状态。

修改插件后运行它的测试，再按[开发入口](README.md)接入本地组合包。真机分别验证顶部弹层、侧栏、横向滚动、输入法、系统返回与切后台恢复。每次只应改变用户正在操作的那一层。
