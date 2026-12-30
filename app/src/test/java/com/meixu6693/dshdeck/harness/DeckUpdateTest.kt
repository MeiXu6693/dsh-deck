package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.Item
import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.Phase
import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.Row
import com.meixu6693.dshdeck.harness.DailyUpdate.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckUpdateTest {
    @Test fun resolutionProgressPrecedesArchiveDownloadsAndUsesOnlyKnownLabels() {
        val counts = NpmInstallProgress("https://registry.npmjs.org", metadata = 19, retryCode = "ETARGET")
        val resolving = DeckUpdateCoordinator.dependencyProgress(counts)
        assertTrue("已切换至 npm 官方源" in resolving && "19 项依赖信息" in resolving)
        assertTrue("0 个归档" !in resolving && "%" !in resolving)
        val fetching = DeckUpdateCoordinator.dependencyProgress(counts.copy(archives = 8))
        assertTrue("19 项依赖信息" in fetching && "8 个归档" in fetching)
        assertTrue("private" !in DeckUpdateCoordinator.dependencyProgress(counts.copy(registry = "private")))
    }

    @Test fun dailyFailureRetriesOnNextVisitWithoutPollingInALoop() {
        val today = "2026-12-30"
        val current = Row(phase = Phase.Current)
        val fresh = DailyUpdate()
        assertEquals(Step.Check, fresh.next(today, attempted = false, ready = false, offered = false))
        for (failure in listOf(Row(phase = Phase.CheckFailed), Row(phase = Phase.Unavailable, retryCheck = true))) {
            val failed = fresh.finished(listOf(current, failure, current), 100L, today)
            assertEquals(100L, failed.checkedAt)
            assertEquals(DailyUpdate.Result.Failed, failed.result)
            assertEquals(null, failed.completedDay)
            assertEquals(Step.None, failed.next(today, attempted = true, ready = false, offered = false))
            assertEquals(Step.Check, failed.next(today, attempted = false, ready = false, offered = false))
            val success = failed.finished(List(3) { current }, 200L, today)
            assertEquals(DailyUpdate.Result.Current, success.result)
            assertEquals(today, success.completedDay)
            assertEquals(Step.None, success.next(today, attempted = false, ready = false, offered = false))
            assertEquals(Step.Check, success.next("2026-12-31", attempted = false, ready = false, offered = false))
        }
    }

    @Test fun dailyReminderSurvivesTimeoutAndRevalidatesAfterProcessDeath() {
        val today = "2026-12-30"
        val rows = listOf(Phase.Current, Phase.Available, Phase.Pending).map { Row(phase = it) }
        val pending = DailyUpdate().finished(rows, 100L, today)
        assertEquals(DailyUpdate.Result.Available, pending.result)
        assertEquals(Step.Offer, pending.next(today, attempted = true, ready = true, offered = false))
        assertEquals(Step.None, pending.next(today, attempted = true, ready = true, offered = true))
        assertEquals(Step.Offer, pending.next(today, attempted = false, ready = true, offered = false))
        assertEquals(Step.Check, pending.next(today, attempted = false, ready = false, offered = false))
        val later = pending.copy(dismissedDay = today)
        assertEquals(Step.None, later.next(today, attempted = false, ready = false, offered = false))
        assertEquals(Step.Check, later.next("2026-12-31", attempted = false, ready = true, offered = false))
    }

    @Test fun partialResultStillOffersVerifiedItemsWithoutCountingAsDailySuccess() {
        val today = "2026-12-30"
        val rows = listOf(Phase.CheckFailed, Phase.Current, Phase.Available).map { Row(phase = it) }
        val partial = DailyUpdate().finished(rows, 100L, today)
        assertEquals(DailyUpdate.Result.Partial, partial.result)
        assertEquals(null, partial.completedDay)
        assertEquals(Step.Offer, partial.next(today, attempted = true, ready = true, offered = false))
        assertEquals(Step.Check, partial.next(today, attempted = false, ready = true, offered = false))
        val retry = partial.copy(dismissedDay = today).finished(rows, 200L, today)
        assertEquals(Step.None, retry.next(today, attempted = true, ready = true, offered = false))
        val review = partial.finished(List(3) { Row(phase = Phase.Verify) }, 300L, today)
        assertEquals(DailyUpdate.Result.Review, review.result)
        assertEquals(Step.None, review.next(today, attempted = false, ready = false, offered = false))
    }

    @Test fun dailyOfferIncludesOnlyConfirmedAndIndependentlyApplicableItems() {
        for (other in listOf(Phase.CheckFailed, Phase.Current, Phase.Pending, Phase.Unavailable, Phase.Unsupported)) {
            assertEquals(setOf(Item.Apk), DeckUpdateCoordinator.request("daily", Phase.Verify, other, Phase.Available))
            assertEquals(setOf(Item.Runtime), DeckUpdateCoordinator.request("daily", Phase.Available, other, other))
            assertEquals(setOf(Item.Plugin), DeckUpdateCoordinator.request("daily", other, Phase.Available, other))
            assertTrue(DeckUpdateCoordinator.request("daily", Phase.Verify, other, Phase.Permission).isEmpty())
        }
        assertEquals(setOf(Item.Plugin, Item.Apk),
            DeckUpdateCoordinator.request("daily", Phase.Available, Phase.Available, Phase.Available))
        assertTrue(DeckUpdateCoordinator.request("daily", Phase.Checking, Phase.Available, Phase.Current).isEmpty())
    }

    @Test fun oneClickRequiresIndependentActivation() {
        assertTrue(DeckUpdateCoordinator.request("all", Phase.Verify, Phase.Current, Phase.Current).isEmpty())
        assertEquals(setOf(Item.Runtime),
            DeckUpdateCoordinator.request("runtime", Phase.Verify, Phase.Current, Phase.Current))
        val runtime = Phase.Available
        assertEquals(
            emptySet<Item>(),
            DeckUpdateCoordinator.request("all", runtime, Phase.Available, Phase.Failed),
        )
        assertEquals(setOf(Item.Plugin, Item.Apk),
            DeckUpdateCoordinator.request("all", Phase.Current, Phase.Available, Phase.Available))
        for (blocked in listOf(Phase.Unsupported, Phase.Pending)) {
            assertTrue(DeckUpdateCoordinator.request("plugin", Phase.Current, blocked, Phase.Current).isEmpty())
            assertTrue(DeckUpdateCoordinator.request("runtime", blocked, Phase.Current, Phase.Current).isEmpty())
        }
        assertEquals(setOf(Item.Runtime), DeckUpdateCoordinator.request("all", runtime, Phase.Current, Phase.Current))
        assertEquals(
            setOf(Item.Plugin),
            DeckUpdateCoordinator.request("plugin", runtime, Phase.Available, Phase.Current),
        )
        assertEquals(setOf(Item.Apk), DeckUpdateCoordinator.request("apk", runtime, Phase.Current, Phase.Permission))
        for (incomplete in listOf(Phase.Idle, Phase.CheckFailed)) {
            assertTrue(DeckUpdateCoordinator.request("all", runtime, incomplete, Phase.Current).isEmpty())
            assertEquals(
                setOf(Item.Runtime),
                DeckUpdateCoordinator.request("runtime", runtime, incomplete, Phase.Current),
            )
        }
    }

    @Test fun aSecondClickCannotStartAnotherInstallDuringACheckOrTransfer() {
        for (phase in listOf(Phase.Checking, Phase.Downloading, Phase.Applying)) {
            assertTrue(DeckUpdateCoordinator.request("apk", phase, Phase.Current, Phase.Waiting).isEmpty())
            assertTrue(DeckUpdateCoordinator.request("all", Phase.Available, phase, Phase.Current).isEmpty())
            assertTrue(DeckUpdateCoordinator.request("plugin", Phase.Available, phase, Phase.Current).isEmpty())
        }
        for (installer in listOf(Phase.Opening, Phase.Install)) {
            assertTrue(DeckUpdateCoordinator.request("runtime", Phase.Available, Phase.Current, installer).isEmpty())
        }
    }

    @Test fun aPendingApkIsNotDownloadedAgainByUpdateAll() {
        for (phase in listOf(Phase.Waiting, Phase.Permission)) {
            assertEquals(
                setOf(Item.Runtime),
                DeckUpdateCoordinator.request("all", Phase.Failed, Phase.Current, phase),
            )
            assertEquals(setOf(Item.Apk), DeckUpdateCoordinator.request("apk", Phase.Failed, Phase.Current, phase))
        }
    }
}
