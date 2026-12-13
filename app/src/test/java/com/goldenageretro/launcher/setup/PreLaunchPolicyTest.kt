/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import com.goldenageretro.launcher.controls.ControllerDestinations
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.controls.SafWriteReceipt
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PreLaunchPolicyTest {
    @Test fun eachProviderDistinguishesAVerifiedExtraFromANewActiveFile() {
        for (base in EmulatorMappingProfiles.TIER_1_SPECS) {
            val target = ControllerDestinations.forWrite(base, "root", null, emptyList())
            val extra = SafWriteReceipt(target.secondaryRelPath.joinToString("/"), "a".repeat(64), true, null, true)
            val created = extra.copy(writtenRelPath = target.primaryRelPath.joinToString("/"))
            val replaced = created.copy(originalUntouched = false, backupRelPath = "original.bak")
            assertEquals(FirstLaunchWrite.Extra, firstLaunchWrite(target, true, extra))
            assertEquals(FirstLaunchWrite.Active, firstLaunchWrite(target, false, created))
            assertEquals(FirstLaunchWrite.Active, firstLaunchWrite(target, false, replaced))
        }
    }

    @Test fun unverifiedOrWrongTargetReceiptsCannotAuthorizePlay() {
        val target = EmulatorMappingProfiles.TIER_1_SPECS.single { it.id == "dolphin" }
        val extra = SafWriteReceipt(target.secondaryRelPath.joinToString("/"), "a".repeat(64), true, null, true)
        assertThrows(IllegalStateException::class.java) { firstLaunchWrite(target, false, extra) }
        for (invalid in listOf(
            extra.copy(readbackVerified = false),
            extra.copy(originalUntouched = false),
            extra.copy(writtenRelPath = target.primaryRelPath.joinToString("/")),
        )) {
            assertThrows(IllegalStateException::class.java) { firstLaunchWrite(target, true, invalid) }
        }
    }

    @Test fun onlyACompletedWriteCanContinuePlay() = runBlocking {
        var writes = 0
        assertTrue(savePreLaunchPolicy { writes++ })
        assertEquals(1, writes)
        assertFalse(savePreLaunchPolicy { throw IOException() })
        assertFalse(savePreLaunchPolicy { error("stale offer") })
    }

    @Test(expected = CancellationException::class)
    fun cancellingThePolicyWriteCannotReturnALaunchDecision() = runBlocking<Unit> {
        savePreLaunchPolicy { throw CancellationException() }
        error("Cancelled prompt returned")
    }
}
