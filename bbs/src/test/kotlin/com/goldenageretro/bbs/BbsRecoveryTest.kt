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
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** INV-275/369: real owned files, exact occurrence acknowledgment and failed durability; not native fsync qualification. */
class BbsRecoveryTest {
    @get:Rule val temp = TemporaryFolder()
    private fun store(dir: File = temp.root) = BbsStateStore(dir, syncFolder = {})
    private fun open(store: BbsStateStore = store()) = BbsState.open(store, { 1_800_000_000_000L })
    private fun damage(dir: File = temp.root) = BbsStateStore.SLOTS.forEachIndexed { index, name ->
        File(dir, name).writeText("damaged-$index")
    }
    private fun count(state: BbsState) = (state.notices.firstOrNull { it is BbsState.Notice.Unreadable }
        as? BbsState.Notice.Unreadable)?.keptAside ?: 0
    private fun originals() = temp.root.listFiles()!!.filter { it.isFile && it.name.matches(Regex("unreadable-[0-9]+-state-[ab]")) }
        .associate { it.name to MessageDigest.getInstance("SHA-256").digest(it.readBytes()).toList() }
    private fun failure(action: () -> Unit): IOException {
        try { action() } catch (e: IOException) { return e }
        throw AssertionError("durability failure must be reported")
    }
    private fun record(sequence: Long, through: Long, version: Int = 1): ByteArray {
        val body = ByteBuffer.allocate(28).putLong(0x474142425341434bL).putInt(version)
            .putLong(sequence).putLong(through).array()
        return body + MessageDigest.getInstance("SHA-256").digest(body)
    }

    @Test fun acknowledgmentSurvivesReopenWithoutWritingAReplacementStateOrChangingOriginals() {
        damage()
        val state = open()
        val before = originals()
        assertTrue(state.acknowledgeUnreadable(state.notices))
        assertNull(state.notice)
        assertTrue("acknowledgment cannot write recovered state", BbsStateStore.SLOTS.none { File(temp.root, it).exists() })
        assertEquals(0, count(open()))
        state.name = "A later ordinary edit"
        state.persist()
        val again = open()
        assertEquals("A later ordinary edit", again.name)
        assertEquals(0, count(again))
        assertEquals(before, originals())
    }

    @Test fun anOlderOccurrenceCannotAcknowledgeNewDamageEvenThroughItsOriginalStateObject() {
        damage()
        val old = open()
        val shown = old.notices
        damage()
        val current = open()
        assertEquals(4, count(current))
        assertFalse("later copies invalidate the exact earlier occurrence", old.acknowledgeUnreadable(shown))
        assertFalse("a different list has no acknowledgment authority", current.acknowledgeUnreadable(current.notices.toList()))
        assertEquals(4, count(open()))
        assertTrue(current.acknowledgeUnreadable(current.notices))
        assertEquals(0, count(open()))
    }

    @Test fun identicalLaterDamageIsANewOccurrenceAfterDurableAcknowledgment() {
        damage()
        val first = open()
        val shown = first.notices
        val before = originals()
        assertTrue(first.acknowledgeUnreadable(shown))
        damage()
        val later = open()
        assertEquals("same damaged bytes must not inherit the old acknowledgment", 2, count(later))
        assertFalse(first.acknowledgeUnreadable(shown))
        assertEquals(before, originals().filterKeys { it in before })
        assertEquals(4, originals().size)
        assertTrue(later.acknowledgeUnreadable(later.notices))
        assertEquals(0, count(open()))
    }

    @Test fun anActualBlockedJournalRenameKeepsTheNoticeUntilTheExactRequestIsRetried() {
        damage()
        val state = open()
        val shown = state.notices
        val before = originals()
        val blocked = File(temp.root, "recovery-b").apply { assertTrue(mkdir()) }
        val keep = File(blocked, "owned").apply { writeText("obstruction") }
        failure { state.acknowledgeUnreadable(shown) }
        assertSame(shown, state.notices)
        assertEquals(2, count(open()))
        assertEquals(before, originals())
        assertTrue(keep.delete()); assertTrue(blocked.delete())
        assertTrue(state.acknowledgeUnreadable(shown))
        assertEquals(0, count(open()))
        assertEquals(before, originals())
    }

