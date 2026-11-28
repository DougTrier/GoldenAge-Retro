/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performImeAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.LibraryChromeHarness.Profile
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A diagnostic adapter for LibraryPlaceholderTest 01 (baseline 182), whose restored run failed first at "prerequisite:
 * the on-screen keyboard is shown within 20000 ms": the original's own steps, helpers, messages and 20-second bound,
 * unchanged and in order (its route stays the original semantic one), inside a diagnosis that reports the field, its
 * focus, window focus, the keyboard and the timeline (window focus, layouts, lifecycle) at the failure, then throws the
 * same failure. LibraryPlaceholderTest itself is unchanged; the same diagnosis in its own class sequence is the
 * unintegrated proposal in proposals/. No qualification credit either way.
 */
@RunWith(AndroidJUnit4::class)
class PlaceholderKeyboardDiagnosticTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val shell = LibraryShellFixtures(ui, chrome)
    private val timeline = ImeTimeline()
    private val input = RealInput(ui, timeline)

    @After fun retire() = input.retire()

    @Test fun placeholder01WithItsOriginalAssertionsDiagnosed() {
        input.attach()
        timeline.diagnosed("Placeholder01", { input.describe(LibraryChromeHarness.FIELD) }) {
            timeline.mark("show F2_360")
            chrome.show(Profile.F2_360)
            timeline.mark("typeWords (one real Android touch, baseline187)")
            chrome.typeWords(NO_MATCH)
            timeline.mark("awaitKeyboard(true), the original 20000 ms bound")
            shell.awaitKeyboard(true)
            // The search key ends typing and closes the keyboard (baseline 248); the cards' place, which gives way
            // to the search while the keyboard is open (decision 31A, INV-519), returns for the paragraph.
            ui.onNode(hasContentDescription(LibraryChromeHarness.FIELD), useUnmergedTree = true).performImeAction()
            shell.awaitKeyboard(false)
            val (lines, _) = shell.assertReadLineByLine(shell.noMatchParagraph(NO_MATCH))
            assertTrue("prerequisite: the paragraph is more than one line at this size ($lines)", lines > 1)
            assertTrue("the keyboard stays closed throughout line reading", !chrome.keyboardUp())
        }
    }

    private companion object {
        const val NO_MATCH = "qqqzzz wwwxxx"
    }
}
