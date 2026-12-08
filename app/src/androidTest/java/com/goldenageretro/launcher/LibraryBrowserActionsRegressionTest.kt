/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Populated-library regression coverage for [LibraryBrowser] actions after asynchronous `outOfViewGames()`
 * exclusions finish loading: verifies Play With, Options -> Hide, and Options -> Select / Multi-Select toggle
 * all operate against live state holders rather than stale initial-composition captures.
 */
@RunWith(AndroidJUnit4::class)
class LibraryBrowserActionsRegressionTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private var fixture: GenreEditorFixture? = null

    @After fun detach() {
        ui.runOnUiThread { ui.activity.setContent { } }
        ui.waitForIdle()
        fixture?.close()
        fixture = null
    }

    private fun mountPopulatedLibrary(count: Int = 3): GenreEditorFixture {
        val owned = GenreEditorFixture(gameCount = count)
        fixture = owned
        owned.publishUnified()
        ui.runOnUiThread {
            ui.activity.setContent {
                CompositionLocalProvider(
                    LocalContext provides owned.context,
                    LocalActivityResultRegistryOwner provides ui.activity,
                ) {
                    LibraryBrowser(theme, onOpenFolders = {})
                }
            }
        }
        ui.waitUntil(30_000) {
            ui.onAllNodes(hasContentDescription("Open ", substring = true)).fetchSemanticsNodes().size >= count
        }
        return owned
    }

    private fun openFirstGameOptions() {
        ui.onAllNodes(hasContentDescription("Open ", substring = true))[0]
            .performSemanticsAction(SemanticsActions.OnLongClick)
        val hideLabel = ui.activity.getString(R.string.browser_hide)
        ui.waitUntil(15_000) {
            ui.onAllNodes(hasText(hideLabel) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().size == 1
        }
    }

    @Test fun optionsPlayWith_opensPlayWithDialogAfterAsyncExclusionsSettle() {
        val owned = mountPopulatedLibrary(count = 2)
        openFirstGameOptions()
        val playWithLabel = ui.activity.getString(R.string.card_play_with)
        ui.onNode(hasText(playWithLabel) and hasAnyAncestor(isDialog())).performClick()
        val firstTitle = GameTitles.clean(owned.games[0].title ?: "")
        val expectedTitle = ui.activity.getString(R.string.play_with_title, firstTitle)
        ui.waitUntil(15_000) {
            ui.onAllNodes(hasText(expectedTitle) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().size == 1
        }
    }

    @Test fun optionsHide_hidesGameFromVisibleGridAndPersistsHiddenCount() {
        val owned = mountPopulatedLibrary(count = 2)
        openFirstGameOptions()
        val hideLabel = ui.activity.getString(R.string.browser_hide)
        ui.onNode(hasText(hideLabel) and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(20_000) {
            ui.onAllNodes(hasContentDescription("Open ", substring = true)).fetchSemanticsNodes().size == 1
        }
        val hiddenCount = runBlocking { LibraryShelf.open(owned.context).hidden() }
        assertEquals("exactly one game should be persisted as hidden", 1L, hiddenCount)
    }

    @Test fun optionsSelectMode_togglesAndCapturesSelectionOnCardTap() {
        mountPopulatedLibrary(count = 2)
        openFirstGameOptions()
        val selectLabel = ui.activity.getString(R.string.batch_select)
        ui.onNode(hasText(selectLabel) and hasAnyAncestor(isDialog())).performClick()
        val doneSelecting = ui.activity.getString(R.string.batch_done)
        ui.waitUntil(15_000) {
            ui.onAllNodes(hasText(doneSelecting)).fetchSemanticsNodes().isNotEmpty()
        }
        val selectedOne = ui.activity.resources.getQuantityString(R.plurals.batch_selected, 1, "1")
        ui.onAllNodes(hasContentDescription("Cloud Harbor Dash 0", substring = true))[0].performClick()
        ui.waitUntil(15_000) {
            ui.onAllNodes(hasText(selectedOne, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        val selectAllTwo = ui.activity.getString(R.string.batch_select_all, "2")
        ui.waitUntil(15_000) {
            ui.onAllNodes(hasText(selectAllTwo)).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasText(selectAllTwo)).performClick()
        val selectedTwo = ui.activity.resources.getQuantityString(R.plurals.batch_selected, 2, "2")
        ui.waitUntil(15_000) {
            ui.onAllNodes(hasText(selectedTwo, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "selection bar should report 2 selected games after Select all",
            ui.onAllNodes(hasText(selectedTwo, substring = true)).fetchSemanticsNodes().isNotEmpty(),
        )
    }
}
