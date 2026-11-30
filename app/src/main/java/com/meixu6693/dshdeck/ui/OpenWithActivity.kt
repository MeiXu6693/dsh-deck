package com.meixu6693.dshdeck.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * 打开方式:把系统"用其他应用打开"的文件原样转给主界面,和系统分享走同一条接收路径
 * (先复制成对话草稿,再由用户选择新对话/项目/已有会话),不自动安装、不直接执行。
 *
 * 只在 Harness 版启用(见 AndroidManifest 的 shareOpenEnabled 占位符),官方包不出现这个入口。
 * 主界面是 singleTask,已经打开时这次转发会走 onNewIntent;URI 读授权按 UID 保留,转发不会丢。
 */
class OpenWithActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val view = intent
        if (view != null && view.action == Intent.ACTION_VIEW && view.data != null) {
            startActivity(
                Intent(view)
                    .setClass(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            )
        }
        // 无界面中转:必须在 onResume 前结束,否则 NoDisplay 主题会报 "did not call finish()"。
        finish()
    }
}
