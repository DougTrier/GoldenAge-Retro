/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.ShelfChange
import com.goldenageretro.persistence.ShelfWrite
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Causal filter-session regression cases from250/252; no app database, personal library or scan is changed. */
@RunWith(AndroidJUnit4::class)
class LibraryFilterSessionTest {
    private val saverScope = object : SaverScope {
        override fun canBeSaved(value: Any): Boolean = value is String || value is Long || value is Int
    }

    private fun stamp(generation: String = "generation-a", state: Long = 7L, revision: Long = 30L) =
        LibraryChangeStamp(generation, null, 0L, state, 3L, 5L, 4L, 6L, revision)

    private fun watch(base: LibraryChangeStamp? = stamp(), pending: PendingFilterWrite? = null) =
        LibraryChangeWatch(mutableStateOf(FilterCheckpoint("process-a", 2L, base, pendingWrite = pending)))

    private fun saved(point: FilterCheckpoint): Any = with(FilterCheckpointSaver) {
        requireNotNull(saverScope.save(point))
    }

    private fun restore(value: Any): FilterCheckpoint = requireNotNull(FilterCheckpointSaver.restore(value))

    @Test fun checkpointRoundTripPreservesAllFourteenBoundedScalarsAndPendingProof() {
        val original = FilterCheckpoint("process-a", 19L, stamp(), pendingWrite = PendingFilterWrite("generation-a", 31L))
        val encoded = saved(original) as List<*>
        assertEquals(15, encoded.size)
        assertEquals(3, encoded[0])
        assertTrue(encoded.all { it == null || it is String || it is Long || it is Int })
        assertEquals(original, restore(encoded))
    }

    @Test fun absentStampAndAbsentPendingProofRoundTripWithoutInventingAuthority() {
        val original = FilterCheckpoint("process-a", 0L, null)
        assertEquals(original, restore(saved(original)))
        assertNull(restore(saved(original)).stamp)
        assertNull(restore(saved(original)).pendingWrite)
    }

    @Test fun receiptProofSurvivesRecreationEvenWhenFullSnapshotWasUnavailable() {
        val point = FilterCheckpoint("process-a", 3L, null, pendingWrite = PendingFilterWrite("generation-a", 42L))
        assertEquals(point, restore(saved(point)))
        assertNull(restore(saved(point)).stamp)
    }

    @Test fun legacyWrongVersionWrongSizeAndNonListRestoreAsMalformedWithoutAuthority() {
        val good = saved(FilterCheckpoint("process-a", 1L, stamp())) as List<*>
        val bad = listOf<Any>("path-must-not-be-restored", good.dropLast(1), good + "extra",
            good.toMutableList().apply { this[0] = 1 }, good.toMutableList().apply { this[0] = 2L })
        for (value in bad) {
            val restored = restore(value)
            assertTrue(restored.malformed)
            assertNull(restored.stamp)
            assertNull(restored.pendingWrite)
        }
    }

    @Test fun wrongTypesNegativeClocksAndOversizedTextNeverRestoreTrustedStamp() {
        val good = saved(FilterCheckpoint("process-a", 1L, stamp())) as List<*>
        val faults = listOf(1 to "x".repeat(65), 2 to -1L, 2 to 1, 3 to "x".repeat(65),
            4 to "x".repeat(65), 5 to -1L, 6 to 7, 7 to -1L, 8 to -1L, 9 to -1L, 10 to -1L, 11 to -1L)
        for ((index, replacement) in faults) {
            val value = good.toMutableList().apply { this[index] = replacement }
            val restored = restore(value)
            assertTrue("field $index", restored.malformed)
            assertNull(restored.stamp)
        }
    }

    @Test fun partialPendingProofAndAbsentGenerationWithStrayClocksAreMalformed() {
        val good = saved(FilterCheckpoint("process-a", 1L, stamp())) as List<*>
        for ((index, replacement) in listOf(12 to "generation-a", 13 to 31L, 3 to null)) {
            assertTrue(restore(good.toMutableList().apply { this[index] = replacement }).malformed)
        }
        val pending = saved(FilterCheckpoint("process-a", 1L, stamp(), pendingWrite = PendingFilterWrite("generation-a", 31L))) as List<*>
        for ((index, replacement) in listOf(12 to "x".repeat(65), 13 to 0L, 13 to -1L, 13 to 31)) {
            assertTrue(restore(pending.toMutableList().apply { this[index] = replacement }).malformed)
        }
    }

