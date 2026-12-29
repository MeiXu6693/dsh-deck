package com.meixu6693.dshdeck.webshell

import android.webkit.WebView
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.about.AppUpdateChannel
import com.meixu6693.dshdeck.about.AppUpdateChannelRule

/** 仅调试构建和开发通道允许调试，本地与远程页面共用进程级开关。 */
internal fun configureWebViewDebugging() {
    val dev = AppUpdateChannelRule.of(BuildConfig.APPLICATION_ID, BuildConfig.BUILD_TYPE, BuildConfig.VERSION_NAME) == AppUpdateChannel.Dev
    WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG || dev)
}
