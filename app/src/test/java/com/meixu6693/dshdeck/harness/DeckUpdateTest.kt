package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.Item
import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeckUpdateTest {
    @Test fun onlyOfferCheckedTargetsAndLeavePluginsToDsh() {
        val runtime = Phase.Available
        assertEquals(setOf(Item.Runtime, Item.Apk), DeckUpdateCoordinator.request("all", runtime, Phase.Failed))
        assertEquals(setOf(Item.Runtime), DeckUpdateCoordinator.request("all", runtime, Phase.Current))
        assertEquals(setOf(Item.Apk), DeckUpdateCoordinator.request("apk", runtime, Phase.Permission))
        assertTrue(DeckUpdateCoordinator.request("plugins", runtime, Phase.Available).isEmpty())
        for (incomplete in listOf(Phase.Idle, Phase.CheckFailed)) {
            assertTrue(DeckUpdateCoordinator.request("all", runtime, incomplete).isEmpty())
            assertEquals(setOf(Item.Runtime), DeckUpdateCoordinator.request("runtime", runtime, incomplete))
        }
    }

    @Test fun aSecondClickCannotStartAnotherInstallDuringACheckOrTransfer() {
        for (phase in listOf(Phase.Checking, Phase.Downloading, Phase.Applying)) {
            assertTrue(DeckUpdateCoordinator.request("apk", phase, Phase.Waiting).isEmpty())
            assertTrue(DeckUpdateCoordinator.request("all", Phase.Available, phase).isEmpty())
        }
        for (installer in listOf(Phase.Opening, Phase.Install)) {
            assertTrue(DeckUpdateCoordinator.request("runtime", Phase.Available, installer).isEmpty())
        }
    }

    @Test fun aPendingApkIsNotDownloadedAgainByUpdateAll() {
        for (phase in listOf(Phase.Waiting, Phase.Permission)) {
            assertEquals(setOf(Item.Runtime), DeckUpdateCoordinator.request("all", Phase.Failed, phase))
            assertEquals(setOf(Item.Apk), DeckUpdateCoordinator.request("apk", Phase.Failed, phase))
        }
    }
}
