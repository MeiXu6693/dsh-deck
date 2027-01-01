package com.meixu6693.dshdeck.webshell

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.voice.WakeReplyPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WakeRepliesTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()

    @Test fun bothVoicesPersistIndependentlyOfWakeAndSendConsent() {
        val name = "test-wake-reply-settings"
        val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            val flags = FeatureFlags(prefs)
            assertEquals("random", flags.wakeReplyVoice())
            assertFalse(flags.wakeReply())
            for (id in listOf("tide", "stella", "random")) {
                assertTrue(flags.setWakeReplyVoice(id))
                assertFalse(flags.setWakeReplyVoice("other"))
                assertEquals(id, FeatureFlags(prefs).wakeReplyVoice())
                flags.setWakeReply(true)
                assertFalse(flags.vendorWake())
                assertFalse(flags.voiceAutoSubmit())
                flags.setWakeReply(false)
                assertEquals(id, flags.wakeReplyVoice())
            }
        } finally {
            app.deleteSharedPreferences(name)
        }
    }

    @Test fun dismissedWindowDoesNotEvenSelectAClip() = runBlocking(Dispatchers.Main) {
        var selected = false
        assertFalse(WakeReplyPlayer.play(app, { selected = true; error("Stale window") }, { false }))
        assertFalse(selected)
    }
}
