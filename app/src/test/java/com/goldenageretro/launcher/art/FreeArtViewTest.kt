/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import org.junit.Assert.assertEquals
import org.junit.Test

/** INV-646 (baseline 1055): a platform menu shows only the free-art run started from it. */
class FreeArtViewTest {
    private fun run(label: String?, running: Boolean) =
        FreeArtBatch.Progress(total = 86, checked = 86, added = 77, running = running, unreachable = false, label = label)

    @Test fun aFinishedRunShowsOnlyInItsOwnPlatformsMenu() {
        val gameCube = run("GameCube", running = false)
        assertEquals(FreeArtBatch.View.OWN, FreeArtBatch.view(gameCube, "GameCube"))
        // Found on the Odin: Game Boy's menu said GameCube's "Done: 77 games got pictures".
        assertEquals(FreeArtBatch.View.NONE, FreeArtBatch.view(gameCube, "Game Boy"))
    }

    @Test fun aRunStillGoingForAnotherPlatformIsSaidAsSuch() {
        assertEquals(FreeArtBatch.View.ELSEWHERE, FreeArtBatch.view(run("GameCube", running = true), "Game Boy"))
        assertEquals(FreeArtBatch.View.OWN, FreeArtBatch.view(run("Game Boy", running = true), "Game Boy"))
    }

    @Test fun aResumedRunWithoutAPlatformIsNeverClaimedByAMenu() {
        assertEquals(FreeArtBatch.View.ELSEWHERE, FreeArtBatch.view(run(null, running = true), "GameCube"))
        assertEquals(FreeArtBatch.View.NONE, FreeArtBatch.view(run(null, running = false), "GameCube"))
        assertEquals(FreeArtBatch.View.NONE, FreeArtBatch.view(null, "GameCube"))
    }
}
