package com.meixu6693.dshdeck.webshell

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebPageLinksTest {

    private val port = 43199

    @Test
    fun onlyDshSignInStaysInsideDeck() {
        fun inside(url: String) = WebPageLinks.requiresSignInView(url, port)
        assertTrue(inside("https://platform.deepseek.com/dsh/authorize?id=test"))
        assertTrue(inside("http://localhost:$port/oauth/callback?code=test"))
        assertFalse(inside("http://localhost:1/oauth/callback"))
        assertFalse(inside("https://accounts.feishu.cn/login"))
        assertFalse(inside("feishu://applink/"))
        assertFalse(inside("https://platform.deepseek.com/docs"))
        assertFalse(inside("https://platform.deepseek.com.example.org/dsh/authorize"))
        assertFalse(inside("https://platform.deepseek.com:8443/dsh/authorize"))
        assertFalse(inside("https://user@platform.deepseek.com/dsh/authorize"))
        assertFalse(inside("http://platform.deepseek.com/dsh/authorize"))
    }

    @Test
    fun httpAndHttpsAreWebPages() {
        assertTrue(WebPageLinks.isWeb("https://example.com/docs?x=1"))
        assertTrue(WebPageLinks.isWeb("http://127.0.0.1:8080/"))
        assertTrue(WebPageLinks.isWeb("HTTP://EXAMPLE.COM"))
        assertFalse(WebPageLinks.isWeb("intent://scan/#Intent;scheme=zxing;end"))
        assertFalse(WebPageLinks.isWeb("mailto:someone@example.com"))
        assertFalse(WebPageLinks.isWeb("tel:10086"))
        assertFalse(WebPageLinks.isWeb("about:blank"))
        assertFalse(WebPageLinks.isWeb(""))
    }

    @Test
    fun shellCallbackOnLoopbackIsRecognised() {
        assertTrue(WebPageLinks.isSignInCallback("http://127.0.0.1:$port/oauth/callback?code=abc&state=def", port))
        assertTrue(WebPageLinks.isSignInCallback("http://localhost:$port/oauth/callback?code=abc&state=def", port))
        assertTrue(WebPageLinks.isSignInCallback("http://127.0.0.1:$port/oauth/callback", port))
    }

    @Test
    fun otherAddressesAreNotTheCallback() {
        assertFalse(WebPageLinks.isSignInCallback("http://127.0.0.1:$port/oauth/callback?code=a", port + 1))
        assertFalse(WebPageLinks.isSignInCallback("https://127.0.0.1:$port/oauth/callback", port))
        assertFalse(WebPageLinks.isSignInCallback("http://127.0.0.1:$port/oauth/callback/", port))
        assertFalse(WebPageLinks.isSignInCallback("http://127.0.0.1:$port/oauth/callbackx", port))
        assertFalse(WebPageLinks.isSignInCallback("http://127.0.0.1:$port/a/oauth/callback", port))
        assertFalse(WebPageLinks.isSignInCallback("http://user@127.0.0.1:$port/oauth/callback", port))
        assertFalse(WebPageLinks.isSignInCallback("https://platform.deepseek.com/oauth/callback", port))
        assertFalse(WebPageLinks.isSignInCallback("http://127.0.0.1:$port/oauth/callback", 0))
        assertFalse(WebPageLinks.isSignInCallback("", port))
    }
}
