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

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The device's clock set back and forward under everything the BBS keeps (IMPLEMENTATION-BASELINE-530; INV-222, INV-322;
 * SUSTAINED-ABUSE-CONTRACT.md AV-11). [wall] is the clock a person or the network may change; [elapsed] is the monotonic
 * one nobody can. Both are virtual, so every jump is exact (INV-265).
 */
class SteadyClockTest {
    @get:Rule val temp = TemporaryFolder()

    private var wall = 1_800_000_030_000L
    private var elapsed = 5_000L
    private val steady = SteadyClock({ wall }, { elapsed })

    private val hour = 3_600_000L
    private val day = 24 * hour
    private val year = 365 * day
    private fun fp(n: Int) = ByteArray(32).also(Random(n)::nextBytes)

    @Test fun theSteadyClockFollowsOnlyTheMonotonicClockWhileRunning() {
        val start = steady()
        assertEquals("it starts at the wall clock", wall, start)
        elapsed += 1_000
        wall -= hour
        assertEquals("set back an hour: it still moved on one second", start + 1_000, steady())
        wall -= day
        elapsed += 1_000
        assertEquals("set back a day: never backwards", start + 2_000, steady())
        wall += year
        assertEquals("set forward a year: nothing jumps", start + 2_000, steady())
        elapsed += 1_000
        assertEquals("and it never stands still", start + 3_000, steady())
    }

    @Test fun aNewStartTakesTheWallClockButNeverBelowTheSavedMark() {
        val mark = steady() + hour
        wall -= day // set back while Goldenage was not running
        val restarted = SteadyClock({ wall }, { elapsed })
        restarted.keepAtLeast(mark)
        assertEquals("never below the mark", mark, restarted())
        elapsed += 1_000
        assertEquals("and moving on from it", mark + 1_000, restarted())
        restarted.keepAtLeast(mark - day)
        assertEquals("a lower mark changes nothing", mark + 1_000, restarted())
    }

    /** INV-222: a clock set back neither extends an approval nor does one set forward cut it short while running. */
    @Test fun anApprovalRunsItsHourWhateverTheClockDoes() {
        val trust = TrustStore(steady)
        trust.approve(fp(1), TrustStore.Length.HOUR)
        assertTrue("the hour starts on the first call", trust.admit(fp(1)))
        wall += year
        elapsed += 59 * 60_000
        assertTrue("set forward a year: not cut short", trust.admit(fp(1)))
        assertFalse(trust.approvalOver(fp(1)))
        wall -= 2 * year
        elapsed += 2 * 60_000
        assertTrue("set back a year: the hour is still over", trust.approvalOver(fp(1)))
        assertFalse("and the friend asks again", trust.admit(fp(1)))
    }

    /** INV-222: a decline's cool-down ends on time when the clock is set back; nobody waits for the clock to catch up. */
    @Test fun aDeclineCoolDownEndsOnTimeWhenTheClockIsSetBack() {
        val trust = TrustStore(steady)
        trust.decline(fp(2))
        wall -= year
        elapsed += 599_000
        assertTrue(trust.recentlyDeclined(fp(2), 600_000))
        elapsed += 1_000
        assertFalse("ten minutes later, by the monotonic clock", trust.recentlyDeclined(fp(2), 600_000))
    }

    /** INV-322: a missed call is never removed early by a clock set forward, and is not kept for ever by one set back. */
    @Test fun aMissedCallIsKeptItsSevenDaysWhateverTheClockDoes() {
        val trust = TrustStore(steady)
        trust.recordMissed(fp(3), "Mike", "555-555-5555")
        wall += 30 * day
        assertEquals("set forward a month: still listed", 1, trust.missedCalls().size)
        wall -= year
        elapsed += TrustStore.MISSED_KEEP_MS - 1
        assertEquals(1, trust.missedCalls().size)
        elapsed += 1
        assertTrue("gone after seven days of time that really passed", trust.missedCalls().isEmpty())
    }

    /** INV-212, INV-322: a voice message is never deleted early by a clock set forward. */
    @Test fun aVoiceMessageIsKeptItsSevenDaysWhateverTheClockDoes() {
        val box = VoiceMailbox(steady)
        val files = VoiceCheckTest()
        assertTrue(box.setGreeting(files.voice(1_500)) is VoiceCheck.Result.Accepted && box.turnOn())
        assertEquals(VoiceMail.Result.KEPT, box.leave(fp(4), "Mike", "555-555-5555", files.voice(250)))
        wall += year
        assertEquals("set forward a year: still kept", 1, box.messages().size)
        wall -= 2 * year
        elapsed += VoiceMailbox.KEEP_MS
        assertTrue("gone after seven days of time that really passed", box.messages().isEmpty())
    }

    /**
     * INV-222 across a restart: the state keeps its mark, so a clock set back while Goldenage was not running does not
     * give a started approval its hour again.
     */
    @Test fun aRestartWithTheClockSetBackExtendsNoApproval() {
        val dir = temp.newFolder()
        val first = BbsState.open(BbsStateStore(dir, syncFolder = {}), steady)
        first.trust.approve(fp(5), TrustStore.Length.HOUR)
        assertTrue(first.trust.admit(fp(5)))
        first.persist()

        wall -= day // set back, and the app started again
        elapsed = 1_000
        val restarted = SteadyClock({ wall }, { elapsed })
        val second = BbsState.open(BbsStateStore(dir, syncFolder = {}), restarted)
        restarted.keepAtLeast(second.highWater)
        elapsed += 61 * 60_000
        assertFalse("the hour is over, not a day longer", second.trust.admit(fp(5)))
    }
}