    @Test fun retryRequiresAnAcceptedOccurrenceAndKeepsItsOriginalErrorUntilDurableSuccess() {
        damage()
        val state = open()
        val shown = state.notices
        val before = originals()
        assertFalse("an unseen notice cannot be automatically accepted", state.retryUnreadableAcknowledgment())
        assertEquals(2, count(open()))
        val blocked = File(temp.root, "recovery-b").apply { assertTrue(mkdir()) }
        val keep = File(blocked, "owned").apply { writeText("obstruction") }
        val problem = failure { state.acknowledgeUnreadable(shown) }
        assertSame(problem, state.acknowledgmentProblem)
        assertNull(state.writeProblem)
        assertSame(shown, state.notices)
        assertTrue(keep.delete()); assertTrue(blocked.delete())
        assertTrue(state.retryUnreadableAcknowledgment())
        assertNull(state.acknowledgmentProblem)
        assertFalse(state.retryUnreadableAcknowledgment())
        assertEquals(0, count(open()))
        assertEquals(before, originals())
        assertTrue(BbsStateStore.SLOTS.none { File(temp.root, it).exists() })
    }

    @Test fun aForeignRequestKeepsFailedIntentButNewDamageRequiresANewExplicitAcknowledgment() {
        damage()
        val state = open()
        val shown = state.notices
        val blocked = File(temp.root, "recovery-b").apply { assertTrue(mkdir()) }
        val keep = File(blocked, "owned").apply { writeText("obstruction") }
        val problem = failure { state.acknowledgeUnreadable(shown) }
        assertFalse(state.acknowledgeUnreadable(shown.toList()))
        assertSame(problem, state.acknowledgmentProblem)
        assertTrue(keep.delete()); assertTrue(blocked.delete())
        damage()
        assertEquals(4, count(open()))
        val before = originals()
        assertFalse("stale retry must publish new damage instead of accepting it", state.retryUnreadableAcknowledgment())
        assertEquals(4, count(state))
        assertNull(state.acknowledgmentProblem)
        assertFalse("the newer warning was not accepted", state.retryUnreadableAcknowledgment())
        assertFalse(state.acknowledgeUnreadable(shown))
        assertEquals(4, count(open()))
        assertTrue(state.acknowledgeUnreadable(state.notices))
        assertEquals(0, count(open()))
        assertEquals(before, originals())
    }

    @Test fun anOrdinarySaveClearsOnlyItsOwnFailureAndNeverAcknowledgesPendingRecovery() {
        damage()
        val state = open()
        state.name = "Original ordinary edit"
        state.persist()
        val data = File(temp.root, "state-a").apply { assertTrue(mkdir()) }
        val dataKeep = File(data, "owned").apply { writeText("data obstruction") }
        state.name = "Desired ordinary edit"
        val dataProblem = failure { state.persist() }
        val receipt = File(temp.root, "recovery-b").apply { assertTrue(mkdir()) }
        val receiptKeep = File(receipt, "owned").apply { writeText("receipt obstruction") }
        val receiptProblem = failure { state.acknowledgeUnreadable(state.notices) }
        assertSame(dataProblem, state.writeProblem)
        assertSame(receiptProblem, state.acknowledgmentProblem)
        assertTrue(dataKeep.delete()); assertTrue(data.delete())
        state.persist()
        assertNull(state.writeProblem)
        assertSame(receiptProblem, state.acknowledgmentProblem)
        assertEquals("Desired ordinary edit", open().name)
        assertEquals(2, count(open()))
        val saved = File(temp.root, "state-a").readBytes()
        assertTrue(receiptKeep.delete()); assertTrue(receipt.delete())
        assertTrue(state.retryUnreadableAcknowledgment())
        assertArrayEquals(saved, File(temp.root, "state-a").readBytes())
        assertNull(state.acknowledgmentProblem)
        assertEquals(0, count(open()))
    }

