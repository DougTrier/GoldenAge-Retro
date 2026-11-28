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

package com.goldenageretro.bbs

import org.junit.Assert.*
import org.junit.Test

/** Pure lifecycle regressions; app instrumentation also compiles the exact Android production holder. */
class BbsReceivingSlotTest {
    private class Slot {
        val type = Class.forName("com.goldenageretro.bbs.android.BbsReceivingSlot")
        val value = type.getDeclaredConstructor().also { it.isAccessible = true }.newInstance()
        fun invoke(name: String, vararg args: Any?): Any? = type.declaredMethods.single { it.name == name }
            .also { it.isAccessible = true }.invoke(value, *args)
        fun reserve(): Any? = invoke("reserve")
        fun bind(lease: Any, owner: Any, snapshot: () -> BbsReceivingRetirement, revoke: () -> Unit) {
            invoke("bind", lease, owner, snapshot, revoke)
        }
        fun retire(owner: Any) { invoke("retire", owner) }
        fun refresh() { invoke("refresh") }
    }
    private val clean = BbsReceivingRetirement(false, true, true, true, false)

    @Test(timeout = 5000) fun activeNeverStartedCannotRelease() {
        val slot = Slot(); val owner = Any()
        slot.bind(checkNotNull(slot.reserve()), owner, { clean }, {})
        slot.refresh()
        assertNull("active owner still owns its target even before a storage thread starts", slot.reserve())
        slot.retire(owner)
        assertNotNull("explicit retirement plus all four terminal facts releases", slot.reserve())
    }

    @Test(timeout = 5000) fun heldOrUnknownCleanupCannotRelease() {
        val slot = Slot(); val owner = Any()
        var state = clean.copy(workerStarted = true, workerThreadEnded = false)
        slot.bind(checkNotNull(slot.reserve()), owner, { state }, {})
        slot.retire(owner)
        assertNull(slot.reserve())
        state = state.copy(workerThreadEnded = true, cleanupKnown = false)
        slot.refresh(); assertNull("thread exit cannot waive uncertain cleanup", slot.reserve())
        state = state.copy(cleanupKnown = true, quarantined = true)
        slot.refresh(); assertNull("quarantine remains occupied", slot.reserve())
        state = state.copy(quarantined = false)
        slot.refresh(); assertNotNull(slot.reserve())
    }

    @Test(timeout = 5000) fun noFinalizationCannotRelease() {
        val slot = Slot(); val owner = Any()
        var state = clean.copy(workerFinalized = false)
        slot.bind(checkNotNull(slot.reserve()), owner, { state }, {})
        slot.retire(owner); assertNull(slot.reserve())
        state = clean; slot.refresh(); assertNotNull(slot.reserve())
    }

    @Test(timeout = 5000) fun staleRetirementCannotRevokeReplacement() {
        val slot = Slot(); val old = Any(); val current = Any(); var revocations = 0
        slot.bind(checkNotNull(slot.reserve()), old, { clean }, {})
        slot.retire(old)
        slot.bind(checkNotNull(slot.reserve()), current, { clean }, { revocations++ })
        slot.retire(old)
        assertEquals(0, revocations); assertNull(slot.reserve())
        slot.retire(current); assertEquals(1, revocations); assertNotNull(slot.reserve())
    }

    @Test(timeout = 5000) fun revocationFailureRetainsOwner() {
        val slot = Slot(); val owner = Any()
        slot.bind(checkNotNull(slot.reserve()), owner, { clean }, { throw IllegalStateException("held revocation") })
        try { slot.retire(owner); fail("must preserve revocation failure") }
        catch (failure: java.lang.reflect.InvocationTargetException) {
            assertEquals("held revocation", failure.cause?.message)
        }
        slot.refresh(); assertNull(slot.reserve())
    }

    @Test(timeout = 5000) fun failedConstructionAndCurrentHostRemainReserved() {
        val slot = Slot(); val lease = checkNotNull(slot.reserve())
        slot.invoke("retireFinalizedOtherThan", null)
        assertNull("unknown constructor cannot manufacture terminal cleanup", slot.reserve())
        val owner = Any(); slot.bind(lease, owner, { clean }, {})
        slot.invoke("retireFinalizedOtherThan", owner); assertNull(slot.reserve())
        slot.invoke("retireFinalizedOtherThan", null); assertNotNull(slot.reserve())
    }
}
