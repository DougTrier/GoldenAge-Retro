/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real Android ICU, with raw labels only. No scan or database required. */
@RunWith(AndroidJUnit4::class)
class PartitionTitlePreparationTest {
    private val titles = LibraryBrowseTitles("tr-TR")

    @Test fun exactRawNamesReuseOnlyThisOperationsCollation() = runBlocking {
        val names = listOf("INDIGO", "Ōkami", "７", "", "INDIGO")
        val prepared = PartitionTitlePreparation.prepare(titles, names.asSequence()) { false }
        for (name in names) {
            val expected = titles.source(name)
            val actual = checkNotNull(prepared.lookup(titles, name))
            assertSame(actual, prepared.lookup(titles, name))
            assertEquals(expected.copy(sortKey = null), actual.copy(sortKey = null))
            assertArrayEquals(expected.sortKey, actual.sortKey)
        }
        assertNull(prepared.lookup(titles, null))
        assertNull(prepared.lookup(titles, "Indigo"))
        assertNull(prepared.lookup(titles, "O\u0304kami"))
        assertNull(prepared.lookup(LibraryBrowseTitles("tr-TR"), "INDIGO"))
        assertNull(prepared.lookup(LibraryBrowseTitles("en-US"), "INDIGO"))
    }

    @Test fun truncationNeverTurnsADifferentLiveLabelIntoAHit() = runBlocking {
        val prefix = "a".repeat(4_095)
        val raw = prefix + "界A"
        val prepared = PartitionTitlePreparation.prepare(titles, sequenceOf(raw)) { false }
        val hit = checkNotNull(prepared.lookup(titles, raw))
        assertEquals(prefix, hit.display)
        assertArrayEquals(titles.source(prefix).sortKey, hit.sortKey)
        assertNull(prepared.lookup(titles, prefix))
        assertNull(prepared.lookup(titles, prefix + "界B"))
    }

    @Test fun excessiveNormalizationIsDeferredUntilTheWriterActuallyNeedsTheTitle() = runBlocking {
        val expands = "\uFDFA".repeat(1_000)
        val prepared = PartitionTitlePreparation.prepare(titles, sequenceOf(expands, "Next")) { false }
        assertNull(prepared.lookup(titles, expands))
        assertNotNull(prepared.lookup(titles, "Next"))
        val failure = runCatching { titles.source(PartitionedBrowseSqlPublisher.boundUtf8Title(expands)) }
        assertTrue(failure.exceptionOrNull() is LibraryBrowseTitles.LimitReached)
    }

    @Test fun thePayloadBudgetStopsPreparationAndLeavesMissingNamesForTheWriter() = runBlocking {
        val prefix = "a".repeat(4_000)
        val names = (0..200).asSequence().map { prefix + it }
        val prepared = PartitionTitlePreparation.prepare(titles, names) { false }
        assertNotNull(prepared.lookup(titles, prefix + 0))
        assertNull(prepared.lookup(titles, prefix + 200))
        assertEquals(prefix + 200, titles.source(prefix + 200).display)
    }

    @Test fun stopAndCoroutineCancellationBothInterruptPreparation() = runBlocking {
        var stopped = false
        val names = sequence {
            yield("First")
            stopped = true
            yield("Second")
            error("Read after stop")
        }
        val prepared = PartitionTitlePreparation.prepare(titles, names) { stopped }
        assertNotNull(prepared.lookup(titles, "First"))
        assertNull(prepared.lookup(titles, "Second"))
        var finished = false
        val child = launch {
            val caller = this
            val cancelling = sequence {
                yield("First")
                caller.cancel()
                yield("Second")
            }
            PartitionTitlePreparation.prepare(titles, cancelling) { false }
            finished = true
        }
        child.join()
        assertTrue(child.isCancelled)
        assertFalse(finished)
    }
}
