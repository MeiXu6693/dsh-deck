package com.meixu6693.dshdeck.remote

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasImeAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.input.ImeAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the real form with one-shot pages and no server, saved accounts or camera. */
@RunWith(AndroidJUnit4::class)
class RemoteSetupScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var page by mutableStateOf(login())
    private val go get() = compose.onNode(hasImeAction(ImeAction.Go))

    private fun login(fields: JSONObject = JSONObject()) = RemoteSetup(fields.put("kind", "login"))

    private fun show(first: RemoteSetup) {
        page = first
        val window = compose.activity.window
        compose.setContent {
            DeckTheme { RemoteSetupScreen(page, window, {}, {}, {}) }
        }
    }

    private fun choice(): JSONObject {
        compose.waitForIdle()
        assertTrue(page.result.isCompleted)
        return runBlocking { requireNotNull(page.result.await()) }
    }

    @Test fun openingTheChooserDoesNotClaimAHostConnection() {
        show(RemoteSetup())
        compose.onNodeWithText(tr(R.string.remote_connect_title)).assertExists()
        compose.onNodeWithText(tr(R.string.remote_web_open)).assertDoesNotExist()
        compose.onNodeWithText(tr(R.string.remote_loading_hosts)).assertDoesNotExist()
        assertFalse(page.result.isCompleted)
        compose.runOnIdle { page = RemoteSetup(JSONObject().put("kind", "openingWeb")) }
        compose.onNodeWithText(tr(R.string.remote_web_open)).assertExists()
        compose.runOnIdle { page = RemoteSetup(JSONObject().put("kind", "closing")) }
        compose.onNodeWithText(tr(R.string.remote_closing)).assertExists()
    }

    @Test fun systemBackUsesCurrentAccountPageWhileLoading() {
        val entry = login(JSONObject().put("compact", true))
        show(entry)
        compose.onNodeWithText(tr(R.string.remote_address)).assertExists()
        val dispatcher = compose.activity.onBackPressedDispatcher
        compose.runOnIdle { page = login(JSONObject().put("loading", true)) }
        compose.onNodeWithText(tr(R.string.remote_login_account)).assertExists()
        compose.runOnIdle { dispatcher.onBackPressed() }
        assertEquals("back", choice().getString("action"))
        assertFalse(entry.result.isCompleted)
    }

    @Test fun addressKeepsFocusAndTextUntilTheSchemeIsCorrected() {
        show(login(JSONObject().put("compact", true)))
        compose.onNodeWithText(tr(R.string.remote_address)).performScrollTo().performClick()
        go.assertIsFocused().performTextReplacement("   ")
        val connect = compose.onNodeWithText(tr(R.string.remote_connect_now))
        connect.assertIsNotEnabled()
        go.performImeAction()
        go.performTextReplacement("http://example.invalid/site")
        connect.performClick()
        go.assertIsFocused().assertTextEquals("http://example.invalid/site")
        val error = compose.onNodeWithText(tr(R.string.remote_https_required))
        error.assertExists()
        assertFalse(page.result.isCompleted)
        go.performTextReplacement("  HTTPS://example.invalid/site  ")
        error.assertDoesNotExist()
        go.performImeAction()
        val result = choice()
        assertEquals("scan", result.getString("action"))
        assertTrue(result.getBoolean("manual"))
        assertEquals("HTTPS://example.invalid/site", result.getString("code"))
    }

    @Test fun retryReloadsOnlyTheMethodsAndKeepsTheCurrentAccountFields() {
        show(login(JSONObject().put("problem", "providers").put("retryMethods", true)))
        val email = compose.onNode(hasImeAction(ImeAction.Next))
        email.performScrollTo().performClick().performTextReplacement(" a@example.invalid ")
        email.performImeAction()
        go.assertIsFocused().performImeAction()
        compose.onNodeWithText(tr(R.string.remote_login_button)).assertIsNotEnabled()
        go.performTextReplacement("sample")
        val retry = compose.onNodeWithText(tr(R.string.remote_retry_methods))
        retry.performScrollTo().performClick()
        val reload = choice()
        assertEquals("retryMethods", reload.getString("action"))
        assertFalse(reload.has("email") || reload.has("secret"))
        compose.runOnIdle { page = login(JSONObject().put("loading", true)) }
        retry.assertDoesNotExist()
        compose.runOnIdle { page = login(JSONObject().put("providers", JSONArray().put("Sample"))) }
        compose.onNodeWithText("Sample").assertExists()
        email.assertTextEquals(" a@example.invalid ")
        go.performScrollTo().performClick().performImeAction()
        val result = choice()
        assertEquals("submit", result.getString("action"))
        assertEquals("a@example.invalid", result.getString("email"))
        assertEquals("sample", result.getString("secret"))
        compose.onNodeWithText(tr(R.string.remote_login_button)).assertIsNotEnabled()
    }

    @Test fun verificationStartsEmptyAndAcceptsTheKeyboardActionWithoutAnEmail() {
        show(login(JSONObject().put("providers", JSONArray())))
        compose.onNodeWithText(tr(R.string.remote_retry_methods)).assertDoesNotExist()
        go.performTextReplacement("sample")
        go.performImeAction()
        assertFalse(page.result.isCompleted)
        compose.runOnIdle { page = login(JSONObject().put("verification", true)) }
        compose.onNode(hasImeAction(ImeAction.Next)).assertDoesNotExist()
        compose.onNodeWithText(tr(R.string.remote_verify)).assertIsNotEnabled()
        go.performTextReplacement("012345")
        go.performImeAction()
        val result = choice()
        assertEquals("submit", result.getString("action"))
        assertEquals("", result.getString("email"))
        assertEquals("012345", result.getString("secret"))
    }
}
