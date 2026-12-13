/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.setup.DetectedDrive
import com.goldenageretro.launcher.setup.DetectedFolderCandidate
import com.goldenageretro.launcher.setup.DeviceStorageProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class QuickScanPlanTest {
    @get:Rule val temp = TemporaryFolder()
    private val internal = DetectedFolderCandidate("Internal", "primary", "Games", true)
    private val card = DetectedFolderCandidate("SD", "9012-ABCD", "Games", false)
    private val both = listOf(internal, card)
    private val plan = QuickScanPlan()

    @Test fun onlyLastApprovalCanStartAndOnlyOnce() {
        plan.begin(both)
        val first = checkNotNull(plan.pick)
        plan.begin(listOf(card))
        assertSame(first, plan.pick)
        assertTrue(plan.claim(first, "primary:Games"))
        assertFalse(plan.claim(first, "primary:Games"))
        plan.accepted(first, "a") { error("partial scan") }
        val second = checkNotNull(plan.pick)
        assertEquals(setOf("a"), second.approved)
        plan.cancel(first, rejected = true)
        plan.accepted(first, "a") { error("stale callback") }
        assertSame(second, plan.pick)
        assertFalse(plan.claim(second, "primary:Games"))
        assertTrue(plan.claim(second, "9012-abcd:Roms"))
        plan.accepted(second, "b") { "owner" }
        plan.accepted(second, "b") { error("duplicate start") }
        plan.begin(both)
        assertNull(plan.pick)
        assertEquals("owner", plan.token)
    }

    @Test fun cancellationNeverScansAndRetryHasItsOwnIdentity() {
        plan.begin(both)
        val first = checkNotNull(plan.pick)
        assertTrue(plan.claim(first, "primary:Games"))
        plan.accepted(first, "a") { error("partial scan") }
        val second = checkNotNull(plan.pick)
        plan.cancel(second, rejected = false)
        assertNull(plan.token)
        assertNull(plan.pick)
        assertSame(second, plan.retry)
        plan.begin(listOf(internal))
        assertNull(plan.pick)
        plan.resume()
        val retry = checkNotNull(plan.pick)
        assertNotSame(second, retry)
        assertFalse(plan.claim(second, "9012-ABCD:Games"))
        assertTrue(plan.claim(retry, "9012-ABCD:Games"))
        plan.accepted(retry, "b") { "ok" }
        assertEquals("ok", plan.token)
    }

    @Test fun wrongDriveRootAndAmbiguousIdsFailClosed() {
        plan.begin(listOf(internal, internal))
        assertNull(plan.pick)
        plan.begin(listOf(internal))
        val request = checkNotNull(plan.pick)
        for (id in listOf("primary", "primary:", "primary:/", "primary:..", "primary:a/../b",
            "primary:a\\b", "primary:a//b", "primary:./b", "9012-ABCD:Games")) {
            assertFalse(id, plan.claim(request, id))
        }
        plan.cancel(request, rejected = true)
        assertTrue(plan.failed)
        assertNull(plan.retry)
        assertFalse(plan.claim(request, "primary:Games"))
    }

    @Test fun competingOwnerAndFailedForegroundStartNeverQueueAnotherScan() {
        val failures = listOf<() -> String?>({ null }, { throw SecurityException() }, { throw IllegalStateException() })
        for (failure in failures) {
            plan.begin(listOf(card))
            val request = checkNotNull(plan.pick)
            assertTrue(plan.claim(request, "9012-ABCD:Games"))
            plan.accepted(request, "b", failure)
            assertNull(plan.token)
            assertTrue(plan.failed)
            plan.accepted(request, "b") { error("automatic retry") }
        }
    }

    @Test fun hintPrefersGamesAndNeverTargetsAnEmulatorOrVolumeRoot() {
        val root = temp.newFolder()
        val drive = DetectedDrive("primary", "Internal", true, root)
        File(root, "Emulation/keys").mkdirs()
        assertEquals("primary:Games", DeviceStorageProbe.gameHint(drive)?.documentId)
        File(root, "ROMs").mkdirs()
        assertEquals("primary:ROMs", DeviceStorageProbe.gameHint(drive)?.documentId)
        File(root, "Games").mkdirs()
        assertEquals("primary:Games", DeviceStorageProbe.gameHint(drive)?.documentId)
        assertNull(DeviceStorageProbe.gameHint(drive.copy(volumeId = "primary:Other")))
        assertNull(DeviceStorageProbe.gameHint(drive.copy(isPrimary = false)))
    }
}
