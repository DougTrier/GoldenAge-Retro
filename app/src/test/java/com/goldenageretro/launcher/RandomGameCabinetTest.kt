/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Random game cabinet (baseline 677): its reels read as a person reads the Library (INV-572), its lights chase only
 * while the reels turn, far below three flashes a second (INV-573), a spin only chooses and Play takes only a landed game
 * (INV-574), each drum lands its result on the payline with the rows around it showing (INV-575), and each reel shows
 * its symbol or its short name on a badge (INV-579).
 */
class RandomGameCabinetTest {
    private val pool = listOf(
        ReelGame("6f1c2a52-0000-4000-8000-000000000001", "Kirby Super Star (USA).sfc", "super-nintendo", 1),
        ReelGame("6f1c2a52-0000-4000-8000-000000000002", "Rayman 3D (Europe).3ds", "nintendo-3ds", 1),
        ReelGame("6f1c2a52-0000-4000-8000-000000000003", "Sonic the Hedgehog (USA).md", "mega-drive", 1),
    )

    @Test fun aPlatformReelShowsTheSystemsNameNeverItsKey() {
        // October 15, 2026, on the Thor: the reel said "nintendo-3ds".
        assertEquals("Nintendo 3DS", ReelLabels.platform("nintendo-3ds"))
        assertFalse("never the internal key", ReelLabels.platform("super-nintendo").contains('-'))
    }

    @Test fun aGameReelShowsTheCleanTitleNeverTheFileName() {
        // October 15, 2026, on the Thor: the reel said "Rayman 3D (Europe).3ds".
        assertEquals("Rayman 3D", ReelLabels.title("Rayman 3D (Europe).3ds"))
        assertEquals("Kirby Super Star", ReelLabels.title("Kirby Super Star (USA).sfc"))
    }

    @Test fun theLightsChaseOnlyWhileSpinningAndNeverFlashThreeTimesASecond() {
        assertTrue("well under WCAG 2.3.1's three flashes a second", MarqueeLights.flashesPerSecond() < 3.0)
        val rest = (0 until MarqueeLights.COUNT).map { MarqueeLights.lit(it, 0, chasing = false) }
        val later = (0 until MarqueeLights.COUNT).map { MarqueeLights.lit(it, 7, chasing = false) }
        assertEquals("at rest the lights stand still", rest, later)
        val chase = (0 until MarqueeLights.COUNT).map { step -> MarqueeLights.lit(0, step, chasing = true) }
        assertEquals("while chasing, a light comes on once a cycle", 1,
            chase.indices.count { chase[it] && !chase[(it - 1).mod(chase.size)] })
    }

    @Test fun aSpinOnlyChoosesAndPlayTakesOnlyALandedGame() = runBlocking {
        // Doug, October 15, 2026: spinning never launches; people spin until they like the game, then press Play.
        val machine = SlotMachine(pool, genreOf = { null }, random = Random(7))
        assertNull("nothing to play before the first pull", machine.playable())
        repeat(25) {
            val shown = machine.pull()
            assertNotNull("each pull chooses", shown)
            assertTrue("the reels are turning", machine.spinning)
            assertNull("while the reels turn there is nothing to play", machine.playable())
            assertNull("a second pull while turning is ignored", machine.pull())
            machine.settle(shown!!)
            assertEquals("once they stop, Play takes the landed game", (shown as SpinResult.Landed).game, machine.playable())
        }
    }

    @Test fun everySpinIsAFreshPickFromTheWholeLibrary() = runBlocking {
        // Doug, October 15, 2026: no Hold; a spin never keeps a reel from the one before.
        val machine = SlotMachine(pool, genreOf = { null }, random = Random(3))
        val platforms = (1..30).map {
            machine.settle(machine.pull()!!)
            machine.playable()!!.platformId
        }.toSet()
        assertEquals("over thirty spins every system in the library comes up", pool.map { it.platformId }.toSet(), platforms)
    }

    @Test fun everyGenerationAndGenreHasItsSymbolAndPlatformsTheirShortName() {
        // INV-579: a symbol for each generation label and each genre, a sub-genre showing its parent's.
        val generations = setOf(R.string.reel_gen_8bit, R.string.reel_gen_16bit, R.string.reel_gen_32bit, R.string.reel_gen_128bit,
            R.string.reel_gen_modern, R.string.reel_gen_arcade, R.string.reel_gen_pc, R.string.reel_gen_other)
        assertEquals("every generation label has a symbol", generations, ReelSymbols.generationLabels)
        assertEquals("each its own", generations.size, generations.map(ReelSymbols::generation).toSet().size)
        assertEquals(R.drawable.sym_genre_action, ReelSymbols.genre("beat-em-up"))
        assertEquals(R.drawable.sym_genre_sports, ReelSymbols.genre("golf"))
        assertEquals("an unknown genre shows the question gem", R.drawable.sym_genre_unknown, ReelSymbols.genre(null))
        val parents = GenreLabels.rows.filter { it.parent == null }
        assertEquals("each top-level genre has its own symbol", parents.size, parents.map { ReelSymbols.genre(it.id) }.toSet().size)
        assertFalse("no genre falls to the unknown symbol", GenreLabels.rows.any { ReelSymbols.genre(it.id) == R.drawable.sym_genre_unknown })
        assertEquals("SNES", ReelLabels.shortPlatform("super-nintendo"))
        assertEquals("Genesis", ReelLabels.shortPlatform("mega-drive"))
        assertEquals("a system without a short name keeps its first name", "Saturn", ReelLabels.shortPlatform("saturn"))
        assertEquals(R.drawable.slot_badge_red, ReelSymbols.badge("nintendo-64"))
        assertEquals(R.drawable.slot_badge_blue, ReelSymbols.badge("dreamcast"))
        assertEquals(R.drawable.slot_badge_black, ReelSymbols.badge("playstation-2"))
    }

    @Test fun aDrumLandsItsResultOnThePaylineWithRowsAroundIt() {
        val strip = ReelStrip.forSpin("below", "now", listOf("a", "b", "c"), "Kirby Super Star", "above")
        assertEquals("the result is the row that stops on the payline", "Kirby Super Star", strip.rows[strip.landing])
        assertEquals("the row above the result is drawn above it", "above", strip.rows[strip.landing + 1])
        assertEquals("a spin starts from the value showing now", "now", strip.rows[1])
        assertEquals("the payline row is drawn whole at the centre", 0f, DrumGeometry.offset(0f), 0f)
        assertEquals(1f, DrumGeometry.scale(0f), 0f)
        assertTrue("two rows show above and below, as on a real reel", DrumGeometry.visible(2f) && DrumGeometry.visible(-2f))
        assertFalse("rows past the drum's edge are hidden", DrumGeometry.visible(3f))
        assertTrue("rows above sit above the payline", DrumGeometry.offset(-1f) < 0f)
    }
}
