/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs.android

import com.goldenageretro.bbs.BbsReceivingRetirement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM unit tests for [BbsReceivingSlot] single-owner exclusivity and full retirement checks. */
class BbsReceivingSlotTest {
    @Test fun slotRemainsReservedUntilWorkerFinalizedEndedCleanupKnownAndNotQuarantined() {
        val slot = BbsReceivingSlot()
        assertTrue(slot.isEmpty())

        val lease = checkNotNull(slot.reserve())
        assertFalse(slot.isEmpty())
        assertNull("second reserve while held must be refused", slot.reserve())

        var retirement = BbsReceivingRetirement(
            workerStarted = true, workerFinalized = false,
            workerThreadEnded = false, cleanupKnown = false, quarantined = false,
        )
        var revocations = 0
        val owner = Any()
        slot.bind(lease, owner, snapshot = { retirement }, revoke = { revocations++ })

        // Retiring wrong owner does nothing.
        slot.retire(Any())
        assertEquals(0, revocations)
        assertFalse(slot.isEmpty())

        // Retiring true owner invokes revoke, but slot stays held until every retirement flag clears.
        slot.retire(owner)
        assertEquals(1, revocations)
        assertFalse(slot.isEmpty())

        retirement = retirement.copy(
            workerFinalized = true, workerThreadEnded = true, cleanupKnown = true, quarantined = true,
        )
        slot.refresh()
        assertFalse("quarantined lease must remain held", slot.isEmpty())

        retirement = retirement.copy(quarantined = false)
        slot.refresh()
        assertTrue("fully retired and unquarantined lease releases slot", slot.isEmpty())
        assertNotNull(slot.reserve())
    }

    @Test fun retireFinalizedOtherThanReconcilesUnpublishedFinalizedOwner() {
        val slot = BbsReceivingSlot()
        val lease = checkNotNull(slot.reserve())
        val staleOwner = Any()
        val ready = BbsReceivingRetirement(
            workerStarted = true, workerFinalized = true,
            workerThreadEnded = true, cleanupKnown = true, quarantined = false,
        )
        var revoked = false
        slot.bind(lease, staleOwner, snapshot = { ready }, revoke = { revoked = true })

        // Passing the same owner does not retire it.
        slot.retireFinalizedOtherThan(staleOwner)
        assertFalse(revoked)
        assertFalse(slot.isEmpty())

        // Passing a different owner reconciles and clears the finalized slot.
        slot.retireFinalizedOtherThan(Any())
        assertTrue(revoked)
        assertTrue(slot.isEmpty())
    }
}