    @Test fun failedDataFlushReportsItsActualErrorAndCannotPublishAcknowledgment() {
        damage()
        var blocked = true
        val problem = IOException("owned data-flush failure")
        val order = mutableListOf<String>()
        val store = BbsStateStore(temp.root, syncFolder = { order += "folder" }, syncData = {
            order += "data"
            if (blocked) throw problem else it.fd.sync()
        })
        val state = open(store)
        val shown = state.notices
        order.clear()
        assertSame(problem, failure { state.acknowledgeUnreadable(shown) })
        assertSame(shown, state.notices)
        assertEquals(listOf("data"), order)
        assertEquals(2, count(open()))
        blocked = false
        order.clear()
        assertTrue(state.acknowledgeUnreadable(shown))
        assertEquals(listOf("data", "folder"), order)
        assertEquals(0, count(open()))
    }

    @Test fun aFailedFolderFlushKeepsTheShownNoticeAndRetryFlushesWithoutRewritingState() {
        damage()
        var blocked = false
        var dataWrites = 0
        var folderFlushes = 0
        val problem = IOException("owned folder-flush failure")
        val store = BbsStateStore(temp.root, syncFolder = {
            folderFlushes++
            if (blocked) throw problem
        }, syncData = { dataWrites++; it.fd.sync() })
        val state = open(store)
        val shown = state.notices
        blocked = true
        assertSame(problem, failure { state.acknowledgeUnreadable(shown) })
        assertSame(shown, state.notices)
        assertEquals(2, count(state))
        val flushesBeforeRetry = folderFlushes
        blocked = false
        assertTrue(state.acknowledgeUnreadable(shown))
        assertEquals(flushesBeforeRetry + 1, folderFlushes)
        assertEquals(1, dataWrites)
        assertTrue(BbsStateStore.SLOTS.none { File(temp.root, it).exists() })
        assertEquals(0, count(open()))
    }

    @Test fun freshOpenMustConfirmAReceiptDirectoryBeforeTrustingItsWatermark() {
        damage()
        var blocked = false
        var flushes = 0
        val problem = IOException("owned receipt directory remains unavailable")
        val store = BbsStateStore(temp.root, syncFolder = {
            flushes++
            if (blocked) throw problem
        })
        val state = open(store)
        val before = originals()
        blocked = true
        assertSame(problem, failure { state.acknowledgeUnreadable(state.notices) })
        val journal = File(temp.root, "recovery-b").readBytes()
        assertSame("a readable receipt cannot bypass failed directory durability", problem, failure { open(store) })
        blocked = false
        val beforeReopen = flushes
        assertEquals(0, count(open(store)))
        assertEquals("fresh load confirms its receipt entry before dismissing", beforeReopen + 1, flushes)
        assertArrayEquals(journal, File(temp.root, "recovery-b").readBytes())
        assertEquals(before, originals())
        assertTrue("loading cannot save recovered main state", BbsStateStore.SLOTS.none { File(temp.root, it).exists() })
    }

    @Test fun aDamagedNewestJournalFallsBackAndIsPreservedBeforeReplacement() {
        damage()
        open().let { assertTrue(it.acknowledgeUnreadable(it.notices)) }
        damage()
        open().let { assertTrue(it.acknowledgeUnreadable(it.notices)) }
        val before = originals()
        val corrupt = "damaged-newest-journal".toByteArray()
        File(temp.root, "recovery-a").writeBytes(corrupt)
        val state = open()
        assertEquals("only newer originals resurface from the older valid watermark", 2, count(state))
        assertTrue(state.acknowledgeUnreadable(state.notices))
        val kept = temp.root.listFiles()!!.single { it.name.startsWith("unreadable-ack-") }
        assertArrayEquals(corrupt, kept.readBytes())
        assertEquals(before, originals())
        assertEquals(0, count(open()))
    }