    @Test fun firstVerifiedOwnWriteAdoptsExactTransactionSnapshotAndRetiresOlderReads() {
        val before = stamp()
        val after = stamp(state = 8L, revision = 37L)
        val subject = watch(before)
        val owner = subject.owner
        assertTrue(subject.ownChange(ShelfChange(ShelfWrite.Saved, before, after, 37L, after.generation), before))
        assertEquals(after, subject.checkpoint.stamp)
        assertNotSame(owner, subject.owner)
        assertFalse(subject.readFailed)
        assertEquals(1, subject.asks)
    }

    @Test fun replayedOwnWriteDoesNotResetAFilterChosenAfterFirstObservation() {
        val before = stamp()
        val after = stamp(state = 8L, revision = 37L)
        val subject = watch(before)
        val write = ShelfChange(ShelfWrite.Saved, before, after, 37L, after.generation)
        assertTrue(subject.ownChange(write, before))
        val adopted = subject.checkpoint
        val owner = subject.owner
        assertFalse(subject.ownChange(write, before))
        assertEquals(adopted, subject.checkpoint)
        assertSame(owner, subject.owner)
        assertEquals(1, subject.asks)
    }

    @Test fun observedLaterWriteCannotBeReplacedByAnEarlierOwnWrite() {
        val before = stamp()
        val own = stamp(state = 8L, revision = 37L)
        val foreign = stamp(state = 9L, revision = 44L)
        val subject = watch(foreign)
        val owner = subject.owner
        assertFalse(subject.ownChange(ShelfChange(ShelfWrite.Saved, before, own, 37L, own.generation), before))
        assertEquals(foreign, subject.checkpoint.stamp)
        assertSame(owner, subject.owner)
        assertEquals(0, subject.asks)
    }

    @Test fun noOpReceiptIsNotANewChangeEvenIfUnrelatedSettingsRevisionAdvanced() {
        val before = stamp()
        val after = before.copy(storeRevision = 88L)
        val subject = watch(before)
        assertFalse(subject.ownChange(ShelfChange(ShelfWrite.Saved, before, after, 30L, after.generation), before))
        assertEquals(before, subject.checkpoint.stamp)
        assertEquals(0, subject.asks)
    }

    @Test fun lateOldGenerationSnapshotCannotResetNewGenerationFilters() {
        val starting = stamp()
        val after = starting.copy(gameState = 8L, storeRevision = 37L)
        val current = stamp(generation = "generation-b", state = 0L, revision = 1L)
        val subject = watch(current)
        val owner = subject.owner
        assertFalse(subject.ownChange(ShelfChange(ShelfWrite.Saved, starting, after, 37L, starting.generation), starting))
        assertEquals(current, subject.checkpoint.stamp)
        assertSame(owner, subject.owner)
        assertEquals(1, subject.asks)
    }

    @Test fun unavailableFullEvidenceRetainsCurrentFilterAndOnlyStoresVerifiedBoundedProof() {
        val before = stamp()
        val subject = watch(before)
        val owner = subject.owner
        assertFalse(subject.ownChange(ShelfChange(ShelfWrite.Saved, fieldRevision = 37L, generation = before.generation), before))
        assertEquals(before, subject.checkpoint.stamp)
        assertEquals(PendingFilterWrite(before.generation, 37L), subject.checkpoint.pendingWrite)
        assertTrue(subject.unavailable)
        assertSame(owner, subject.owner)
    }

    @Test fun alreadyObservedReceiptWithoutFullEvidenceNeverCreatesAnotherPendingReset() {
        val current = stamp(state = 8L, revision = 37L)
        val subject = watch(current)
        assertFalse(subject.ownChange(ShelfChange(ShelfWrite.Saved, fieldRevision = 37L, generation = current.generation), current))
        assertEquals(current, subject.checkpoint.stamp)
        assertNull(subject.checkpoint.pendingWrite)
        assertFalse(subject.unavailable)
        assertEquals(0, subject.asks)
    }

