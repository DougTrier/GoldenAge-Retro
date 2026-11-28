/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.EDGE_PX
import com.goldenageretro.launcher.LibraryChromeHarness.Profile
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A diagnostic adapter for LibraryShellTest 01 (baseline 182), which fails on API 30 in its class sequence at "Clear
 * lies wholly inside its scrolling viewport" and passed isolated: the original's own steps, helpers, messages and
 * 20-second bounds, unchanged and in order (its route stays the original semantic one), inside a diagnosis. On
 * failure it reports the Clear target as it lay before its reveal, a fresh node of the same id and a fresh match, the
 * moment and the timeline, then throws the same failure. LibraryShellTest itself is unchanged; the same diagnosis in
 * its own class sequence is the unintegrated proposal in proposals/. No qualification credit either way.
 */
@RunWith(AndroidJUnit4::class)
class ShellClearDiagnosticTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val shell = LibraryShellFixtures(ui, chrome)
    private val timeline = ImeTimeline()
    private val input = RealInput(ui, timeline)
    private var target: Pair<Int, String>? = null

    @After fun retire() = input.retire()

    private fun observe(): String {
        val held = target ?: return "no Clear target was read; ${input.describe(LibraryChromeHarness.FIELD)}"
        val fresh = runCatching { ImeFailureProbe.describe(ui.onNode(chrome.byId(held.first)).fetchSemanticsNode()) }
            .getOrElse { "unreadable (${it.javaClass.simpleName})" }
        val matched = runCatching { ImeFailureProbe.describe(chrome.clearButton()) }
            .getOrElse { "unreadable (${it.javaClass.simpleName})" }
        return "Clear before its reveal: ${held.second} | fresh, same id: $fresh | fresh match: $matched | " +
            "header ${viewport { chrome.viewportOf(shell.tab(LIBRARY_TAB)) }} | " +
            "top ${viewport { chrome.topViewport() }} " +
            "| ${input.describe(LibraryChromeHarness.FIELD)}"
    }

    private fun viewport(node: () -> SemanticsNode?): String =
        runCatching { node()?.let { ImeFailureProbe.describe(it) } ?: "none" }.getOrElse { "unreadable" }

    @Test fun shell01WithItsOriginalAssertionsDiagnosed() {
        input.attach()
        timeline.diagnosed("Shell01", ::observe) {
            // typedWithKeyboard(Profile.F2_360), as LibraryShellTest writes it.
            timeline.mark("show F2_360")
            chrome.show(Profile.F2_360)
            timeline.mark("typeWords (one real Android touch, baseline187)")
            chrome.typeWords(WORDS)
            shell.awaitKeyboard(true)
            // assertSeparateViewports(), as LibraryShellTest writes it.
            timeline.mark("assertSeparateViewports")
            val header = checkNotNull(chrome.viewportOf(shell.tab(LIBRARY_TAB))) {
                "prerequisite: the header lies in its own viewport"
            }
            val top = chrome.topViewport()
            assertTrue("the header is its own viewport, apart from the page's", header.id != top.id)
            assertTrue("the header viewport is at least one tab tall",
                header.size.height >= shell.tab(LIBRARY_TAB).size.height - EDGE_PX)
            assertTrue("the page lies below the header", chrome.top(top) >= chrome.bottom(header) - EDGE_PX)
            val clear = chrome.clearButton()
            target = clear.id to ImeFailureProbe.describe(clear)
            chrome.assertRevealed(clear, "Clear")
            assertTrue("prerequisite: the keyboard is still shown", chrome.keyboardUp())
        }
    }

    private companion object {
        const val WORDS = "zelda"
        const val LIBRARY_TAB = "Library"
    }
}
