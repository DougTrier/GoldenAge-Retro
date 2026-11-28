/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.NeedsReviewService
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * INV-797: a kept game says so in its own row for a moment, then leaves the Needs review list and its count, so the
 * next game is right there; Undo (a fresh state) brings it back. Doug, 2026-11-04: "there needs to be clairificated
 * that it saved then it needs to dissapear from the needs review list so i can move to the next one".
 */
class ReviewSettled1122Test {
    private fun file(id: String) = NeedsReviewService.File("game-$id", id, "$id.m3u", "root")
    private val files = listOf(file("a"), file("b"))
    private val group = NeedsReviewService.Group(NeedsReviewService.Kind.Unresolved, "root", "folder", ".m3u", files, emptyList())

    @Test fun aKeptGameSaysSoThenLeavesTheListAndItsCount1122() {
        val kept = ReviewSettled().settle(listOf("a"), "Saved as a GameCube game.")
        assertEquals("shown with its confirmation first", files, kept.open(files))
        assertEquals("Saved as a GameCube game.", kept.said["a"])
        val gone = kept.shown()
        assertEquals("then gone, the next one is first", listOf(file("b")), gone.open(files))
        assertEquals(1, gone.left(2, listOf(group)))
        assertEquals("Undo: everything back", files, ReviewSettled().open(files))
    }
}