    @Test fun lateOldGenerationReceiptWithoutFullEvidenceNeverReplacesCurrentProof() {
        val starting = stamp()
        val current = stamp(generation = "generation-b")
        val subject = watch(current)
        assertFalse(subject.ownChange(ShelfChange(ShelfWrite.Saved, fieldRevision = 37L, generation = starting.generation), starting))
        assertEquals(current, subject.checkpoint.stamp)
        assertNull(subject.checkpoint.pendingWrite)
        assertFalse(subject.unavailable)
        assertEquals(1, subject.asks)
    }

    @Test fun delayedScanFinishKeepsDominatingCurrentCheckpointIncludingFolderAndOutputClocks() {
        val producer = stamp()
        val current = producer.copy(gameState = 9L, roots = 8L, membership = 10L, folderChoices = 7L, browseClock = 12L)
        val subject = watch(current)
        val owner = subject.owner
        subject.resetCheckpoint(producer)
        assertEquals(current, subject.checkpoint.stamp)
        assertNotSame(owner, subject.owner)
        assertFalse(subject.unavailable)
    }

    @Test fun incomparableProducerSnapshotIsAdoptedRatherThanRetainedByOneClockGuess() {
        val current = stamp().copy(gameState = 9L, browseClock = 12L)
        val producer = stamp().copy(folderChoices = 5L)
        val subject = watch(current)
        subject.resetCheckpoint(producer)
        assertEquals(producer, subject.checkpoint.stamp)
    }

    @Test fun nullResetSnapshotRetiresReadButNeverInventsCurrentEvidence() {
        val subject = watch()
        val prior = subject.checkpoint.stamp
        val owner = subject.owner
        subject.resetCheckpoint(null)
        assertEquals(prior, subject.checkpoint.stamp)
        assertNotSame(owner, subject.owner)
        assertTrue(subject.unavailable)
    }

    @Test fun pendingProofClearsOnlyWhenARealAdoptedSnapshotContainsItsRevision() {
        val original = stamp()
        val subject = watch(original, PendingFilterWrite(original.generation, 37L))
        subject.adopt(original.copy(storeRevision = 36L))
        assertEquals(PendingFilterWrite(original.generation, 37L), subject.checkpoint.pendingWrite)
        val containing = original.copy(gameState = 8L, storeRevision = 37L)
        subject.adopt(containing)
        assertNull(subject.checkpoint.pendingWrite)
        assertEquals(containing, subject.checkpoint.stamp)
    }

    @Test fun clearingFilterAcknowledgesOnlyKnownMembershipAndKeepsDurableChoiceClocks() {
        val subject = watch()
        val original = requireNotNull(subject.checkpoint.stamp)
        subject.markUncertain(17L)
        subject.filterCleared()
        assertNull(subject.uncertain)
        assertEquals(original.copy(membership = 17L), subject.checkpoint.stamp)
        subject.filterCleared()
        assertEquals(original.copy(membership = 17L), subject.checkpoint.stamp)
    }

    @Test fun retryAndScopeRetirementNeverDiscardAdoptedSessionOrPendingReceipt() {
        val subject = watch(pending = PendingFilterWrite("generation-a", 37L))
        val original = subject.checkpoint
        val owner = subject.owner
        subject.retry()
        assertEquals(1, subject.observeTurn)
        assertEquals(original, subject.checkpoint)
        subject.retire()
        assertNotSame(owner, subject.owner)
        assertEquals(original, subject.checkpoint)
        assertEquals(0, subject.asks)
    }

    @Test fun aliasProofCheckpointSurvivesRecreationAndLegacyFourteenFieldsRemainReadable() {
        val original = FilterCheckpoint("process-a", 19L, stamp().copy(aliasClock = 12L))
        assertEquals(original, restore(saved(original)))
        val legacy = (saved(original.copy(stamp = stamp())) as List<*>).take(14).toMutableList().apply { this[0] = 2 }
        assertEquals(original.copy(stamp = stamp()), restore(legacy))
        for (bad in listOf<Any?>(null, -1L, 12, "12")) {
            val value = (saved(original) as List<*>).toMutableList().apply { this[14] = bad }
            assertTrue(restore(value).malformed)
        }
        val older = stamp().copy(aliasClock = 11L)
        val subject = watch(older)
        subject.resetCheckpoint(original.stamp)
        assertEquals(original.stamp, subject.checkpoint.stamp)
        assertEquals(com.goldenageretro.persistence.LibraryChange.Changed, original.stamp!!.against(older))
        assertEquals(older.gameState, original.stamp.gameState)
    }
}
