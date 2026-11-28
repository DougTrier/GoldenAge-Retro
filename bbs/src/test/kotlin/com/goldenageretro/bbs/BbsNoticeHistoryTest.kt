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

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Existing INV-296 fresh-watcher correction: independently reopened durable stores, never user state. */
class BbsNoticeHistoryTest {
    @get:Rule val temp = TemporaryFolder()
    private val key = "ab".repeat(32)
    private fun store() = BbsStateStore(temp.root, {})
    private fun fresh() = BbsNoticeHistory(store())

    @Test fun reopenedOwnerSuppressesUntilTheExactFiveMinuteBoundary() {
        assertTrue(fresh().reserve(key, 1_000_000))
        assertFalse(fresh().reserve(key, 1_060_000))
        assertFalse(fresh().reserve(key, 1_299_999))
        assertTrue(fresh().reserve(key, 1_300_000))
    }

    @Test fun eitherSlotRetainsEveryActuallyPublishedReservation() {
        assertTrue(fresh().reserve(key, 1_000_000))
        val second = "cd".repeat(32)
        assertTrue(fresh().reserve(second, 1_010_000))
        File(temp.root, BbsStateStore.SLOTS[0]).writeText("corrupt copy")
        assertFalse(fresh().reserve(key, 1_020_000))
        assertFalse(fresh().reserve(second, 1_020_000))
    }

    // Decision 6 (October 13): a time stored in the future is treated as now, so a clock set back quiets a friend for
    // one period from when it is seen, never until the clock catches up.
    @Test fun aBackwardClockQuietsForOnePeriodFromWhenItIsSeen() {
        assertTrue(fresh().reserve(key, 1_000_000))
        assertFalse(fresh().reserve(key, 999_999))
        assertFalse(fresh().reserve(key, 0))
        assertFalse(fresh().reserve(key, 299_999))
        assertTrue(fresh().reserve(key, 300_000))
    }

    @Test fun failedSecondSlotFlushNeverGrantsPublicationOrLosesTheReservation() {
        var flushes = 0
        val failing = BbsStateStore(temp.root, { if (++flushes == 2) throw IOException("fixture flush") })
        try {
            BbsNoticeHistory(failing).reserve(key, 1_000_000)
            throw AssertionError("a failed durable reservation cannot grant publication")
        } catch (_: IOException) { }
        assertEquals(2, flushes)
        assertFalse(fresh().reserve(key, 1_060_000))
    }

    @Test fun malformedChecksummedHistoryIsRetainedAndNeverResetsOnAnotherOpen() {
        store().save(mapOf("version" to 1L, "notice_times" to mapOf(key to "wrong kind")))
        assertFalse(fresh().reserve(key, 1_000_000))
        val kept = temp.root.listFiles()!!.filter { it.name.startsWith("unreadable-") }
            .associate { it.name to it.readText() }
        assertEquals(1, kept.size)
        assertFalse(fresh().reserve(key, 1_060_000))
        assertEquals(kept, temp.root.listFiles()!!.filter { it.name.startsWith("unreadable-") }
            .associate { it.name to it.readText() })
    }

    @Test fun corruptCopiesCannotBecomeAnEmptyHistoryAfterReopening() {
        BbsStateStore.SLOTS.forEach { File(temp.root, it).writeText("damaged fixture") }
        assertFalse(fresh().reserve(key, 1_000_000))
        assertFalse(fresh().reserve(key, 1_060_000))
        assertEquals(2, temp.root.listFiles()!!.count { it.name.startsWith("unreadable-") })
    }

    @Test fun fullActiveCapacityNeverEvictsAnUnexpiredFriend() {
        val times = (0 until BbsNoticeHistory.MAX_FRIENDS).associate { it.toString(16).padStart(64, '0') to 1_000_000L }
        store().save(mapOf("version" to 1L, "notice_times" to times))
        store().save(mapOf("version" to 1L, "notice_times" to times))
        assertFalse(fresh().reserve(key, 1_060_000))
        assertFalse(fresh().reserve(times.keys.first(), 1_060_000))
        assertTrue(fresh().reserve(key, 1_300_000))
    }

    // ---- F1/F2 correction (IMPLEMENTATION-BASELINE-305): exact recovery acknowledgment and the global quiet period ----

    private val other = "cd".repeat(32)
    private fun damage() = BbsStateStore.SLOTS.forEachIndexed { index, name -> File(temp.root, name).writeText("damaged-$index") }
    private fun originals() = temp.root.listFiles()!!.filter { it.isFile && it.name.matches(Regex("unreadable-[0-9]+-state-[ab]")) }
        .associate { it.name to java.security.MessageDigest.getInstance("SHA-256").digest(it.readBytes()).toList() }
    private fun damaged(now: Long): BbsNoticeHistory.Recovery {
        val status = fresh().status(now)
        assertTrue("damage is reported, not cleared: $status", status is BbsNoticeHistory.Status.Damaged)
        return (status as BbsNoticeHistory.Status.Damaged).recovery
    }

    @Test fun damageIsVisibleAndOnlyAnExactAcknowledgmentResumesNoticesAfterTheFullQuietPeriod() {
        assertTrue(fresh().status(1_000_000) is BbsNoticeHistory.Status.Clear)
        damage()
        val shown = damaged(1_000_000)
        assertEquals(2, shown.keptAside)
        val before = originals()
        assertEquals(2, before.size)
        assertFalse("never automatically acknowledged", fresh().reserve(key, 5_000_000))
        assertTrue(damaged(5_000_000).keptAside == 2)
        assertTrue(fresh().acknowledge(shown, 2_000_000))
        assertTrue(fresh().status(2_000_000) is BbsNoticeHistory.Status.Paused)
        assertFalse("unknown lost times: every friend waits", fresh().reserve(key, 2_000_000))
        assertFalse(fresh().reserve(other, 2_299_999))
        assertTrue(fresh().status(2_299_999) is BbsNoticeHistory.Status.Paused)
        assertTrue(fresh().reserve(other, 2_300_000))
        assertTrue(fresh().status(2_300_000) is BbsNoticeHistory.Status.Clear)
        assertEquals("damaged originals are never changed or removed", before, originals())
    }

