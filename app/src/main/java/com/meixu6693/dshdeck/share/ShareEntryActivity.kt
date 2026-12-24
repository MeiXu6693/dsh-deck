package com.meixu6693.dshdeck.share

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.setup.ui.ChannelSetup
import com.meixu6693.dshdeck.ui.MainActivity
import com.meixu6693.dshdeck.webshell.WebShellActivity

/**
 * 分享和「用其他应用打开」的入口:半透明、不画界面的中转站。
 *
 * manifest 里这个界面的主题是 Theme.Translucent.NoTitleBar,窗口是透明的,用户看不到它的内容;
 * 它只做两件事:把收到的内容交给 [ShareIntake] 收下,然后启动一次 [WebShellActivity]。
 * 从分享面板进 Deck 时,用户只会看到 WebShell 那一次滑入。
 *
 * 以前这些 intent 直接落在 MainActivity 上:MainActivity 自己是一层可见窗口,启动后立刻再启动
 * WebShell 并 finish(),两次滑入叠在一起,看起来就是「进来一半闪一下」。
 *
 * 分享内容复制进私有目录是在后台线程做的,复制完之前不能 finish(发送方的读授权到期后就读不到了),
 * 所以在 [onCreate] 里等 [ShareIntake.consume] 的回调再往下走。
 */
class ShareEntryActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        // 分享内容先在后台线程复制进私有目录;回调回到主线程后才继续启动页面。
        if (ShareIntake.consume(this, intent) { enter() }) return
        Toast.makeText(this, R.string.share_draft_failed, Toast.LENGTH_SHORT).show()
        enter()
    }

    /** 收完分享后只启动一次页面;首启还没选更新通道时先走 MainActivity 的那一步。 */
    private fun enter() {
        if (isFinishing || isDestroyed) return
        startActivity(shareDestination(this))
        finish()
    }
}

internal fun shareDestination(context: Context): Intent =
    if (ChannelSetup(context).completed) WebShellActivity.intent(context)
    else Intent(context, MainActivity::class.java)
