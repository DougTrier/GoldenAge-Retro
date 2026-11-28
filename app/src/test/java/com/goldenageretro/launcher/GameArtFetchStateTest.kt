/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.art.FreeArtOutcome
import com.goldenageretro.launcher.art.IgdbArt
import com.goldenageretro.launcher.art.SteamGridArt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** INV-869, INV-657: what one game view's own art buttons came to. */
class GameArtFetchStateTest {
    private val art = GameArtFetchState()

    @Test
    fun aFreeFetchForgetsTheOlderOutcomeAndAFailureSaysUnavailable() {
        art.freeFinished(FreeArtOutcome.NotFound)
        art.freeStarted()
        assertNull("a new fetch forgets the older outcome", art.free)
        assertEquals(R.string.freeart_asking, art.freeLine(asking = true, steam = false))
        art.freeFinished(IllegalStateException("the request failed"))
        assertEquals(FreeArtOutcome.Unavailable, art.free)
        assertEquals(R.string.freeart_unavailable, art.freeLine(asking = false, steam = false))
    }

    @Test
    fun theFreeLineSaysWhatWasKeptInTheStoresOwnWords() {
        art.freeFinished(FreeArtOutcome.Saved(kept = 2))
        assertEquals(R.string.freeart_saved, art.freeLine(asking = false, steam = false))
        assertEquals(R.string.steamart1146_saved, art.freeLine(asking = false, steam = true))
        art.freeFinished(FreeArtOutcome.Saved(kept = 0))
        assertEquals("nothing kept is none found", R.string.freeart_not_found,
            art.freeLine(asking = false, steam = false))
    }

    @Test
    fun noKeyedLineBeforeAnyPress() {
        assertNull(art.keyedLine(asking = false))
        assertNull("a fetch seen after a rebuild names no source it was not told", art.keyedLine(asking = true))
    }

    @Test
    fun aKeyedFetchNamesItsSourceAndForgetsTheOlderOutcome() {
        art.keyedStarted(IgdbArt)
        art.keyedFinished(FreeArtOutcome.Saved(kept = 1))
        art.keyedStarted(SteamGridArt)
        assertNull("a new fetch forgets the older outcome", art.keyedOutcome)
        assertEquals(KeyedArtLine(SteamGridArt, KeyedArtLine.Kind.Asking), art.keyedLine(asking = true))
        assertNull("nothing to say between asking and an outcome", art.keyedLine(asking = false))
    }

    @Test
    fun theKeyedLineSaysWhatTheSourceGave() {
        art.keyedStarted(IgdbArt)
        art.keyedFinished(FreeArtOutcome.Saved(kept = 2))
        assertEquals(KeyedArtLine(IgdbArt, KeyedArtLine.Kind.Saved), art.keyedLine(asking = false))
        art.keyedFinished(FreeArtOutcome.Saved(kept = 0))
        assertEquals("nothing kept is none found", KeyedArtLine(IgdbArt, KeyedArtLine.Kind.NotFound),
            art.keyedLine(asking = false))
        art.keyedFinished(FreeArtOutcome.NotFound)
        assertEquals(KeyedArtLine(IgdbArt, KeyedArtLine.Kind.NotFound), art.keyedLine(asking = false))
        art.keyedFinished(FreeArtOutcome.Unavailable)
        assertEquals(KeyedArtLine(IgdbArt, KeyedArtLine.Kind.Unavailable), art.keyedLine(asking = false))
    }

    @Test
    fun aKeyedFailureSaysUnavailableAndOtherOutcomesSayNothing() {
        art.keyedStarted(IgdbArt)
        art.keyedFinished(IllegalStateException("the request failed"))
        assertEquals(KeyedArtLine(IgdbArt, KeyedArtLine.Kind.Unavailable), art.keyedLine(asking = false))
        art.keyedFinished(FreeArtOutcome.AlreadyHasArt)
        assertNull(art.keyedLine(asking = false))
        art.keyedFinished(FreeArtOutcome.NoSystem)
        assertNull(art.keyedLine(asking = false))
    }

    @Test
    fun askingShowsOverAnOlderOutcome() {
        art.keyedStarted(IgdbArt)
        art.keyedFinished(FreeArtOutcome.Saved(kept = 1))
        assertEquals(KeyedArtLine(IgdbArt, KeyedArtLine.Kind.Asking), art.keyedLine(asking = true))
    }
}
