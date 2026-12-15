package com.meixu6693.dshdeck.webshell

import java.net.URI

/**
 * App 内网页页要判断的两件事:什么能在网页里打开、登录流程什么时候结束。
 * 纯规则,不碰 Android,单测直接跑。
 */
internal object WebPageLinks {

    /** 网页地址。别的 scheme(intent://、mailto:、tel: 等)不是网页,交给系统。 */
    fun isWeb(url: String): Boolean {
        val scheme = runCatching { URI(url).scheme }.getOrNull() ?: return false
        return scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true)
    }

    /**
     * 登录流程的终点:本机 DSH 自己的回调地址。
     * 这一页必须真的加载出来——服务端要靠这次请求换令牌;送达之后网页页就关掉回到 DSH。
     */
    fun isSignInCallback(url: String, shellPort: Int): Boolean {
        if (shellPort !in 1..65535) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("http", ignoreCase = true)) return false
        if (uri.rawUserInfo != null) return false
        val host = uri.host ?: return false
        if (!host.equals("127.0.0.1", ignoreCase = true) && !host.equals("localhost", ignoreCase = true)) return false
        if (uri.port != shellPort) return false
        return uri.rawPath == "/oauth/callback"
    }
}