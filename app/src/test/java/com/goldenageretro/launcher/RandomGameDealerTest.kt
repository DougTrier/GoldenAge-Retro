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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Baseline 680 (INV-583): systems take turns, so a library heavy in one system does not land on it most of the time.
 * Doug: "I spun it like 20 times and landed on 3ds or Switch 70% of the time".
 */
class RandomGameDealerTest {
    private val systems = listOf("nintendo-3ds", "switch", "super-nintendo", "nes", "gamecube", "playstation-2",
        "gameboy-advance", "mega-drive", "nintendo-64", "playstation", "psp", "nintendo-ds", "dreamcast", "saturn")

    /** Doug's shape: two systems with most of the games, twelve with a few each. */
    private fun library(): List<ReelGame> {
        var n = 0
        fun games(system: String, count: Int) = (0 until count).map {
            ReelGame("6f1c2a52-0000-4000-8000-%012d".format(n++), "Game $n", system, 1)
        }
        return games("nintendo-3ds", 150) + games("switch", 90) + systems.drop(2).flatMap { games(it, 4) }
    }

    private fun spins(count: Int, seed: Int): List<String> = runBlocking {
        val machine = SlotMachine(library(), genreOf = { null }, random = Random(seed))
        (1..count).map {
            machine.settle(machine.pull()!!)
            machine.playable()!!.platformId
        }
    }

    @Test fun everySystemTakesItsTurnBeforeAnyComesUpAgain() {
        for (seed in 1..50) {
            val landed = spins(systems.size, seed)
            assertEquals("each of the ${systems.size} systems once in ${systems.size} spins (seed $seed)", systems.toSet(),
                landed.toSet())
        }
    }

    @Test fun aLibraryHeavyInTwoSystemsDoesNotLandOnThemMostOfTheTime() {
        for (seed in 1..50) {
            val landed = spins(20, seed)
            val heavy = landed.count { it == "nintendo-3ds" || it == "switch" }
            assertTrue("3DS and Switch $heavy of 20 (seed $seed)", heavy <= 4)
            assertTrue("no system more than twice in 20", landed.groupingBy { it }.eachCount().values.all { it <= 2 })
        }
    }

    @Test fun theSameSystemNeverComesUpTwiceRunningWhileAnotherCanPlay() {
        for (seed in 1..50) {
            val landed = spins(60, seed)
            for (i in 1 until landed.size) assertNotEquals("spins ${i - 1} and $i (seed $seed)", landed[i - 1], landed[i])
        }
    }

    @Test fun aSystemsGamesAllComeUpBeforeAnyRepeats() = runBlocking {
        val twenty = (0 until 20).map { ReelGame("6f1c2a52-0000-4000-8000-%012d".format(it), "Game $it", "nes", 1) }
        for (seed in 1..10) {
            val machine = SlotMachine(twenty, genreOf = { null }, random = Random(seed))
            val landed = (1..20).map { machine.settle(machine.pull()!!); machine.playable()!!.id }
            assertEquals("twenty spins, twenty different games (seed $seed)", 20, landed.toSet().size)
        }
    }
}
