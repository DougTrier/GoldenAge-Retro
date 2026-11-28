/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.launch.PlatformLaunchProblem
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryTitleSource
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Baseline 681 (INV-584): the Systems panel says, for each system in the library, how many games it has and why it is
 * or is not on the reels. Doug: "There is a lot of other games system though".
 */
class RandomGameSystemsTest {
    private var n = 0

    private fun game(platform: String?, unavailable: Boolean = false, hidden: Boolean? = false) = LibraryGamePreview(
        UUID.fromString("6f1c2a52-0000-4000-8000-%012d".format(n++)), platform, "Game $n", LibraryTitleSource.SOURCE_LABEL,
        unavailable, favorite = false, hidden = hidden, favoriteRevision = 0, hiddenRevision = 0, identityLinkRevision = 0,
        editable = true)

    @Test fun theCensusCountsEachSystemReachableAndAwayAndTheGamesWithoutASystem() {
        val entries = List(3) { game("nes") } + List(2) { game("nes", unavailable = true) } +
            List(4) { game("super-nintendo") } + List(5) { game(null) } + game("nes", hidden = true) +
            game("gameboy-advance", unavailable = true)
        val census = LibraryCensus.of(entries)
        assertEquals(SystemCount(reachable = 3, away = 2), census.systems["nes"])
        assertEquals(SystemCount(4, 0), census.systems["super-nintendo"])
        assertEquals("a system with only unreachable games is listed", SystemCount(0, 1), census.systems["gameboy-advance"])
        assertEquals("games without a system are counted, never pooled", 5, census.unsorted)
        assertEquals("all identified, unhidden entries can be selected", 10, census.pool.size)
        assertEquals(3, census.pool.count { it.preview?.unavailable == true })
        val eligible = entries.filter { it.hidden != true && it.platformId != null }
        assertEquals(eligible.map { it.gameId.toString() to it.platformId }, census.pool.map { it.id to it.platformId })
        assertEquals(eligible, census.pool.map { it.preview })
    }

    @Test fun eachConfirmedExclusionIsShownSeparatelyFromEligibility() {
        assertEquals(ReelStatus.OnReels, ReelStatus.of(null))
        assertEquals(ReelStatus.CoreMissing, ReelStatus.of(PlatformLaunchProblem.CoreMissing))
        assertEquals(ReelStatus.NoEmulator, ReelStatus.of(PlatformLaunchProblem.NoEmulator))
        assertEquals(ReelStatus.NoRoute, ReelStatus.of(PlatformLaunchProblem.NoRoute))
        assertEquals(setOf(ReelStatus.CoreMissing, ReelStatus.NoEmulator, ReelStatus.NoRoute),
            ReelStatus.entries.filter { it.excluded }.toSet())
    }
}
