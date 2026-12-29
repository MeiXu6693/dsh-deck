package com.meixu6693.dshdeck.ui

import com.meixu6693.dshdeck.core.model.ListedModel
import com.meixu6693.dshdeck.core.model.ModelListResult
import com.meixu6693.dshdeck.core.model.oauth.AccountSignInException
import com.meixu6693.dshdeck.core.model.oauth.AccountSignInFailure
import com.meixu6693.dshdeck.core.model.oauth.OpenRouterAuth
import com.meixu6693.dshdeck.core.model.oauth.signInWithOpenRouter
import com.meixu6693.dshdeck.i18n.ChineseTexts
import com.meixu6693.dshdeck.settings.AesGcmKeyCipher
import com.meixu6693.dshdeck.settings.ProviderConfig
import com.meixu6693.dshdeck.settings.ProviderStore
import com.meixu6693.dshdeck.settings.connect
import com.meixu6693.dshdeck.settings.connectOpenRouter
import com.meixu6693.dshdeck.settings.listModels
import com.meixu6693.dshdeck.settings.openRouterAccount
import com.meixu6693.dshdeck.settings.providerKey
import com.meixu6693.dshdeck.settings.signOutOpenRouter
import java.io.File
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 通过本机回调和模拟授权服务检查 OpenRouter 账号的凭据和模型列表。 */
class OpenRouterSignInTest {
    @get:Rule val texts = ChineseTexts()

    @get:Rule val tmp = TemporaryFolder()

    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val server = MockWebServer().also { it.start() }
    private val http = OkHttpClient()
    private val listCalls = mutableListOf<Pair<String, String?>>()

    @After fun stop() {
        server.shutdown()
    }

    private fun store(
        models: List<ListedModel> = listOf(ListedModel("openai/gpt-x"), ListedModel("anthropic/claude-x")),
    ) = ProviderStore(
        tmp.root, AesGcmKeyCipher { key },
        openRouterAuth = OpenRouterAuth(http, keysUrl = server.url("/api/v1/auth/keys").toString()),
        modelLister = { _, url, apiKey, _ ->
            synchronized(listCalls) { listCalls += url to apiKey }
            ModelListResult.Ok(models)
        },
    )

    /** 假浏览器:打开授权页时照用户同意了那样,带着 code 和 state 请求本机回调;[pages] 记下回调后浏览器里显示的结果。 */
    private inner class Browser(private val approve: Boolean = true) {
        val opened = mutableListOf<String>()
        val pages = mutableListOf<AccountSignInFailure?>()
        fun open(url: String) {
            opened += url
            val u = url.toHttpUrl()
            val callback = u.queryParameter("callback_url")!!.toHttpUrl().newBuilder().host("127.0.0.1")
            if (approve) callback.addQueryParameter("code", "the-code").addQueryParameter("state", u.queryParameter("state"))
            else callback.addQueryParameter("error", "access_denied")
            Thread { http.newCall(Request.Builder().url(callback.build()).build()).execute().close() }.start()
        }
        fun page(failure: AccountSignInException?): String {
            pages += failure?.reason
            return "<p>ok</p>"
        }
    }

    private fun ProviderStore.signIn(browser: Browser) = runBlocking {
        val apiKey = signInWithOpenRouter(openRouterAuth, browser::open, browser::page, timeoutMs = 15_000)
        val listed = listModels(ProviderConfig.Kind.OpenAiCompat, OpenRouterAuth.API_BASE, apiKey)
        connectOpenRouter(apiKey, (listed as ModelListResult.Ok).models)
    }