    @Test fun malformedChecksummedContentBecomesAVisibleOccurrence() {
        store().save(mapOf("version" to 1L, "notice_times" to mapOf(key to 1_000_000L), "unexpected" to 1L))
        assertEquals(1, damaged(1_000_000).keptAside)
        store().save(mapOf("version" to 1L, "notice_times" to emptyMap<String, Long>(), "quiet_since" to -1L))
        assertEquals("a second malformed copy is a new, larger occurrence", 2, damaged(1_000_000).keptAside)
    }

    @Test fun aFailedDurableAcknowledgmentKeepsTheWarningAndTheOriginals() {
        damage()
        val shown = damaged(1_000_000)
        val before = originals()
        val blocked = File(temp.root, "recovery-b").apply { assertTrue(mkdir()) }
        val keep = File(blocked, "owned").apply { writeText("obstruction") }
        try {
            fresh().acknowledge(shown, 2_000_000)
            throw AssertionError("a failed durable acknowledgment must be reported")
        } catch (_: IOException) { }
        assertEquals("the warning stays", 2, damaged(2_000_000).keptAside)
        assertFalse(fresh().reserve(key, 3_000_000))
        assertEquals(before, originals())
        assertTrue(keep.delete()); assertTrue(blocked.delete())
        assertTrue(fresh().acknowledge(damaged(3_000_000), 3_000_000))
        assertFalse("the quiet period starts at the successful acknowledgment", fresh().reserve(key, 3_299_999))
        assertTrue(fresh().reserve(key, 3_300_000))
        assertEquals(before, originals())
    }

    @Test fun newDamageRefusesAnOlderShownOccurrence() {
        damage()
        val old = damaged(1_000_000)
        damage()
        assertFalse("later damage invalidates the earlier occurrence", fresh().acknowledge(old, 2_000_000))
        val current = damaged(2_000_000)
        assertEquals(4, current.keptAside)
        assertFalse(fresh().reserve(key, 9_000_000))
        assertTrue(fresh().acknowledge(current, 2_000_000))
        assertFalse(fresh().reserve(key, 2_000_000))
    }

    @Test fun anInterruptedTwoSlotQuietPublicationNeverGrantsANoticeOrAcknowledges() {
        damage()
        val shown = damaged(1_000_000)
        var flushes = 0
        // Flush 1 is the pending-recovery scan's, 2 the first quiet slot's; the second quiet slot's flush (3) fails.
        val failing = BbsStateStore(temp.root, { if (++flushes == 3) throw IOException("fixture flush") })
        try {
            BbsNoticeHistory(failing).acknowledge(shown, 2_000_000)
            throw AssertionError("an interrupted quiet publication must be reported")
        } catch (_: IOException) { }
        assertEquals(3, flushes)
        assertEquals("not acknowledged", 2, damaged(2_000_000).keptAside)
        assertFalse(fresh().reserve(key, 9_000_000))
        assertTrue(fresh().acknowledge(damaged(2_500_000), 2_500_000))
        assertFalse(fresh().reserve(key, 2_799_999))
        assertTrue(fresh().reserve(key, 2_800_000))
    }

    @Test fun eitherSlotRetainsTheQuietPeriodAndEveryKnownReservation() {
        assertTrue(fresh().reserve(key, 1_000_000))
        // Unrelated preserved damage evidence makes recovery pending while the journal itself stays readable.
        File(temp.root, "unreadable-100-state-a").writeText("preserved original")
        val shown = damaged(950_000)
        assertEquals(1, shown.keptAside)
        // The clock went back: the acknowledgment's quiet period ends before the friend's own reservation does.
        assertTrue(fresh().acknowledge(shown, 950_000))
        File(temp.root, BbsStateStore.SLOTS[0]).writeText("corrupt newest copy")
        File(temp.root, BbsStateStore.SLOTS[1]).let { slot ->
            assertTrue("both slots hold the quiet journal", slot.readText().contains("quiet_since"))
        }
        assertFalse(fresh().reserve(other, 1_249_999))
        assertFalse("the known friend is still within their own five minutes", fresh().reserve(key, 1_250_000))
        assertTrue(fresh().reserve(other, 1_250_000))
        assertTrue(fresh().reserve(key, 1_300_000))
    }

    // Decision 6: a global quiet period stored in the future is treated as now and lasts one period from then.
    @Test fun aBackwardClockQuietsTheGlobalPeriodForOnePeriodFromWhenItIsSeen() {
        damage()
        assertTrue(fresh().acknowledge(damaged(2_000_000), 2_000_000))
        assertFalse(fresh().reserve(key, 1_000_000))
        assertTrue(fresh().status(1_000_000) is BbsNoticeHistory.Status.Paused)
        assertTrue(fresh().reserve(key, 1_300_000))
        // Later preserved damage evidence; a second acknowledgment starts its quiet period at its own time.
        File(temp.root, "unreadable-4000000000000-state-b").writeText("later preserved original")
        assertTrue(fresh().acknowledge(damaged(1_500_000), 1_500_000))
        assertFalse(fresh().reserve(key, 1_799_999))
        assertTrue(fresh().reserve(key, 1_800_000))
    }
}
