/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for [SlotGenreInference] covering `gamelist.xml` mapping, franchise precedence, and keyword fallback. */
class SlotGenreInferenceTest {

    @Test fun mapsExternalGamelistGenresToCanonicalIds() {
        assertEquals("platform", SlotGenreInference.mapExternalGenre("Platform / Run Jump"))
        assertEquals("role-playing", SlotGenreInference.mapExternalGenre("Role Playing Games"))
        assertEquals("shoot-em-up", SlotGenreInference.mapExternalGenre("Shoot'em Up"))
        assertEquals("beat-em-up", SlotGenreInference.mapExternalGenre("Beat'em Up"))
        assertEquals("action-adventure", SlotGenreInference.mapExternalGenre("Action / Adventure"))
        assertEquals("golf", SlotGenreInference.mapExternalGenre("Sports / Golf"))
        assertEquals("racing", SlotGenreInference.mapExternalGenre("Racing, Driving"))
        assertEquals("pinball", SlotGenreInference.mapExternalGenre("Pinball"))
        assertEquals("educational", SlotGenreInference.mapExternalGenre("Educational"))
        assertNull(SlotGenreInference.mapExternalGenre(""))
        assertNull(SlotGenreInference.mapExternalGenre("   "))
    }

    @Test fun infersFranchiseSpinoffsBeforeBaseFranchise() {
        assertEquals("compilation", SlotGenreInference.inferFromTitle("Super Mario All-Stars (USA).sfc"))
        assertEquals("kart-racing", SlotGenreInference.inferFromTitle("Mario Kart 64 (USA).z64"))
        assertEquals("golf", SlotGenreInference.inferFromTitle("Mario Golf (USA).z64"))
        assertEquals("tennis", SlotGenreInference.inferFromTitle("Mario Tennis (USA).z64"))
        assertEquals("party", SlotGenreInference.inferFromTitle("Mario Party 2 (USA).z64"))
        assertEquals("puzzle", SlotGenreInference.inferFromTitle("Dr. Mario (USA).nes"))
        assertEquals("role-playing", SlotGenreInference.inferFromTitle("Paper Mario (USA).z64"))
        assertEquals("platform", SlotGenreInference.inferFromTitle("Super Mario World (USA).sfc"))
        assertEquals("pinball", SlotGenreInference.inferFromTitle("Sonic Spinball (USA).md"))
        assertEquals("platform", SlotGenreInference.inferFromTitle("Sonic the Hedgehog 2 (World).md"))
        assertEquals("puzzle", SlotGenreInference.inferFromTitle("Yoshi's Cookie (USA).nes"))
        assertEquals("golf", SlotGenreInference.inferFromTitle("Everybody's Golf (USA).chd"))
    }

    @Test fun infersRealLibraryTitlesAcrossCanonicalGenres() {
        val samples = mapOf(
            "Barney's Hide & Seek Game (USA).md" to "educational",
            "007 - NightFire (USA).gba" to "first-person-shooter",
            "GoldenEye 007 (USA).z64" to "first-person-shooter",
            "After Burner Climax (USA).ps3folder" to "shoot-em-up",
            "Amped - Freestyle Snowboarding (USA).iso" to "skating",
            "Final Fantasy VII (USA) (Disc 1).chd" to "role-playing",
            "Street Fighter II Turbo (USA).sfc" to "fighting",
            "Streets of Rage 2 (USA).md" to "beat-em-up",
            "Gran Turismo 4 (USA).chd" to "racing",
            "Tetris (World).gb" to "puzzle",
            "The Legend of Zelda - A Link to the Past (USA).sfc" to "action-adventure",
            "Advance Wars (USA).gba" to "turn-based-strategy",
            "Guitar Hero III (USA).iso" to "music",
            "Monopoly (USA).nes" to "board-card",
        )
        val validIds = GenreLabels.rows.map { it.id }.toSet()
        for ((title, expected) in samples) {
            val actual = SlotGenreInference.inferFromTitle(title)
            assertEquals("for $title", expected, actual)
            assertTrue("canonical ID for $title", actual in validIds)
            assertNotEquals("real reel icon for $title", R.drawable.sym_genre_unknown, ReelSymbols.genre(actual))
        }
    }

    @Test fun leavesAmbiguousOrUnknownTitlesNull() {
        assertNull(SlotGenreInference.inferFromTitle(null))
        assertNull(SlotGenreInference.inferFromTitle("   "))
        assertNull(SlotGenreInference.inferFromTitle("Zzyzx (USA) [!].zip"))
    }
}