    @Test fun signInStoresAnEncryptedKeyAndListsModels() {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"key":"sk-or-v1-SECRET"}"""))
        val s = store()
        val browser = Browser()
        val p = s.signIn(browser)
        assertEquals(p.id, s.openRouterAccount()?.id)
        assertEquals(ProviderConfig.Kind.OpenAiCompat, p.kind)
        assertEquals(OpenRouterAuth.API_BASE, p.baseUrl)
        assertEquals("OpenRouter", p.name)
        assertEquals("sk-or-v1-SECRET", s.providerKey(p.id))
        assertEquals(listOf(OpenRouterAuth.API_BASE to "sk-or-v1-SECRET"), listCalls)
        assertEquals(listOf("openai/gpt-x", "anthropic/claude-x"), p.models?.map { it.id })
        assertEquals(listOf<AccountSignInFailure?>(null), browser.pages)
        assertTrue(browser.opened.single().startsWith("https://openrouter.ai/auth?"))
        val sent = server.takeRequest().body.readUtf8()
        assertTrue(sent, sent.contains("\"code\":\"the-code\""))
        // Key 只加密存,不进配置文件
        tmp.root.walk().filter(File::isFile).forEach { f -> assertFalse(f.name, f.readText().contains("SECRET")) }
        // 重新读入时还认得是授权来的
        assertEquals(p.id, store().openRouterAccount()?.id)

        s.signOutOpenRouter(p.id)
        assertNull(s.providerKey(p.id))
        assertEquals(p.models, store().provider(p.id)?.models)
        assertNull(store().providerKey(p.id))
    }

    @Test fun deniedAuthorizationSaysSoAndSavesNothing() {
        val s = store()
        val browser = Browser(approve = false)
        val error = runCatching { s.signIn(browser) }.exceptionOrNull()
        assertEquals(AccountSignInFailure.Denied, (error as AccountSignInException).reason)
        assertEquals(listOf(AccountSignInFailure.Denied), browser.pages)
        assertTrue(listCalls.isEmpty())
        assertTrue(s.providers.value.isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test fun reauthorizationUpdatesTheSameAccountAndPreservesModelMetadata() {
        val models = listOf(
            ListedModel("fishaudio/drama-3-int4"),
            ListedModel("vendor/synth", unsupportedApis = listOf("/v1/audio/speech")),
            ListedModel("vendor/opaque"),
        )
        val s = store(models)
        val existing = s.connectOpenRouter("old-key", models)
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"key":"sk-or-v1-NEW"}"""))

        val signedIn = s.signIn(Browser())

        assertEquals(existing.id, signedIn.id)
        assertEquals("sk-or-v1-NEW", store().providerKey(existing.id))
        assertEquals(1, store().providers.value.size)
        assertEquals(models, store().openRouterAccount()?.models)
    }

    /**
     * 用户已经自己填了 OpenRouter 的 Key:授权登录另存一家,不顶掉那把 Key;退出登录只删授权来的那把。
     * 之后再自己填 Key「测试并保存」,也只更新自己填的那一家,不碰授权来的。
     */
    @Test fun signInKeepsAKeyTheUserTypedForOpenRouter() {
        val s = store()
        val typed = s.connect("OpenRouter", ProviderConfig.Kind.OpenAiCompat, OpenRouterAuth.API_BASE, "sk-typed", emptyList())
        val signed = s.connectOpenRouter("sk-or-v1-signed", emptyList())
        assertFalse(typed.id == signed.id)
        assertEquals("sk-typed", s.providerKey(typed.id))
        assertEquals("sk-or-v1-signed", s.providerKey(signed.id))
        assertNull(typed.signIn)
        assertEquals(signed.id, s.openRouterAccount()?.id)
        // 再登录一次更新授权来的那一家,不多出第三家
        assertEquals(signed.id, s.connectOpenRouter("sk-or-v1-again", emptyList()).id)
        assertEquals(2, s.providers.value.size)
        // 自己再填一次 Key:更新自己那一家
        assertEquals(typed.id, s.connect("OpenRouter", ProviderConfig.Kind.OpenAiCompat, OpenRouterAuth.API_BASE, "sk-typed-2", emptyList()).id)
        assertEquals("sk-or-v1-again", s.providerKey(signed.id))
        s.signOutOpenRouter(signed.id)
        assertNull(s.providerKey(signed.id))
        assertEquals("sk-typed-2", s.providerKey(typed.id))
        // 填 Key 的那一家不能被当成登录退出
        s.signOutOpenRouter(typed.id)
        assertEquals("sk-typed-2", s.providerKey(typed.id))
        // 重新读入后两家照样分开
        val reloaded = store()
        assertEquals(signed.id, reloaded.openRouterAccount()?.id)
        assertEquals("sk-typed-2", reloaded.providerKey(typed.id))
    }
}
