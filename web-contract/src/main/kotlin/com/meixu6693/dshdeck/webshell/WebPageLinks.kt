package com.meixu6693.dshdeck.webshell

import java.net.URI

object WebPageLinks {
    /** 只在 DSH 打开链接时判断入口，登录过程中的重定向留在原会话。 */
    fun requiresSignInView(url: String, shellPort: Int): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (isSignInCallback(uri, shellPort)) return true
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("platform.deepseek.com", ignoreCase = true) &&
            uri.rawUserInfo == null && (uri.port == -1 || uri.port == 443) &&
            uri.rawPath == "/dsh/authorize"
    }

    fun isWeb(url: String): Boolean {
        val scheme = runCatching { URI(url).scheme }.getOrNull() ?: return false
        return scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true)
    }

    /**
     * 登录流程的终点:本机 DSH 自己的回调地址。
     * 这一页必须真的加载出来——服务端要靠这次请求换令牌;送达之后网页页就关掉回到 DSH。
     */
    fun isSignInCallback(url: String, shellPort: Int): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return isSignInCallback(uri, shellPort)
    }

    private fun isSignInCallback(uri: URI, shellPort: Int): Boolean {
        if (shellPort !in 1..65535) return false
        if (!uri.scheme.equals("http", ignoreCase = true)) return false
        if (uri.rawUserInfo != null) return false
        val host = uri.host ?: return false
        if (!host.equals("127.0.0.1", ignoreCase = true) && !host.equals("localhost", ignoreCase = true)) return false
        if (uri.port != shellPort) return false
        return uri.rawPath == "/oauth/callback"
    }
}
