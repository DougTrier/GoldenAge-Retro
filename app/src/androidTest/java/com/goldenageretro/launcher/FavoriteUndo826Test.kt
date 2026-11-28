/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryFavoriteJobsRead
import com.goldenageretro.persistence.LibraryFavoriteSnapshot
import com.goldenageretro.persistence.LibraryFavoriteState
import com.goldenageretro.persistence.LibraryShelf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual normal-app Add/Undo over the separately counted815 three-file setup; no other app or game launch. */
@RunWith(AndroidJUnit4::class)
class FavoriteUndo826Test {
    @get:Rule val ui826 = createAndroidComposeRule<MainActivity>()
    private val context826 = InstrumentationRegistry.getInstrumentation().targetContext
    private val shelf826: LibraryShelf = LibraryShelf.open(context826)

    private fun word826(id826: Int): String = context826.getString(id826)

    private fun jobs826(): List<LibraryFavoriteSnapshot> = runBlocking {
        val read826 = shelf826.bulkFavorites().jobs()
        check(read826 is LibraryFavoriteJobsRead.Ready)
        check(read826.next == null)
        read826.jobs
    }

    private fun press826(text826: String) {
        val target826 = hasText(text826) and hasClickAction()
        ui826.waitUntil(15000) { ui826.onAllNodes(target826).fetchSemanticsNodes().isNotEmpty() }
        ui826.onAllNodes(target826).onFirst().performScrollTo().performClick()
        ui826.waitForIdle()
    }

    private fun select826() {
        val play826 = hasContentDescription(context826.getString(R.string.card_play_game, ""), substring = true)
        ui826.waitUntil(15000) {
            ui826.onAllNodes(play826).fetchSemanticsNodes().isNotEmpty() &&
                ui826.onAllNodes(hasText(word826(R.string.favorite266_jobs))).fetchSemanticsNodes().isEmpty()
        }
        ui826.waitForIdle()
        val card826 = hasContentDescription(context826.getString(R.string.browser_open_game, ""), substring = true)
        ui826.waitUntil(15000) { ui826.onAllNodes(card826).fetchSemanticsNodes().isNotEmpty() }
        ui826.onAllNodes(card826).onFirst().performTouchInput { longClick(center) }
        press826(word826(R.string.batch_select))
    }

    @Test fun completedUndoShowsSuccessAndExactCountsWithoutReservationFailure() {
        assertEquals("com.goldenageretro.launcher.proof", context826.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("favorite826-mode"))
        val tab826 = hasText(word826(R.string.library)) and
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        ui826.waitUntil(20000) { ui826.onAllNodes(tab826).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(3L, runBlocking { shelf826.platforms().first })
        assertEquals(0L, runBlocking { shelf826.favorites() })
        assertTrue(jobs826().isEmpty())
        select826()
        press826(context826.getString(R.string.batch_select_all, "3"))
        press826(word826(R.string.favorite266_add_selected))
        ui826.waitUntil(15000) { jobs826().singleOrNull()?.state == LibraryFavoriteState.Complete }
        val complete826 = jobs826().single()
        assertEquals(3L, complete826.counts.added)
        assertEquals(3L, runBlocking { shelf826.favorites() })
        select826()
        press826(word826(R.string.favorite266_jobs))
        press826(word826(R.string.favorite266_undo))
        ui826.waitUntil(15000) { jobs826().singleOrNull()?.state == LibraryFavoriteState.Undone }
        val undone826 = jobs826().single()
        assertEquals(complete826.jobId, undone826.jobId)
        assertEquals(3L, undone826.counts.undoProcessed)
        assertEquals(3L, undone826.counts.undone)
        assertEquals(0L, runBlocking { shelf826.favorites() })
        ui826.waitUntil(15000) {
            ui826.onAllNodes(hasText(word826(R.string.favorite266_undone))).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("a successful Undo is not an unavailable-reservation failure",
            ui826.onAllNodes(hasText(word826(R.string.favorite266_undo_unavailable))).fetchSemanticsNodes().isEmpty())
    }
}
