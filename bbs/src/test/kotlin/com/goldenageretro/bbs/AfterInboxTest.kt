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

import com.goldenageretro.peer.relay.RelayPool
import java.net.URI
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Combined unopened AFTER budget and route provenance (baseline703); no Session or socket processing. */
class AfterInboxTest {
    private val origin = RelayPool.Origin(URI("wss://owned.invalid/selected"), 7)
    private val owner = Any()

    @Test fun legacyOnlyRetainsItsOriginalSixtyFourCapAndFifo() {
        val inbox = AfterInbox()
        repeat(64) { assertTrue(inbox.offerLegacy(byteArrayOf(it.toByte()))) }
        assertFalse(inbox.offerLegacy(byteArrayOf(99)))
        assertEquals(64, inbox.size)
        repeat(64) { assertArrayEquals(byteArrayOf(it.toByte()), inbox.pollLegacy()) }
        assertNull(inbox.pollLegacy())
    }

    @Test fun bothRoutesShareOneBudgetAndLegacyDequeuesFirst() {
        val inbox = AfterInbox()
        repeat(32) {
            assertTrue(inbox.offerSelected(byteArrayOf(it.toByte()), origin, owner))
            assertTrue(inbox.offerLegacy(byteArrayOf((it + 32).toByte())))
        }
        assertEquals(64, inbox.size)
        assertFalse("not64 per route", inbox.offerSelected(byteArrayOf(99), origin, owner))
        repeat(32) {
            val signal = checkNotNull(inbox.pollSignal())
            assertFalse(signal.selected)
            assertArrayEquals(byteArrayOf((it + 32).toByte()), signal.packet)
        }
        repeat(32) {
            val signal = checkNotNull(inbox.pollSignal())
            assertTrue(signal.selected)
            assertArrayEquals(byteArrayOf(it.toByte()), signal.packet)
            assertEquals(origin, signal.origin)
            assertSame(owner, signal.poolOwner)
        }
        assertNull(inbox.pollSignal())
    }

    @Test fun fullSelectedInputYieldsOneUnopenedEntryToLegacyWithoutGrowing() {
        val inbox = AfterInbox()
        repeat(64) { inbox.offerSelected(byteArrayOf(it.toByte()), origin, owner) }
        assertTrue(inbox.offerLegacy(byteArrayOf(100)))
        assertEquals(64, inbox.size)
        assertArrayEquals(byteArrayOf(100), inbox.pollSignal()!!.packet)
        repeat(63) { assertArrayEquals(byteArrayOf((it + 1).toByte()), inbox.pollSignal()!!.packet) }
        assertNull(inbox.pollSignal())
    }

    @Test fun aFullLegacyInboxCannotBeExpandedOrEvictedByEitherRoute() {
        val inbox = AfterInbox()
        repeat(64) { inbox.offerLegacy(byteArrayOf(it.toByte())) }
        assertFalse(inbox.offerSelected(byteArrayOf(99), origin, owner))
        assertFalse(inbox.offerLegacy(byteArrayOf(100)))
        repeat(64) { assertArrayEquals(byteArrayOf(it.toByte()), inbox.pollSignal()!!.packet) }
    }

    @Test fun compatibilityPollingNeverConsumesOrStripsSelectedProvenance() {
        val inbox = AfterInbox()
        inbox.offerSelected(byteArrayOf(1), origin, owner)
        assertNull(inbox.pollLegacy())
        assertEquals(1, inbox.size)
        inbox.offerLegacy(byteArrayOf(2))
        assertArrayEquals(byteArrayOf(2), inbox.pollLegacy())
        assertNull(inbox.pollLegacy())
        val selected = checkNotNull(inbox.pollSignal())
        assertTrue(selected.selected)
        assertEquals(origin, selected.origin)
        assertSame(owner, selected.poolOwner)
        assertArrayEquals(byteArrayOf(1), selected.packet)
    }

    @Test fun storedAndExposedPacketsAreDefensiveCopies() {
        val inbox = AfterInbox()
        val input = byteArrayOf(1, 2, 3)
        inbox.offerSelected(input, origin, owner)
        input[0] = 9
        val signal = checkNotNull(inbox.pollSignal())
        val exposed = signal.packet
        exposed[1] = 9
        assertArrayEquals(byteArrayOf(1, 2, 3), signal.packet)
        assertEquals(origin, signal.origin)
        assertSame(owner, signal.poolOwner)
    }

    @Test fun retirementClearsAndPermanentlyRefusesBothRoutes() {
        val inbox = AfterInbox()
        inbox.offerLegacy(byteArrayOf(1))
        inbox.offerSelected(byteArrayOf(2), origin, owner)
        inbox.retire(); inbox.retire()
        assertFalse(inbox.active)
        assertEquals(0, inbox.size)
        assertFalse(inbox.offerLegacy(byteArrayOf(3)))
        assertFalse(inbox.offerSelected(byteArrayOf(4), origin, owner))
        assertNull(inbox.pollLegacy())
        assertNull(inbox.pollSignal())
    }

    @Test fun priorityDoesNotReorderInsideEitherRoute() {
        val inbox = AfterInbox()
        inbox.offerSelected(byteArrayOf(1), origin, owner)
        inbox.offerLegacy(byteArrayOf(2))
        inbox.offerSelected(byteArrayOf(3), origin, owner)
        inbox.offerLegacy(byteArrayOf(4))
        assertEquals(listOf(2, 4, 1, 3), List(4) { inbox.pollSignal()!!.packet.single().toInt() })
    }
}
