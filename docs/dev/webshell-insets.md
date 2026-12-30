# WebShell 的全屏背景与安全区

本机和远程 DSH 都由 [ShellInsets](../../app/src/main/java/com/meixu6693/dshdeck/webshell/ShellInsets.kt) 分配系统栏、屏幕缺口和输入法占用的空间。文档背景和固定在视口上的背景可以延伸到系统栏下方。只画在对话面板等局部元素里的背景仍以该元素为界。

## 布局

- 本机由 `WebShellActivity` 接收窗口 inset，远程由 `RemoteActivity` 从 Compose 取得 `safeDrawing`、状态栏和输入法尺寸。远程登录、加载中和不支持安全区样式的页面使用 `EdgeGestureHost` 的原生内边距。WebView 本身的 padding 无法可靠缩小 Chromium 的布局视口。
- 主文档提交后，壳按页面的 `devicePixelRatio` 将物理像素换算为 CSS 像素。在 `body > #root` 上使用 `border-box` 和四边内边距。DSH 的主框架按父容器的内容高度布局，绝对定位的抽屉、页头按钮也随框架一起内移。保留原来 `html` 和 `body` 的高度。全屏右栏使用视口宽度，横屏时额外限制其最大宽度。
- 挂到 `body` 下的弹窗、菜单和图片预览通过 DSH 的 `--dsh-frame-overlay-top` 和 `--dsh-frame-chrome-top` 避让。自定义控件若绕过框架和这两个变量直接固定到视口边缘，仍需自行留出安全区。
- 壳确认根节点的内边距生效、高度与视口相符且没有纵向溢出后，才撤去原生系统栏内边距。样式不兼容时撤去该样式，保留原生避让。导航和宿主切换会使旧布局回调失效。无需识别主题插件、读取壁纸或增加原生桥方法。

## 键盘与系统栏

输入法始终由原生容器避让。设导航栏和底部缺口需要的空间为 B，输入法高度为 I，网页只留 `max(0, B - I)`，总避让为 `max(B, I)`。键盘出现不会在输入框下面再垫一条导航栏高度的空白。

状态栏上方的系统图标由 Android 绘制。在图标下方，壳为深色图标叠加半透明白色，为浅色图标叠加半透明黑色。遮罩在状态栏高度的 80% 处开始渐隐，到 120% 处完全透明。手势导航区保持透明，三键导航沿用系统的对比度保护。

实现参考 [Android WebView 窗口 inset 说明](https://developer.android.com/develop/ui/views/layout/webapps/understand-window-insets)和[系统栏保护指南](https://developer.android.com/design/ui/mobile/guides/layout-and-content/edge-to-edge)。不同 WebView 版本提供的 CSS 安全区信息有差异，壳直接使用窗口尺寸。

## 用户验收

1. 分别进入本机和远程 DSH，检查默认主题、明暗混合图片和动态背景。全屏背景应延伸至系统栏，时间和信号应可读。手势导航下底部没有额外纯色条，三键模式允许系统半透明底。
2. 打开两侧栏、菜单和图片预览，确认页头按钮及关闭按钮都能点击。横屏、分屏后检查右栏宽度和缺口侧的按钮。
3. 聚焦输入框再收起键盘，检查输入框始终可见，底部间距不叠加。播放全屏视频再退出，检查状态栏保护和页面位置恢复。
4. 重载、切换连接、从后台返回，检查页面没有重复下移。远程登录和错误提示应可操作。

例如 1080 × 2400、DPR 2.8125、顶部 121 px、底部 56 px 的窗口，收起键盘后全屏视口高度约 853 CSS px，根节点内容高度约 790 CSS px，页头从约 43 CSS px 处开始。原生回退时视口本身约 790 CSS px，网页内部无需再留一次空白。
