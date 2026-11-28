/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Manual's search with the real keyboard through its lifecycle (baseline 182; INV-19/20/21/307/329/330/332), on
 * the actual shell, Manual page, durable place store and bundled theme, in the profile the runner names (`-e
 * imeProfile`; P360 is checked here, the Manual harness having no phone profile). Every action is real input
 * (RealInput): passive D-pad arrival opens nothing; a real A or raw touch opens the keyboard exactly once; the words
 * survive Back with focus handed back to the box; moving to another page or recreating the activity never reopens it;
 * a fresh request after a close opens it exactly once. The setup's own tab press is the harness's documented route.
 */
@RunWith(AndroidJUnit4::class)
class ManualImeLifecycleTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val manual = ManualSearchHarness(ui)
    private val timeline = ImeTimeline()
    private val input = RealInput(ui, timeline)
    private val surface = ManualImeSurface(manual)
    private val ime = ImeLifecycle(surface, input)

    @After fun dispose() {
        input.retire()
        manual.dispose()
    }

    private fun shown(what: String, actualShell: Boolean = false, block: () -> Unit) {
        input.attach()
        timeline.diagnosed(what, { input.describe(surface.fieldName) }) {
            manual.show(ImeRunnerProfile.manual(), actualShell = actualShell)
            if (ImeRunnerProfile.named() == "P360") assertPhone()
            block()
        }
    }

    /** The P360 profile: a phone-width window at ordinary text size. */
    private fun assertPhone() {
        var density = 1f
        var scale = 1f
        ui.activityRule.scenario.onActivity {
            density = it.resources.displayMetrics.density
            scale = it.resources.configuration.fontScale
        }
        val width = ui.onMainRoot().fetchSemanticsNode().size.width / density
        assertTrue("prerequisite: profile P360; measured $width dp, font $scale",
            width in NARROWEST_DP..COMPACT_DP && scale < LARGE)
    }

    // 01
    @Test fun passiveDPadArrivalOnTheSearchLeavesTheKeyboardClosed() = shown("M01") { ime.passiveArrival() }

    // 02 (MainActivity delivers A as D-pad centre)
    @Test fun aRealButtonAOnTheSearchOpensTheKeyboardOnce() =
        shown("M02") { ime.keyAdmission(KeyEvent.KEYCODE_BUTTON_A, "A") }

    // 03
    @Test fun aRawTouchOnTheSearchOpensTheKeyboardOnce() = shown("M03") { ime.touchAdmission() }

    // 04
    @Test fun rawTypedWordsSurviveBackWithFocusHandedToTheBox() = shown("M04") { ime.backKeepsWords(WORDS) }

    // 05
    @Test fun movingToAnotherPageAndBackDoesNotReopenTheKeyboard() = shown("M05") {
        ime.backKeepsWords(WORDS)
        val away = input.touch(ui.onNode(tab(LIBRARY)).fetchSemanticsNode(), "the Library tab")
        input.await("the Library page is shown") { input.fields(LibraryChromeHarness.FIELD) == 1 }
        input.assertStaysClosed("on the Library page", away)
        val back = input.touch(ui.onNode(tab(ManualSearchHarness.MANUAL_TAB)).fetchSemanticsNode(), "the Manual tab")
        input.await("the Manual's search is shown again") { input.fields(surface.fieldName) == 1 }
        input.assertStaysClosed("back on the Manual page", back)
    }

    // 06
    @Test fun recreatingAfterTheKeyboardClosedDoesNotReopenIt() = shown("M06", actualShell = true) {
        ime.backKeepsWords(WORDS)
        val at = input.recreate()
        input.await("the recreated activity shows a page with a search") {
            input.fields(surface.fieldName) + input.fields(LibraryChromeHarness.FIELD) > 0
        }
        input.assertStaysClosed("after the activity was recreated", at.from)
        input.assertNoKeyboardInTheNewWindow(at)
        assertEquals("the Manual is still the page shown after recreation (no Library search)", 0,
            input.fields(LibraryChromeHarness.FIELD))
        assertEquals("exactly one Manual search field after recreation", 1, input.fields(surface.fieldName))
        assertEquals("the typed words survive recreation", WORDS, input.words(surface.fieldName))
    }

    // 07
    @Test fun aFreshRequestAfterARealCloseOpensTheKeyboardOnceMore() =
        shown("M07") { ime.freshRequestAfterClose(WORDS) }

    private fun tab(name: String) = hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private companion object {
        const val WORDS = "wifi"
        const val LIBRARY = "Library"
        const val NARROWEST_DP = 340f
        const val COMPACT_DP = 600f
        const val LARGE = 1.5f
    }
}
