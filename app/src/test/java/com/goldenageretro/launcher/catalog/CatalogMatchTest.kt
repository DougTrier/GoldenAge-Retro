/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog

import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * T121 (INV-121, baseline 650): a catalog release's status refers to this exact platform and the known inventory. In
 * Library, Storage offline, Uncertain and Not in Library are distinct; a near title is Uncertain, never claimed absent;
 * the same title on another platform never counts.
 */
class CatalogMatchTest {
    private fun game(platform: String?, title: String?, unavailable: Boolean = false) = LibraryGamePreview(UUID.randomUUID(),
        platform, title, LibraryTitleSource.SOURCE_LABEL, unavailable, false, false, 0, 0, 0, true)
    private fun release(title: String) = CatalogRelease("Q1", title, 1991, emptyList())

    private val matcher = LibraryMatcher(listOf(
        game("snes", "Super Mario World (USA)"),
        game("snes", "Chrono Trigger", unavailable = true),
        game("snes", "Final Fantasy III"),
        game("genesis", "Sonic the Hedgehog"),
        game(null, "No System Yet"),
    ))

    @Test fun theSamePlainTitleOnTheSamePlatformIsInLibraryOrOffline() {
        assertEquals(MatchState.InLibrary, matcher.match("snes", release("Super Mario World")).first)
        assertEquals(MatchState.StorageOffline, matcher.match("snes", release("Chrono Trigger")).first)
    }

    @Test fun aNearTitleIsUncertainNeverAbsent() {
        assertEquals(MatchState.Uncertain, matcher.match("snes", release("Final Fantasy III Special Edition")).first)
    }

    @Test fun anotherPlatformsTitleNeverCounts() {
        assertEquals(MatchState.NotInLibrary, matcher.match("snes", release("Sonic the Hedgehog")).first)
        assertEquals(MatchState.NotInLibrary, matcher.match("snes", release("No System Yet")).first)
        assertEquals("a short title never claims a near match", MatchState.NotInLibrary,
            matcher.match("snes", release("Fin")).first)
    }
}
