package com.meixu6693.dshdeck.core.harness

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserTakeoverTest {
    @After
    fun cleanUp() {
        while (UserTakeover.isActive()) UserTakeover.end()
    }

    @Test
    fun idleReturnsImmediately() = runBlocking {
        assertFalse(UserTakeover.isActive())
        assertFalse(UserTakeover.awaitRelease(5_000))
    }

    @Test
    fun waitsUntilReleased() = runBlocking {
        UserTakeover.begin()
        assertTrue(UserTakeover.isActive())
        var released = false
        val waiting = launch(Dispatchers.Default) { released = UserTakeover.awaitRelease(5_000) }
        delay(100)
        assertFalse("接管没结束时不应该放行", released)
        UserTakeover.end()
        waiting.join()
        assertTrue("交还后要按接管处理", released)
        assertFalse(UserTakeover.isActive())
    }

    @Test
    fun timeoutStillReportsTakeover() = runBlocking {
        UserTakeover.begin()
        val started = System.currentTimeMillis()
        val released = UserTakeover.awaitRelease(80)
        val waited = System.currentTimeMillis() - started
        assertTrue(released)
        assertTrue("应该真的等过一段时间,实际 $waited ms", waited >= 60)
        assertTrue(UserTakeover.isActive())
    }

    @Test
    fun nestedBeginNeedsMatchingEnd() {
        UserTakeover.begin()
        UserTakeover.begin()
        UserTakeover.end()
        assertTrue("还有一层没交还", UserTakeover.isActive())
        UserTakeover.end()
        assertFalse(UserTakeover.isActive())
    }

    @Test
    fun extraEndDoesNotUnderflow() {
        UserTakeover.end()
        UserTakeover.end()
        assertFalse(UserTakeover.isActive())
        UserTakeover.begin()
        assertTrue(UserTakeover.isActive())
        UserTakeover.end()
        assertFalse(UserTakeover.isActive())
    }

    @Test
    fun activeFlowTracksState() = runBlocking {
        val seen = mutableListOf<Boolean>()
        val watcher = launch(Dispatchers.Default) { UserTakeover.active.collect { seen += it } }
        delay(50)
        UserTakeover.begin()
        delay(50)
        UserTakeover.end()
        delay(50)
        watcher.cancel()
        assertTrue(seen.contains(true))
        assertTrue(seen.last() == false)
        assertEquals(false, UserTakeover.active.value)
    }
}
