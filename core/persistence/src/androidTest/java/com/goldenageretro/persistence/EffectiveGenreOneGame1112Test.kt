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
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-776: one game's effective genres, as the slot machine's genre reel reads them, follow search's policy: the
 * person's own choice first, then the enabled ScreenScraper observation, empty for unknown. Found on the Thor,
 * 2026-11-03 (Doug: "why are we stil seeing Unknown Genre"): the reel read ScreenScraper's genres alone.
 */
@RunWith(AndroidJUnit4::class)
class EffectiveGenreOneGame1112Test {
    private suspend fun FlowLibrary.genres(game: FlowGame): Set<String>? {
        val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
        try {
            return LibraryEffectiveGenreSearchInput.genresOf(catalog, game.id, game.link)
        } finally {
            catalog.close()
        }
    }

    @Test fun aPersonsOwnGenreShowsWithScreenScraperOff() = withFlowLibrary {
        val game = games.first()
        effectiveUser(store, game, listOf("puzzle"))
        assertEquals(setOf("puzzle"), genres(game))
    }

    @Test fun screenScrapersGenreShowsWhenOnAndTheirOwnComesFirst() = withFlowLibrary {
        val (first, second) = games
        effectiveEnable(store)
        effectiveSource(store, first, setOf(2884))
        effectiveSource(store, second, setOf(2884))
        effectiveUser(store, second, listOf("puzzle"))
        assertEquals(setOf("racing"), genres(first))
        assertEquals(setOf("puzzle"), genres(second))
    }

    @Test fun aGameWithNoneIsUnknownNotUnreadable() = withFlowLibrary {
        assertEquals(emptySet<String>(), genres(games.first()))
    }
}