    @Test fun twoDamagedJournalsResurfaceOriginalsAndNeitherIsOverwrittenWithoutPreservation() {
        damage()
        open().let { assertTrue(it.acknowledgeUnreadable(it.notices)) }
        val a = "bad-journal-a".toByteArray()
        val b = "bad-journal-b".toByteArray()
        File(temp.root, "recovery-a").writeBytes(a)
        File(temp.root, "recovery-b").writeBytes(b)
        val state = open()
        assertEquals(2, count(state))
        assertArrayEquals(a, File(temp.root, "recovery-a").readBytes())
        assertArrayEquals(b, File(temp.root, "recovery-b").readBytes())
        assertTrue(state.acknowledgeUnreadable(state.notices))
        damage()
        open().let { assertTrue(it.acknowledgeUnreadable(it.notices)) }
        val kept = temp.root.listFiles()!!.filter { it.name.startsWith("unreadable-ack-") }.map { it.readBytes().toList() }
        assertTrue(a.toList() in kept); assertTrue(b.toList() in kept)
        assertEquals(4, originals().size)
        assertEquals(0, count(open()))
    }

    @Test fun theFixedJournalDecoderRefusesShortLongWrongVersionSignsAndChecksum() {
        val valid = record(1, 100)
        val bad = listOf(valid.copyOf(59), valid + 0.toByte(), ByteArray(1 shl 20), record(1, 100, 2),
            record(0, 100), record(-1, 100), record(1, -1), valid.copyOf().also { it[59] = (it[59] + 1).toByte() })
        for ((index, bytes) in (bad + valid).withIndex()) {
            val dir = temp.newFolder("decoder-$index")
            File(dir, "unreadable-100-state-a").writeText("legacy-original")
            File(dir, "recovery-b").writeBytes(bytes)
            assertEquals("decoder fixture $index", if (index < bad.size) 1 else 0, count(open(store(dir))))
            assertArrayEquals(bytes, File(dir, "recovery-b").readBytes())
        }
    }

    @Test fun legacyEpochZeroAndFutureStampsSurviveClockRollbackAndUnknownNamesAreNotCounted() {
        val future = 4_000_000_000_000L
        File(temp.root, "unreadable-0-state-b").writeText("epoch-zero-original")
        File(temp.root, "unreadable-$future-state-a").writeText("legacy-original")
        File(temp.root, "unreadable-invalid-state-b").writeText("unrelated")
        File(temp.root, "unreadable-12-state-b").mkdir()
        File(temp.root, "unreadable-ack-ignore").writeText("unrelated-journal")
        val legacy = open()
        assertEquals("no durable acknowledgment exists, including epoch zero", 2, count(legacy))
        assertTrue(legacy.acknowledgeUnreadable(legacy.notices))
        damage()
        val newer = open()
        assertEquals(2, count(newer))
        val stamps = originals().keys.map { it.split('-')[1].toLong() }
        assertTrue(stamps.filter { it != future && it != 0L }.all { it > future })
    }

    @Test fun exhaustedOccurrenceOrJournalSequenceRefusesWholeWithoutLosingOriginals() {
        File(temp.root, "unreadable-${Long.MAX_VALUE}-state-a").writeText("last-occurrence")
        damage()
        failure { open() }
        BbsStateStore.SLOTS.forEachIndexed { index, name ->
            assertEquals("damaged-$index", File(temp.root, name).readText())
        }
        assertEquals(1, originals().size)
        val dir = temp.newFolder("exhausted-journal")
        File(dir, "unreadable-100-state-a").writeText("legacy-original")
        val lastRecord = record(Long.MAX_VALUE, 0)
        File(dir, "recovery-a").writeBytes(lastRecord)
        val state = open(store(dir))
        failure { state.acknowledgeUnreadable(state.notices) }
        assertEquals(1, count(state))
        assertArrayEquals(lastRecord, File(dir, "recovery-a").readBytes())
        assertFalse(File(dir, "recovery-b").exists())
    }
}
