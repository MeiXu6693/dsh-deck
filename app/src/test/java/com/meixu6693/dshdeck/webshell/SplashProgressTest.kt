package com.meixu6693.dshdeck.webshell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 启动阶段到进度条的映射：三段首尾相接、单调、不越界。 */
class StartupProgressTest {

    @Test
    fun runtimeStageStartsAtZeroAndEndsWhereHostBegins() {
        assertEquals(0f, StartupProgress.global(WebShellHost.Stage.Runtime, 0f), 0.0001f)
        assertEquals(
            StartupProgress.global(WebShellHost.Stage.Host, 0f),
            StartupProgress.global(WebShellHost.Stage.Runtime, 1f),
            0.0001f,
        )
    }

    @Test
    fun hostStageHandsOverToTheEndpointStage() {
        assertEquals(
            StartupProgress.global(WebShellHost.Stage.Endpoint, 0f),
            StartupProgress.global(WebShellHost.Stage.Host, 1f),
            0.0001f,
        )
    }

    @Test
    fun endpointStageStopsShortOfOneSoTheFirstPaintCanFinish() {
        assertTrue(StartupProgress.global(WebShellHost.Stage.Endpoint, 1f) < 1f)
        assertTrue(StartupProgress.global(WebShellHost.Stage.Endpoint, 1f) > 0.8f)
    }

    @Test
    fun progressNeverGoesBackwardsAcrossStages() {
        val stages = listOf(
            WebShellHost.Stage.Runtime,
            WebShellHost.Stage.Host,
            WebShellHost.Stage.Endpoint,
        )
        val points = stages.flatMap { stage ->
            listOf(0f, 0.25f, 0.5f, 0.75f, 1f).map { local -> StartupProgress.global(stage, local) }
        }
        points.zipWithNext().forEach { (previous, next) ->
            assertTrue("$previous should not exceed $next", previous <= next + 0.0001f)
        }
    }

    @Test
    fun ceilingSitsBelowTheStageHandover() {
        assertEquals(0.17f, StartupProgress.ceiling(WebShellHost.Stage.Runtime), 0.0001f)
        assertEquals(0.49f, StartupProgress.ceiling(WebShellHost.Stage.Host), 0.0001f)
        assertEquals(0.91f, StartupProgress.ceiling(WebShellHost.Stage.Endpoint), 0.0001f)
    }

    @Test
    fun localProgressIsClamped() {
        assertEquals(
            StartupProgress.global(WebShellHost.Stage.Host, 0f),
            StartupProgress.global(WebShellHost.Stage.Host, -2f),
            0.0001f,
        )
        assertEquals(
            StartupProgress.global(WebShellHost.Stage.Host, 1f),
            StartupProgress.global(WebShellHost.Stage.Host, 9f),
            0.0001f,
        )
    }
}

/** 启动页最短显示时间：首帧来得太早也要等够 400ms，免得闪一下。 */
class SplashGateTest {

    @Test
    fun warmHostDoesNotDelayTheFirstVisibleFrame() {
        val gate = SplashGate()
        gate.markShown(1_000L, hostReady = true)
        assertTrue(gate.canHide(1_010L))
    }

    @Test
    fun hidingIsAllowedOnlyAfterTheMinimum() {
        val gate = SplashGate(minVisibleMs = 400L)
        gate.markShown(1_000L)
        assertFalse(gate.canHide(1_399L))
        assertTrue(gate.canHide(1_400L))
    }

    @Test
    fun theFirstMarkWins() {
        val gate = SplashGate(minVisibleMs = 400L)
        gate.markShown(1_000L)
        gate.markShown(5_000L)
        assertTrue(gate.canHide(1_400L))
    }

    @Test
    fun anUnmarkedGateCanHideRightAway() {
        assertTrue(SplashGate().canHide(0L))
    }
}