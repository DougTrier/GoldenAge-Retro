/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// T-case coverage (baseline 649): T70 (INV-70).
/**
 * The launch handoff's ownership gate (IMPLEMENTATION-BASELINE-249, 511): who may send a game, when a pending press is
 * retired, and how a return ends a RetroArch repeat. [LaunchOwnership] is process-wide, so every case releases what it
 * admitted, and [gateIsFreeAfterEachCase] proves the next case starts from a free gate. Pure JVM: the "send" is a counter
 * standing for Android's startActivity, which the device tests in GameLauncherTest exercise for real.
 */
class LaunchOwnershipTest {
    private var sends = 0

    /** Every case leaves no press in flight: a fresh press is admitted and released again. */
    @After fun gateIsFreeAfterEachCase() {
        val probe = LaunchOwnership.admit()
        assertNotNull("a case left a press in flight", probe)
        LaunchOwnership.release(checkNotNull(probe))
    }

    private fun admitted(): LaunchTicket = checkNotNull(LaunchOwnership.admit()) { "the gate was not free" }

    /** Admits a press, has Android "accept" its start, authorizes its one repeat and ends its launch call. */
    private fun sentWithRepeat(): Pair<LaunchTicket, Job> {
        val press = admitted()
        try {
            assertTrue(LaunchOwnership.startIfCurrent(press, null, repeat = false) { sends++ })
            return press to checkNotNull(LaunchOwnership.authorizeRepeat(press, null))
        } finally { LaunchOwnership.release(press) }
    }

    /**
     * INV-11, INV-12: one activation at a time. A press while another is in flight is Busy and makes no ticket; once the
     * first ends, the next press is a new identity, never the old one revived.
     */
    @Test fun aPressWhileAnotherIsInFlightIsBusyAndTheNextIsANewPress() {
        val first = admitted()
        try {
            assertNull("Busy while a press is in flight", LaunchOwnership.admit())
            assertTrue(LaunchOwnership.owns(first))
        } finally { LaunchOwnership.release(first) }
        assertTrue("a finished press is retired", first.retired)
        assertFalse(LaunchOwnership.owns(first))
        val second = admitted()
        try { assertNotSame("a new press is a new identity", first, second) } finally { LaunchOwnership.release(second) }
    }

    /**
     * INV-11, INV-12, INV-21: only the current press sends, once. A press that has ended never sends again, not even
     * when a newer press is in flight; the current one sends exactly once and is marked accepted.
     */
    @Test fun onlyTheCurrentPressSendsAndAnEndedOneNeverSendsAgain() {
        val ended = admitted()
        LaunchOwnership.release(ended)
        val current = admitted()
        try {
            assertFalse("an ended press never sends", LaunchOwnership.startIfCurrent(ended, null, repeat = false) { sends++ })
            assertTrue(LaunchOwnership.startIfCurrent(current, null, repeat = false) { sends++ })
            assertTrue("Android accepted it", current.accepted)
        } finally { LaunchOwnership.release(current) }
        assertFalse("nor after its own call ended", LaunchOwnership.startIfCurrent(current, null, repeat = false) { sends++ })
        assertEquals(1, sends)
    }

    /** INV-12, INV-13: a press whose caller (the screen's own job) was cancelled meanwhile sends nothing. */
    @Test fun aPressWhoseCallerWasCancelledSendsNothing() {
        val caller = Job().also { it.cancel() }
        val press = admitted()
        try {
            assertFalse(LaunchOwnership.startIfCurrent(press, caller, repeat = false) { sends++ })
            assertNull("nor may it authorize a repeat", LaunchOwnership.authorizeRepeat(press, caller))
        } finally { LaunchOwnership.release(press) }
        assertEquals(0, sends)
    }

    /**
     * INV-12, INV-21 (baseline 249 root C3): a screen stopping before the send retires the pending press, which then
     * sends nothing; once Android accepted the start the press can no longer be retired, so its acknowledgment and
     * return are kept.
     */
    @Test fun aStopRetiresAnUnsentPressButNeverOneAndroidAccepted() {
        val unsent = admitted()
        try {
            assertTrue(LaunchOwnership.retireBeforeDispatch(unsent))
            assertTrue(unsent.retired)
            assertFalse("a retired press sends nothing", LaunchOwnership.startIfCurrent(unsent, null, repeat = false) { sends++ })
            assertFalse(LaunchOwnership.owns(unsent))
        } finally { LaunchOwnership.release(unsent) }
        val accepted = admitted()
        try {
            assertTrue(LaunchOwnership.startIfCurrent(accepted, null, repeat = false) { sends++ })
            assertFalse("Android accepted it: not retired", LaunchOwnership.retireBeforeDispatch(accepted))
            assertFalse(accepted.retired)
            assertTrue("it still owns its record", LaunchOwnership.owns(accepted))
        } finally { LaunchOwnership.release(accepted) }
        assertEquals(1, sends)
    }

