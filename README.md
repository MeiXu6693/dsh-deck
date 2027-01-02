# DSH Deck

**简体中文** · [English](README.en.md)

**AI 在副屏操作应用，主屏留给你。展开小窗，就能接手。**

Deck 在 Android 手机上的 **Linux 沙箱**里运行 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)。在工作区跑脚本、处理文件，无需电脑、Root 或手机操控权限。你可以单独接入一个手机文件夹，也可以授权 AI 操作指定应用。

**[下载 Android APK](https://github.com/MeiXu6693/dsh-deck/releases/latest)** · [第一次使用](#第一次使用) · [使用指南](docs/README.md) · [常见问题](docs/faq.md)

## 在副屏小窗里接手，再交还给 AI

你在主屏回消息，AI 在手机的虚拟副屏里查路线。地图上出现两家同名的店，你一眼就知道该去哪家。

1. 展开悬浮小窗，**第一次点画面只接管**。AI 会暂停，这一下不会选中店铺。
2. 在小窗里滑动、选好目的地，再把控制权交还给 AI，让它从当前页面继续。
3. 如果需要登录或验证，也可以从通知或会话里[切回主屏亲自处理](docs/modes.md)，完成后交还。

副屏需要[连接手机助手并授权目标应用](docs/setup-guide.md)。部分应用会限制副屏或截图。副屏里发送的消息、提交的订单都会真实生效。

## 只把需要的手机文件夹接进沙箱

Linux 和工作区放在 Deck 的私有空间里。AI 可以在里面运行 Python、生成表格、处理图片。默认情况下，沙箱看不到手机的下载目录和相册。

假设你每周都会收到一批报名表。把它们存到「下载」下的「活动报名」文件夹。连接手机助手后，在[手机目录](docs/features.md#手机目录)中只给这个文件夹开启读取权限，旁边的其他文件夹仍留在沙箱外。

> 合并这个文件夹里的 CSV，按报名日期排序，标出重复项，把汇总表放在工作区。

下周把新表放进去，直接让 AI 重新汇总，不用来回导入。需要改原件时再单独开启写入。**修改和删除直接作用于手机原件**，请先备份。授权包含子目录，当前 Deck 的所有会话共用。

> **沙箱的边界**
>
> 可选的 Android 终端在沙箱外运行，处理上述文件时可以保持关闭。脚本在本机执行，模型服务仍可能收到文件内容、工具输出或截图。请先了解[数据与隐私](docs/disclaimer.md)。

## 长任务运行时，按音量键熄屏

在支持的设备上，开启 Deck 无障碍服务和[音量键熄屏](docs/features.md#音量键熄屏)。脚本运行时，短按音量键让屏幕变暗，任务继续运行。再按一下就能查看进度。

部分机型通过遮罩变暗。**手机仍处于解锁状态**，离开前请主动锁屏。

![终端任务运行时按音量键熄屏，再次亮屏查看结果。熄屏过程为示意](docs/readme/volume.gif)

## 第一次使用

1. 在 arm64 Android 手机上[安装常规版 APK](https://github.com/MeiXu6693/dsh-deck/releases/latest)。首次打开建议选择稳定通道，保持联网，等待 Linux 环境和 DSH 下载完成。
2. [连接模型服务](docs/models.md)，选择工作区。可以先用一份不含私人信息的文件试试，从 Android 分享给 Deck，核对草稿后再发送。
3. 需要操作应用时，再按[手机控制指南](docs/setup-guide.md)设置。想单手切页或用语音补充要求，见[手机上的操作方式](docs/features.md)。

<details>
<summary>如果 Deck 提示系统 WebView 太旧：下载兼容版</summary>

建议默认下载上面的常规版。只有 Deck 提示系统 WebView 太旧时，才需要先保存编辑内容，再点「下载兼容版」。带 `-gecko-arm64.apk` 后缀的兼容版自带浏览器引擎。确认系统安装后保留 Deck 数据，网页可能需要重新登录。后续更新会沿用兼容版。

</details>

<details>
<summary>看演示 · 从桌面打开 Deck</summary>

![从 Android 桌面进入 Deck，查看手机上的操作界面](docs/readme/deck.gif)

</details>

卸载或清除应用数据前，请备份重要文件。

---

[参与开发](docs/dev/README.md) · [设计原则](docs/dev/architecture.md) · [开发进度](docs/dev/development-status.md)

DSH Deck 采用 [MPL-2.0](LICENSE)。[版权声明](NOTICE) · [第三方许可](licenses/THIRD_PARTY_NOTICES.md)
