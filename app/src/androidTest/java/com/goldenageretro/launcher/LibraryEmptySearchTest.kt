/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A search in a library never built (baseline 560; INV-461): the shipped MainActivity on a store with no published
 * view, before any scan (the root runs it after clearing the debug app's data). Typed words are answered as the empty
 * Library answers, with its own Add game folders action, never "can't be read right now" with Retry; and an explicit
 * typed "go to" still offers its row, since an empty library has no title it could mean.
 */
@RunWith(AndroidJUnit4::class)
class LibraryEmptySearchTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context get() = ui.activity

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun drawn(value: String) = ui.onAllNodes(hasText(value), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun await(what: String, condition: () -> Boolean) {
        try {
            ui.waitUntil(WAIT_MS) { condition() }
        } catch (_: ComposeTimeoutException) {
            throw AssertionError("$what within $WAIT_MS ms")
        }
    }

    private fun emptyLibraryShown() {
        await("prerequisite: the Library shows a library never built (clear the app's data first)") {
            drawn(text(R.string.quick_scan_title)) &&
                ui.onAllNodes(hasText(text(R.string.quick_scan_manual)) and hasClickAction())
                    .fetchSemanticsNodes().size == 1
        }
    }

    private fun type(words: String) {
        ui.onNode(hasContentDescription(FIELD)).performClick()
        ui.onNode(hasContentDescription(FIELD)).performTextInput(words)
        ui.waitForIdle()
    }

    @Test fun wordsInALibraryNeverBuiltAreAnsweredAsTheEmptyLibraryNeverAsUnreadable() {
        emptyLibraryShown()
        type("mario")
        // Either answer settles it; "No games yet" was already shown before typing, so the answer is read again after the
        // search's settle delay and its pool read have certainly finished, and only then judged.
        val settled = { (drawn(text(R.string.browser_empty)) || drawn(text(R.string.browser_unavailable))) &&
            !drawn(text(R.string.browser_searching)) }
        await("the search answers", settled)
        Thread.sleep(ANSWER_MS)
        ui.waitForIdle()
        await("the search's answer holds", settled)
        assertFalse("never said as a failure to read", drawn(text(R.string.browser_unavailable)))
        assertFalse("no Retry for a library that was never built", drawn(text(R.string.browser_retry)))
        assertTrue("the empty library keeps its own action",
            ui.onAllNodes(hasText(text(R.string.browser_add_folders)) and hasClickAction()).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun anExplicitGoToInALibraryNeverBuiltStillOffersItsRow() {
        emptyLibraryShown()
        type("go to BBS")
        await("the typed go-to offers its row") {
            drawn(text(R.string.nav_go_to_typed, "BBS")) &&
                ui.onAllNodes(hasClickAction() and hasText("BBS") and hasText(text(R.string.nav_group_pages)))
                    .fetchSemanticsNodes().isNotEmpty()
        }
        assertFalse("never said as a failure to read", drawn(text(R.string.browser_unavailable)))
    }

    private companion object {
        const val FIELD = "search"
        const val WAIT_MS = 20_000L
        /** Well past the search's settle delay and an empty store's refused read. */
        const val ANSWER_MS = 2_000L
    }
}
