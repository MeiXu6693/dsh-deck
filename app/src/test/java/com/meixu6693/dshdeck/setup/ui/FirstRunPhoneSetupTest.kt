package com.meixu6693.dshdeck.setup.ui

import com.meixu6693.dshdeck.about.setupInputs
import com.meixu6693.dshdeck.cap.phone.setup.PairingNotice
import com.meixu6693.dshdeck.cap.phone.setup.forWirelessPairing
import com.meixu6693.dshdeck.core.device.shell.BuiltinShellFailure
import com.meixu6693.dshdeck.core.device.shell.BuiltinShellStatus
import com.meixu6693.dshdeck.core.device.shell.PairingDiscovery
import com.meixu6693.dshdeck.core.device.shell.PhoneSetupFlow
import com.meixu6693.dshdeck.core.device.shell.SetupStep
import com.meixu6693.dshdeck.core.device.shell.ShizukuPlatformState
import com.meixu6693.dshdeck.settings.AccessibilityState
import com.meixu6693.dshdeck.settings.SystemStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FirstRunPhoneSetupTest {
    private val status = SystemStatus(
        sdkInt = 35, builtinShell = BuiltinShellStatus.NotPaired,
        accessibility = AccessibilityState.Off, notificationsAllowed = false,
        developerOptions = true, wirelessDebugging = true, wirelessPaired = false,
    )

    @Test fun shizukuChoiceTracksInstallStartGrantAndReconnect() {
        assertEquals(ShizukuAction.Install, shizukuAction(ShizukuPlatformState.Unavailable))
        assertEquals(ShizukuAction.Start, shizukuAction(ShizukuPlatformState(installed = true)))
        val denied = ShizukuPlatformState(installed = true, running = true)
        assertEquals(ShizukuAction.Grant, shizukuAction(denied))
        assertEquals(ShizukuAction.Connect, shizukuAction(denied.copy(permissionGranted = true)))
    }

    @Test fun deniedShizukuDoesNotBlockWirelessPairing() {
        val denied = status.copy(builtinShell = BuiltinShellStatus.Failed(BuiltinShellFailure.ShizukuPermissionNeeded))
        val shell = denied.builtinShell.forWirelessPairing(paired = false)
        assertEquals(PairingNotice.EnterCode(null, quiet = true), PairingNotice.of(shell, PairingDiscovery.Searching))
        assertEquals(PairingNotice.EnterCode(37120), PairingNotice.of(shell, PairingDiscovery.Found(37120)))
        val inputs = denied.copy(builtinShell = shell).setupInputs(PairingDiscovery.Idle, repair = false, accessibilitySkipped = true)
        val view = PhoneSetupFlow.view(inputs)
        assertEquals(SetupStep.PairingCode, view.current)
        assertFalse(view.autoRead)
    }

    @Test fun runningHelperDoesNotCompleteUnpairedWirelessSetup() {
        val running = BuiltinShellStatus.Running
        val shell = running.forWirelessPairing(paired = false)
        assertEquals(BuiltinShellStatus.NotPaired, shell)
        assertEquals(PairingNotice.EnterCode(37120), PairingNotice.of(shell, PairingDiscovery.Found(37120)))
        val inputs = status.copy(builtinShell = shell).setupInputs(PairingDiscovery.Idle, repair = false, accessibilitySkipped = true)
        assertEquals(SetupStep.PairingCode, PhoneSetupFlow.view(inputs).current)
        assertEquals(running, running.forWirelessPairing(paired = true))
    }

    @Test fun wirelessDoesNotLoseItsOwnProgressOrFailure() {
        listOf(
            BuiltinShellStatus.Failed(BuiltinShellFailure.WrongCode),
            BuiltinShellStatus.Failed(BuiltinShellFailure.ConnectFailed),
            BuiltinShellStatus.Connecting,
        ).forEach { shell ->
            assertEquals(shell, shell.forWirelessPairing(paired = false))
        }
    }
}
