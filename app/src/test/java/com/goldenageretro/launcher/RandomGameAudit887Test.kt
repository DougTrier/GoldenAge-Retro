/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.LibraryBrowseSummary
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whole-census recovery (INV-887) and current landing ownership (INV-888). */
class RandomGameAudit887Test {
    private fun preview(n: Long, platform: String = "nes") = LibraryGamePreview(UUID(0x8870L, n), platform, "Game $n",
        LibraryTitleSource.SOURCE_LABEL, false, false, false, 0L, 0L, 0L, true)

    private fun page(vararg games: LibraryGamePreview, next: UUID? = null) = LibraryBrowseView.Page(
        LibraryBrowseSummary(UUID(2, 2), UUID(3, 3), completeScope = true, visibleCount = 9, unavailableCount = 0,
            unclassifiedCount = 0, updatePending = false, userStateEpoch = 1), games.toList(), next, true)

    private val token = UUID(1, 1)

    private fun pages(vararg views: LibraryBrowseView): Pair<suspend () -> LibraryBrowseView,
        suspend (UUID) -> LibraryBrowseView> {
        val queue = ArrayDeque(views.toList())
        return Pair({ queue.removeFirst() }, { queue.removeFirst() })
    }

    private fun census(vararg views: LibraryBrowseView): CensusRead = runBlocking {
        val (first, next) = pages(*views)
        RandomGameEngine.censusOf(first, next)
    }

    @Test fun everyPageReadIsTheWholeLibrary() {
        val read = census(page(preview(1), preview(2), next = token), page(preview(3)))
        assertEquals(3, (read as CensusRead.Read).census.pool.size)
    }

    @Test fun aLibraryThatChangedPartWayIsReadAgainNeverTakenFromItsFirstPage() {
        assertEquals(CensusRead.Changed, census(page(preview(1), next = token), LibraryBrowseView.Changed))
        assertEquals(CensusRead.Changed, census(page(preview(1), next = token), LibraryBrowseView.StoreChanged))
        assertEquals(CensusRead.Changed, census(LibraryBrowseView.StoreChanged))
    }

    @Test fun aLibraryThatCannotBeReadIsUnavailableNeverEmpty() {
        assertEquals(CensusRead.Unavailable, census(LibraryBrowseView.Unavailable))
        assertEquals(CensusRead.Unavailable, census(LibraryBrowseView.InvalidView))
        assertEquals(CensusRead.Unavailable, census(page(preview(1), next = token), LibraryBrowseView.Unavailable))
        // Only no library published at all is an empty one.
        assertEquals(0, (census(LibraryBrowseView.NoView) as CensusRead.Read).census.pool.size)
    }

    @Test fun anUnreadableLibraryIsSaidAndSpinReadsItAgain() {
        val state = RandomGamePanelState()
        state.readFailed()
        assertEquals(R.string.reel_unreadable, state.notice)
        assertEquals(SpinGate.ReadAgain, state.spinGate(true))
        val before = state.readAttempt
        state.readAgain()
        assertEquals(before + 1, state.readAttempt)
        assertEquals(R.string.reel_reading, state.notice)
    }

    private fun games(count: Int, system: String = "nes") =
        (0 until count).map { ReelGame("6f1c2a52-0000-4000-8000-%012d".format(8890 + it), "Game $it", system, 1) }


    @Test fun anUnfinishedCensusAtTheSafetyLimitDoesNotProduceAPartialPool() = runBlocking {
        val game = preview(1)
        val unfinished = page(next = token).copy(games = List(100_000) { game })
        val read = RandomGameEngine.censusOf({ unfinished }) { error("the bound rejects a partial census") }
        assertEquals(CensusRead.Unavailable, read)
    }

    @Test fun aLaterLibraryPageCanSupplyTheOnlyEnabledSystem() = runBlocking {
        val result = census(page(preview(1), next = token), page(preview(2, "super-nintendo"))) as CensusRead.Read
        val machine = SlotMachine(result.census.pool, genreOf = { null }, random = Random(4))
        machine.off = setOf("nes")
        val landed = machine.pull() as SpinResult.Landed
        assertEquals(preview(2, "super-nintendo").gameId.toString(), landed.game.id)
        assertEquals("super-nintendo", landed.game.platformId)
    }

    @Test fun aFailedLaunchOutcomeLeavingANewerLandingIntactIsNotOwned() = runBlocking {
        val pool = games(1)
        val state = RandomGamePanelState()
        val machine = SlotMachine(pool, genreOf = { null }, random = Random(6))
        state.ready(LibraryCensus(pool, emptyMap(), 0), machine)
        val old = machine.pull() as SpinResult.Landed
        machine.settle(old)
        val owner = stickyOwnership { state.owns(old, 0) }
        assertTrue(owner())
        state.spinBegun()
        val current = machine.pull() as SpinResult.Landed
        machine.settle(current)
        assertEquals(old.game.id, current.game.id)
        assertFalse(owner())
        assertEquals(current, state.landed())
    }

    @Test fun aPlayPressOwnsItsLaunchOnlyWhileItsLandingIsStillShown() = runBlocking {
        val pool = games(3)
        val state = RandomGamePanelState()
        val machine = SlotMachine(pool, genreOf = { null }, random = Random(7))
        state.ready(LibraryCensus(pool, emptyMap(), 0), machine)
        val a = machine.pull() as SpinResult.Landed
        machine.settle(a)
        val at = state.playTurn
        assertTrue("the landing shown owns its Play", state.owns(a, at))
        assertEquals(a, state.landed())

        val next = machine.pull()
        assertFalse("a newer spin turning retires it", state.owns(a, at))
        assertNull("nothing to play while the reels turn", state.landed())
        machine.settle(next!!)
        assertFalse("a newer landing, even on the same game, is another press's", state.owns(a, at))
    }
}
