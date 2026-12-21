package com.meixu6693.dshdeck.core.device.shell

import org.junit.Assert.assertEquals
import org.junit.Test

/** 开机自动恢复的闸门:未配对时不再整段跳过,而是先开无线调试、把配对留给引导页。 */
class BootRestoreGateTest {
    private val applied = RecoveryConsent(applied = setOf(RecoveryCapability.RestoreAfterReboot))

    @Test
    fun skipsWhenTheSwitchIsOff() {
        assertEquals(BootRestore.Gate.Skip, BootRestore.gate(34, RecoveryConsent(), holdsPermission = true, paired = true))
    }

    @Test
    fun skipsOnOldSystems() {
        assertEquals(BootRestore.Gate.Skip, BootRestore.gate(BootRestore.MIN_SDK - 1, applied, holdsPermission = true, paired = false))
    }

    @Test
    fun permissionMissingComesBeforePairing() {
        assertEquals(BootRestore.Gate.PermissionMissing, BootRestore.gate(34, applied, holdsPermission = false, paired = false))
    }

    @Test
    fun needsPairingWhenTheKeyIsNotThereYet() {
        assertEquals(BootRestore.Gate.NeedsPairing, BootRestore.gate(34, applied, holdsPermission = true, paired = false))
    }

    @Test
    fun actsWhenPaired() {
        assertEquals(BootRestore.Gate.Act, BootRestore.gate(34, applied, holdsPermission = true, paired = true))
        assertEquals(BootRestore.Gate.Act, BootRestore.gate(34, applied, holdsPermission = true))
    }
}
