package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.Item
import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckUpdateTest {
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