    /**
     * INV-21, INV-183: coming back from the emulator retires a pending RetroArch repeat, so the game just left is never
     * sent again; and a return while a press is in flight stops that press from authorizing a repeat of its own.
     */
    @Test fun aReturnRetiresThePendingRepeatAndAPressInFlightCannotAuthorizeOne() {
        val (left, repeat) = sentWithRepeat()
        assertFalse("still the authorized repeat owner after its call ended", left.retired)
        LaunchOwnership.returned()
        assertTrue("the return cancels the repeat", repeat.isCancelled)
        assertTrue(left.retired)
        assertNull(LaunchOwnership.claimRepeat(left))
        assertFalse(LaunchOwnership.startIfCurrent(left, null, repeat = true) { sends++ })
        val inFlight = admitted()
        try {
            assertTrue(LaunchOwnership.startIfCurrent(inFlight, null, repeat = false) { sends++ })
            LaunchOwnership.returned()
            assertTrue(inFlight.returnSeen)
            assertNull("a press that saw a return schedules no repeat", LaunchOwnership.authorizeRepeat(inFlight, null))
        } finally { LaunchOwnership.release(inFlight) }
        assertEquals("the two first sends only", 2, sends)
    }

    /** INV-11, INV-12 (baseline 249): a newer press retires an older press's pending repeat at once, before any IO. */
    @Test fun aNewerPressRetiresAnOlderPendingRepeat() {
        val (older, repeat) = sentWithRepeat()
        val newer = admitted()
        try {
            assertTrue(repeat.isCancelled)
            assertTrue(older.retired)
            assertNull(LaunchOwnership.claimRepeat(older))
            assertFalse(LaunchOwnership.startIfCurrent(older, null, repeat = true) { sends++ })
        } finally { LaunchOwnership.release(newer) }
        assertEquals(1, sends)
    }

    /**
     * INV-12, INV-183: the repeat callback is claimed once; a duplicate callback does nothing. The claimed repeat sends
     * once, and finishing it completes its own work and releases only its own ownership.
     */
    @Test fun theRepeatIsClaimedOnceSendsOnceAndFinishesCleanly() {
        val (press, repeat) = sentWithRepeat()
        try {
            assertFalse(LaunchOwnership.repeatClaimed(press))
            assertSame(repeat, LaunchOwnership.claimRepeat(press))
            assertTrue(LaunchOwnership.repeatClaimed(press))
            assertNull("a duplicate callback claims nothing", LaunchOwnership.claimRepeat(press))
            assertTrue(LaunchOwnership.startIfCurrent(press, null, repeat = true) { sends++ })
        } finally { LaunchOwnership.finishRepeat(press) }
        assertTrue(repeat.isCompleted)
        assertFalse("finished, not cancelled", repeat.isCancelled)
        assertTrue(press.retired)
        assertFalse(LaunchOwnership.startIfCurrent(press, null, repeat = true) { sends++ })
        assertEquals("the first send and one repeat", 2, sends)
    }

    /**
     * INV-11, INV-12: a press arriving while a start is underway is Busy at once, never queued behind it to send a
     * second time when the first returns (a held or repeated button).
     */
    @Test fun aPressDuringASendIsBusyAtOnceAndNeverQueues() {
        val inSend = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val other = Executors.newSingleThreadExecutor()
        try {
            val first = admitted()
            val sending = other.submit<Boolean> {
                try {
                    LaunchOwnership.startIfCurrent(first, null, repeat = false) {
                        sends++
                        inSend.countDown()
                        finish.await(WAIT_SECONDS, TimeUnit.SECONDS)
                    }
                } finally { LaunchOwnership.release(first) }
            }
            assertTrue("the first send started", inSend.await(WAIT_SECONDS, TimeUnit.SECONDS))
            val second = Executors.newSingleThreadExecutor()
            try {
                val press = second.submit<LaunchTicket?> { LaunchOwnership.admit() }
                assertNull("Busy at once, while the first is still sending", press.get(WAIT_SECONDS, TimeUnit.SECONDS))
            } finally { second.shutdownNow() }
            finish.countDown()
            assertTrue(sending.get(WAIT_SECONDS, TimeUnit.SECONDS))
        } finally {
            finish.countDown()
            other.shutdown()
            assertTrue(other.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS))
        }
        assertEquals("one send", 1, sends)
    }

    private companion object {
        const val WAIT_SECONDS = 5L
    }
}
