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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-580 selects from the library. INV-581 keeps the prize tied to the landed game's system. */
class RandomGameStartableTest {
    private fun games(system: String, count: Int, from: Int = 0) =
        (from until from + count).map { ReelGame("6f1c2a52-0000-4000-8000-%012d".format(it), "Game $it", system, 1) }


    @Test fun bothLibrarySystemsAreDealtWithNoLaunchState() = runBlocking {
        val pool = games("playstation-2", 20) + games("super-nintendo", 20, from = 100)
        val machine = SlotMachine(pool, genreOf = { null }, random = Random(5))
        val drawn = List(40) {
            val landed = machine.pull() as SpinResult.Landed
            machine.settle(landed)
            assertEquals(landed.game, machine.playable())
            landed.game
        }
        assertEquals(pool.toSet(), drawn.toSet())
        drawn.chunked(2).forEach { round ->
            assertEquals(setOf("playstation-2", "super-nintendo"), round.map { it.platformId }.toSet())
        }
    }

    @Test fun everyGameInAnEligibleSystemCanLand() = runBlocking {
        val pool = games("nes", 20)
        val machine = SlotMachine(pool, genreOf = { null }, random = Random(8))
        val drawn = List(pool.size) {
            (machine.pull() as SpinResult.Landed).also(machine::settle).game.id
        }
        assertEquals(pool.map { it.id }.toSet(), drawn.toSet())
    }

    @Test fun aSmallSystemStillParticipatesBesideThousandsOfGames() = runBlocking {
        val pool = games("playstation-3", 2_000) + games("gameboy", 2, from = 5_000)
        val machine = SlotMachine(pool, genreOf = { null }, random = Random(9))
        val firstRound = List(2) { (machine.pull() as SpinResult.Landed).also(machine::settle).game }
        assertEquals(setOf("playstation-3", "gameboy"), firstRound.map { it.platformId }.toSet())
    }

    @Test fun aPullReadsGenreOnlyForItsLandedGame() = runBlocking {
        val asked = mutableListOf<String>()
        val pool = games("nes", 5)
        val machine = SlotMachine(pool, genreOf = { asked += it.id; "Adventure" }, random = Random(2))
        val landed = machine.pull() as SpinResult.Landed
        assertEquals(listOf(landed.game.id), asked)
        assertEquals("Adventure", landed.genre)
        assertNull("a result cannot be played before it settles", machine.playable())
    }

    @Test fun confirmedExclusionOfEveryEnabledSystemOffersNoPlay() = runBlocking {
        val machine = SlotMachine(games("xbox-360", 30), genreOf = { null }, random = Random(4))
        machine.excluded = setOf("xbox-360")
        val shown = machine.pull()
        assertEquals(SpinResult.AllExcluded, shown)
        machine.settle(shown!!)
        assertNull(machine.playable())
    }

    @Test fun eachSystemDropsItsOwnMediaWithTheLabelInsideThePicture() {
        assertEquals(R.drawable.prize_cart_nes, PrizeShelf.of("nes").image)
        assertEquals(R.drawable.prize_cart_snes, PrizeShelf.of("super-nintendo").image)
        assertEquals(R.drawable.prize_cart_switch, PrizeShelf.of("switch").image)
        assertEquals(R.drawable.prize_disc_black, PrizeShelf.of("playstation").image)
        assertEquals(R.drawable.prize_disc_umd, PrizeShelf.of("psp").image)
        assertEquals(R.drawable.prize_disc_mini_purple, PrizeShelf.of("gamecube").image)
        assertEquals("a system without its own media drops the plain cartridge", R.drawable.prize_cart_black_card,
            PrizeShelf.of("atari-2600").image)
        for (system in listOf("nes", "super-nintendo", "nintendo-64", "mega-drive", "gameboy", "gameboy-advance",
            "nintendo-ds", "nintendo-3ds", "switch", "pc-engine", "ps-vita", "atari-2600")) {
            val label = present(system, PrizeShelf.of(system).label)
            assertTrue("$system label inside the cartridge: $label", label.left >= 0f && label.top >= 0f &&
                label.right <= 1f && label.bottom <= 1f && label.width > 0.2f && label.height > 0.2f)
        }
        for (system in listOf("playstation", "playstation-2", "psp", "gamecube", "dreamcast")) {
            val disc = present(system, PrizeShelf.of(system).disc)
            assertTrue("$system label ring inside the disc", disc.outer in 0.1f..0.5f && disc.inner < disc.outer)
        }
    }

    private fun <T> present(message: String, value: T?): T {
        assertNotNull(message, value)
        return value!!
    }
}
