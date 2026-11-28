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
import com.goldenageretro.persistence.storage.SelectionSnapshots.ineligible
import com.goldenageretro.persistence.storage.SelectionSnapshots.other
import com.goldenageretro.persistence.storage.SelectionSnapshots.preferred
import com.goldenageretro.persistence.storage.SelectionSnapshots.remote
import com.goldenageretro.persistence.storage.SelectionSnapshots.remotes
import com.goldenageretro.persistence.storage.SelectionSnapshots.set
import com.goldenageretro.persistence.storage.SelectionSnapshots.unknown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Single-thread behaviour of the selection owner (baseline 239): the unchanged selector's own results, the desired
 * source echoed exactly, typed refusals that compute nothing, owned refusal sets, and retained-state lifecycle.
 * Observations only: no cache presence, network, launch or file read is exercised or implied.
 */
class StorageCopySelectionOwnerTest {
    @Test fun cacheThenPreferredThenAlternateEachEqualTheUnchangedSelector() {
        val cases = listOf(full(), remotes(), remotes(StorageAvailability.Offline))
        val results = cases.map { observed(StorageCopySelectionOwner().select(it, set, preferred)) }
        assertEquals("each observation is the unchanged selector's own result", cases.map { direct(it) }, results)
        assertEquals("cache, then preferred, then alternate",
            listOf(StorageCopyRoute.Cache, StorageCopyRoute.Preferred, StorageCopyRoute.Alternate),
            results.map { (it as StorageCopySelection.Selected).route })
    }

    @Test fun explicitNullAndOfflineFallbackKeepTheDesiredSourceExactlyAsRequested() {
        val offline = remotes(StorageAvailability.Offline)
        val fallback = observed(StorageCopySelectionOwner().select(offline, set, preferred))
        assertEquals("an offline fallback keeps the desired source",
            StorageCopySelection.Selected(remote(other), StorageCopyRoute.Alternate, preferred), fallback)
        val undesired = observed(StorageCopySelectionOwner().select(remotes(), set, null))
        assertEquals("an explicit null desire stays null",
            StorageCopySelection.Selected(remote(preferred), StorageCopyRoute.Alternate, null), undesired)
    }

    @Test fun noMatchAndIneligibleResultsAreObservedAndRetained() {
        val owner = StorageCopySelectionOwner()
        val none = StorageCopySelection.NoMatchingCopy(preferred)
        assertEquals("an unknown copy never matches", none, observed(owner.select(unknown(), set, preferred)))
        assertEquals("the no-match observation is retained", none, owner.retained())
        val refused = StorageCopySelection.NoEligibleCopy(
            setOf(StorageCopyIneligibility.Unverified, StorageCopyIneligibility.Partial), preferred)
        assertEquals("every refusal reason is observed", refused, observed(owner.select(ineligible(), set, preferred)))
        assertEquals("the refusal replaces the retained observation", refused, owner.retained())
    }

    @Test fun theRefusalSetIsOwnedAndUnmodifiable() {
        val hazard = direct(ineligible()) as StorageCopySelection.NoEligibleCopy
        assertTrue("prerequisite: the selector's own refusal set is modifiable",
            runCatching { (hazard.ineligible as MutableSet<StorageCopyIneligibility>).clear() }.isSuccess)
        val owner = StorageCopySelectionOwner()
        val returned = observed(owner.select(ineligible(), set, preferred)) as StorageCopySelection.NoEligibleCopy
        assertTrue("the returned refusal set cannot be changed",
            runCatching { (returned.ineligible as MutableSet<StorageCopyIneligibility>).clear() }.isFailure)
        assertEquals("the retained refusal set is unchanged",
            setOf(StorageCopyIneligibility.Unverified, StorageCopyIneligibility.Partial),
            (owner.retained() as StorageCopySelection.NoEligibleCopy).ineligible)
    }

    @Test fun aClosedOwnerRefusesPermanentlyWithoutComputation() {
        val checkpoint = SelectionCheckpoint()
        val owner = StorageCopySelectionOwner(checkpoint)
        owner.close()
        owner.close()
        assertEquals("a closed owner refuses every later attempt",
            List(2) { StorageCopySelectionOwnerResult.Closed }, List(2) { owner.select(full(), set, preferred) })
        assertEquals("a closed owner computes nothing", 0, checkpoint.calls.get())
        assertNull("a closed owner retains nothing", owner.retained())
    }

    @Test fun anIdleCancelForgetsTheRetainedObservationButKeepsTheOwnerUsable() {
        val owner = StorageCopySelectionOwner()
        val first = owner.select(full(), set, preferred)
        assertEquals("prerequisite: the observation is retained", observed(first), owner.retained())
        owner.cancel()
        assertNull("cancel forgets the retained observation", owner.retained())
        assertEquals("the owner is still usable after an idle cancel", first, owner.select(full(), set, preferred))
    }

    @Test fun aNewAdmissionClearsThePriorObservationBeforeItComputes() {
        val during = mutableListOf<StorageCopySelection?>()
        lateinit var owner: StorageCopySelectionOwner
        owner = StorageCopySelectionOwner { during += owner.retained() }
        assertEquals("prerequisite: the first attempt is observed", direct(full()),
            observed(owner.select(full(), set, preferred)))
        owner.select(unknown(), set, preferred)
        assertEquals("a new admission clears the prior observation before it computes", listOf(null, null), during)
        assertEquals("the newer observation replaces it", StorageCopySelection.NoMatchingCopy(preferred),
            owner.retained())
    }

    @Test fun cancelAfterPublicationClearsRetainedButCannotRevokeTheReturnedObservation() {
        val owner = StorageCopySelectionOwner()
        val result = owner.select(full(), set, preferred)
        owner.cancel()
        assertNull("cancel after publication clears the retained observation", owner.retained())
        assertEquals("the returned observation is not revoked",
            StorageCopySelectionOwnerResult.Observed(direct(full())), result)
        assertEquals("the next attempt is fresh and observed", result, owner.select(full(), set, preferred))
    }

    @Test fun sequentialAttemptsAreEachAdmittedFresh() {
        val checkpoint = SelectionCheckpoint()
        val owner = StorageCopySelectionOwner(checkpoint)
        val results = List(ATTEMPTS) { owner.select(full(), set, preferred) }
        assertEquals("a second attempt after the first unwound is admitted",
            List(ATTEMPTS) { StorageCopySelectionOwnerResult.Observed(direct(full())) }, results)
        assertEquals("each admitted attempt computed once", ATTEMPTS, checkpoint.calls.get())
        assertEquals("the last observation is retained", direct(full()), owner.retained())
    }

    private companion object {
        const val ATTEMPTS = 3
    }
}
