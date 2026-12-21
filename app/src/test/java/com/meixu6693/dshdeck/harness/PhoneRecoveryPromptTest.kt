package com.meixu6693.dshdeck.harness

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class PhoneRecoveryPromptTest {
    @Test fun onlyTheCurrentRequestOnItsOwnSessionCanResume() = runTest {
        val prompt = PhoneRecoveryPrompt
        val first = async(start = CoroutineStart.UNDISPATCHED) { prompt.ask("owner-abc", "com.example.app") }
        val stale = checkNotNull(prompt.current.value)
        assertFalse(prompt.answer(stale, "abc", true))
        assertFalse(prompt.answer(stale, null, true))
        assertFalse(prompt.ask("other", "com.example.other"))
        assertSame(stale, prompt.current.value)
        first.cancelAndJoin()
        assertNull(prompt.current.value)

        val next = async(start = CoroutineStart.UNDISPATCHED) { prompt.ask("owner-abc", "com.example.app") }
        val live = checkNotNull(prompt.current.value)
        assertFalse(prompt.answer(stale, "owner-abc", true))
        assertTrue(prompt.answer(live, "owner-abc", true))
        assertFalse(prompt.answer(live, "owner-abc", false))
        assertTrue(next.await())
        assertNull(prompt.current.value)
    }

    @Test fun timeoutAndDismissalNeverAuthorizeAnAction() = runTest {
        val prompt = PhoneRecoveryPrompt
        assertFalse(prompt.ask("session", "com.example.app"))
        assertNull(prompt.current.value)
        val pending = async(start = CoroutineStart.UNDISPATCHED) { prompt.ask("session", "com.example.app") }
        assertTrue(prompt.answer(checkNotNull(prompt.current.value), "session", false))
        assertFalse(pending.await())
        assertNull(prompt.current.value)
    }
}
