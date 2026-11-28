/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryShelf
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The hidden-library fixture's journal and recovery (baseline 179C1), on the real store with a populated library of 2
 * to 500 visible games (a runner prerequisite; a zero-library run cannot meet it, and nothing here seeds or clears a
 * store). A write the store genuinely refuses midway leaves only the owned changes to undo, and exactly those are
 * undone; an abandoned run is recovered by a new fixture from the journal alone; an attempt whose outcome cannot be
 * resolved keeps the journal and fails honestly; a library over the bound is refused before any write or journal.
 * Each case ends with the store's counts as they began. Each populated case recovers its own earlier journal before
 * it reads the store (baseline 181), so a run after an interrupted or failed one sees the recovered library.
 */
@RunWith(AndroidJUnit4::class)
class LibraryHiddenJournalTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** What the store shows and hides: the visible count and the hidden count. */
    private fun counts(): Pair<Long, Long> = runBlocking {
        LibraryShelf.open(context).let { it.platforms().first to it.hidden() }
    }

    /**
     * This case's own journal. One an earlier run left is recovered first (it fails honestly, kept, if it cannot be),
     * never removed unread.
     */
    private fun journal(name: String) = HiddenJournal.named(context, name).also {
        if (it.exists()) OwnedHiddenLibrary(context, journal = it).restore()
        assertFalse("prerequisite: no earlier '$name' journal is waiting", it.exists())
    }

    private fun assertPopulated(before: Pair<Long, Long>) = assertTrue(
        "prerequisite: a populated library of 2 to ${OwnedHiddenLibrary.MAX_GAMES} visible games (${before.first})",
        before.first in 2L..OwnedHiddenLibrary.MAX_GAMES.toLong())

    // 01
    @Test fun aRefusedWriteMidwayRestoresOnlyTheOwnedGames() {
        val recovered = journal("refused-179c1")
        val before = counts()
        assertPopulated(before)
        val owned = OwnedHiddenLibrary(context, journal = recovered)
        var writes = 0
        try {
            // The second write carries a revision the store no longer holds: a genuine refusal, never a fake result.
            val refused = assertThrows(AssertionError::class.java) {
                owned.hideAll { game ->
                    if (++writes == 2) game.copy(hiddenRevision = game.hiddenRevision - 1) else game
                }
            }
            assertTrue("the refusal is the store's own (${refused.message})",
                refused.message.orEmpty().contains("ChangedElsewhere"))
            val plan = owned.journal.read()
            assertEquals("exactly the two tried games were journalled", 2, plan.attempted.size)
        } finally {
            owned.restore()
        }
        assertFalse("the resolved journal is removed", owned.journal.exists())
        assertEquals("the store shows and hides what it did before", before, counts())
    }

    // 02
    @Test fun aNewFixtureRecoversAnAbandonedJournalAlone() {
        val name = "abandoned-179c1"
        // Recovery first (baseline 181): an earlier run's abandoned journal is restored before population is read.
        val recovered = journal(name)
        val before = counts()
        assertPopulated(before)
        val first = OwnedHiddenLibrary(context, journal = recovered)
        try {
            first.hideAll()
            assertEquals("prerequisite: every game is hidden", 0L, counts().first)
        } finally {
            // The first fixture is abandoned as an interrupted process would leave it: only its journal remains.
            OwnedHiddenLibrary(context, journal = HiddenJournal.named(context, name)).restore()
        }
        assertFalse("the resolved journal is removed", first.journal.exists())
        assertEquals("the store shows and hides what it did before", before, counts())
    }

    // 03
    @Test fun anUnresolvedAttemptKeepsTheJournalAndFailsHonestly() {
        val before = counts()
        val synthetic = journal("unresolved-179c1")
        try {
            // A test-owned journal naming a game no library holds: its outcome can never be resolved.
            synthetic.append("${HiddenJournal.PLAN} ${before.first} ${before.second}")
            synthetic.append("${HiddenJournal.ATTEMPT} ${UUID.randomUUID()}")
            val unresolved = assertThrows(AssertionError::class.java) {
                OwnedHiddenLibrary(context, journal = synthetic).restore()
            }
            assertTrue("the failure names the kept journal (${unresolved.message})",
                unresolved.message.orEmpty().contains("is kept"))
            assertTrue("the journal is kept", synthetic.exists())
            assertTrue("the journal is marked unresolved",
                synthetic.file.readLines().last().startsWith(HiddenJournal.UNRESOLVED))
            assertEquals("nothing in the store changed", before, counts())
        } finally {
            // Only this case's own synthetic journal is removed, never a fixture's failed one.
            synthetic.file.delete()
        }
    }

    // 04
    @Test fun aLibraryOverTheBoundIsRefusedBeforeAnyWriteOrJournal() {
        val recovered = journal("bound-179c1")
        val before = counts()
        assertPopulated(before)
        val owned = OwnedHiddenLibrary(context, bound = (before.first - 1).toInt(), journal = recovered)
        try {
            assertThrows(AssertionError::class.java) { owned.hideAll() }
            assertFalse("no journal was opened", owned.journal.exists())
            assertEquals("nothing in the store changed", before, counts())
        } finally {
            owned.restore()
        }
    }
}
