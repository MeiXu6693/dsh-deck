package com.meixu6693.dshdeck.settings

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.meixu6693.dshdeck.core.net.LocalHosts
import com.meixu6693.dshdeck.core.net.NetProxy
import com.meixu6693.dshdeck.core.net.ProxyAddress

/** 给进程内的 WebView 应用代理覆盖，绕过本机和局域网。规则只包含协议、主机和端口。 */
internal object WebProxy {
    /** WebView 代理模式。 */
    enum class Mode {
        /** 没设代理(或代理只给容器用):直连。 */
        Off,
        /** WebView 走代理。 */
        Applied,
        /** 这台手机的 WebView 不支持单独设代理:直连。 */
        Unsupported,
        /** 带账号密码的 SOCKS 代理 WebView 用不了:直连。 */
        SocksWithCredentials,
    }

    private const val TAG = "DeckWebProxy"
    private var overridden = false

    /** 按此刻的设置决定WebView 怎么连(纯函数,便于测试)。 */
    fun mode(address: ProxyAddress?, supported: Boolean): Mode = when {
        address == null -> Mode.Off
        !supported -> Mode.Unsupported
        address.socks && address.hasCredentials -> Mode.SocksWithCredentials
        else -> Mode.Applied
    }

    /** WebView 内核认的代理规则写法。SOCKS 有的内核只认 `socks://`,先试 `socks5://`。 */
    fun rules(address: ProxyAddress): List<String> {
        val host = if (address.host.contains(':')) "[${address.host}]" else address.host
        return if (address.socks) listOf("socks5://$host:${address.port}", "socks://$host:${address.port}")
        else listOf("http://$host:${address.port}")
    }

    /** 仅在确实需要变更时查询支持情况，避免无代理的冷启动加载 WebView。 */
    private fun supported(): Boolean = com.meixu6693.dshdeck.BuildConfig.FLAVOR == "standard" &&
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) }.getOrDefault(false)

    /**
     * 按此刻的设置给本进程的 WebView 设上(或撤掉)代理。没设代理、也没设过时什么都不做(不为此加载 WebView)。
     * 在主线程上做;可以从任何线程调。
     */
    fun apply() {
        val address = NetProxy.shared.current()
        Handler(Looper.getMainLooper()).post {
            // 排在前面的更新可能刚刚设置了代理，在主线程按顺序判断是否需要撤销。
            if (address == null && !overridden) return@post
            runCatching { applyNow(address) }.onFailure { Log.w(TAG, "proxy override failed: ${it.javaClass.simpleName}") }
        }
    }

    private fun applyNow(address: ProxyAddress?) {
        if (!supported()) return
        val controller = ProxyController.getInstance()
        if (mode(address, true) != Mode.Applied || address == null) {
            if (overridden) controller.clearProxyOverride({ it.run() }, {})
            overridden = false
            return
        }
        for (rule in rules(address)) {
            val config = ProxyConfig.Builder().addProxyRule(rule).bypassSimpleHostnames().apply {
                LocalHosts.BYPASS_RULES.forEach { addBypassRule(it) }
            }.build()
            val ok = runCatching { controller.setProxyOverride(config, { it.run() }, {}) }.isSuccess
            if (ok) {
                overridden = true
                return
            }
        }
    }
}
