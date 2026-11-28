/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import com.goldenageretro.persistence.storage.SelectionSnapshots.direct
import com.goldenageretro.persistence.storage.SelectionSnapshots.full
import com.goldenageretro.persistence.storage.SelectionSnapshots.preferred
import com.goldenageretro.persistence.storage.SelectionSnapshots.set
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Throwables from the publication checkpoint (baseline 239): an Exception or Error propagates with its identity, the
 * attempt is retired in finally so no admission sticks, and nothing failed is retained. Identity, never a generic
 * type, proves nothing was converted. Bounded joins are failure bounds only; no sleep.
 */
class StorageCopySelectionOwnerFailureTest {
    private fun failing(failure: Throwable): Pair<StorageCopySelectionOwner, Throwable?> {
        val checkpoint = SelectionCheckpoint().also { it.failure = failure }
        val owner = StorageCopySelectionOwner(checkpoint)
        return owner to runCatching { owner.select(full(), set, preferred) }.exceptionOrNull()
    }

    @Test fun aCheckpointExceptionPropagatesWithItsIdentityAndLeavesNoStuckAdmission() {
        val failure = IllegalStateException("checkpoint exception")
        val (owner, thrown) = failing(failure)
        assertSame("the checkpoint's exception propagates unchanged", failure, thrown)
        assertNull("a failed attempt retains nothing", owner.retained())
        assertEquals("a failed attempt leaves no stuck admission",
            StorageCopySelectionOwnerResult.Observed(direct(full())), owner.select(full(), set, preferred))
    }

    @Test fun aCheckpointErrorPropagatesWithItsIdentityAndLeavesNoStuckAdmission() {
        val failure = SelectionInjectedError()
        val (owner, thrown) = failing(failure)
        assertSame("the checkpoint's Error propagates unchanged", failure, thrown)
        assertNull("an attempt failed by an Error retains nothing", owner.retained())
        assertEquals("an Error leaves no stuck admission",
            StorageCopySelectionOwnerResult.Observed(direct(full())), owner.select(full(), set, preferred))
    }

    @Test fun aFailureClearsThePriorRetainedObservation() {
        val checkpoint = SelectionCheckpoint()
        val owner = StorageCopySelectionOwner(checkpoint)
        assertEquals("prerequisite: the first attempt is observed", direct(full()),
            observed(owner.select(full(), set, preferred)))
        assertEquals("prerequisite: the first observation is retained", direct(full()), owner.retained())
        val failure = IllegalArgumentException("second checkpoint exception")
        checkpoint.failure = failure
        assertSame("prerequisite: the second attempt failed with its own exception", failure,
            runCatching { owner.select(full(), set, preferred) }.exceptionOrNull())
        assertNull("a failure clears the prior retained observation", owner.retained())
    }

    @Test fun aFailureAfterRecordedCancelIntentStillRethrowsTheOriginal() {
        val gate = SelectionGate()
        val failure = SelectionInjectedError()
        val checkpoint = SelectionCheckpoint().also {
            it.gate = gate
            it.failure = failure
        }
        val owner = StorageCopySelectionOwner(checkpoint)
        val worker = SelectionThread("failing gated selection") { owner.select(full(), set, preferred) }
        try {
            worker.start()
            assertTrue("prerequisite: the selection was computed and waits before publication",
                gate.entered.awaitSelection())
            owner.cancel()
            gate.release.countDown()
            assertTrue("prerequisite: the failed attempt unwound", worker.join())
            assertSame("the original Error is rethrown, never replaced by Cancelled", failure, worker.outcome)
            assertNull("nothing is retained", owner.retained())
            assertEquals("no admission sticks after a cancelled failure",
                StorageCopySelectionOwnerResult.Observed(direct(full())), owner.select(full(), set, preferred))
        } finally {
            gate.release.countDown()
            worker.join()
        }
    }
}
