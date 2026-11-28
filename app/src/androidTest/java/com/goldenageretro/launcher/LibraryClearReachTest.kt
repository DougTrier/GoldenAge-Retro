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
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.EDGE_PX
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.FIELD
import com.goldenageretro.launcher.LibraryChromeHarness.Profile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Clear with the real keyboard open at twice-size text on a 360 dp phone (baselines 189 and 189 C1;
 * INV-20/44/51/307/329), on the actual shell, store and keyboard, once the layout is stable under the keyboard (stable,
 * never claimed final). 01 proves activation only: a real touch where Clear is visible empties the field. 04 proves
 * whole-target reachability by a person: a few real finger drags (bounded, each released at rest, the direction chosen
 * afresh from fresh geometry after each) bring the entire Clear inside its viewport and unclipped on screen, and only
 * then does a real touch activate it. 02: the page's footer lies wholly above the keyboard's top as Android reports it,
 * and Clear is revealed whole there by its viewport's own scroll. 03: a keyboard changing the layout between a reveal
 * and its measurement is named by the harness, never measured, and never acceptance. The keyboard is opened only by
 * the touch that asks for it and closed only by the user's own Back.
 */
@RunWith(AndroidJUnit4::class)
class LibraryClearReachTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule(order = 1) val diagnosis: org.junit.rules.TestRule = ImeDiagnosticRule(ui, FIELD)
    private val chrome = LibraryChromeHarness(ui)
    private val shell = LibraryShellFixtures(ui, chrome)

    /** The shell at twice size with words typed by a real touch and Android's keyboard shown, its layout stable. */
    private fun typedWithKeyboard(): LibraryKeyboardLayout.Reading {
        chrome.show(Profile.F2_360)
        chrome.typeWords(WORDS)
        shell.awaitKeyboard(true)
        return chrome.awaitLayoutSettled("after typing")
    }

    /** Clear and its viewport, both fetched afresh now. */
    private fun clearAndViewport(): Pair<SemanticsNode, SemanticsNode> {
        val clear = chrome.clearButton()
        return clear to checkNotNull(chrome.viewportOf(clear)) { "Clear is in no scrolling viewport" }
    }

    /** The whole Clear inside its viewport, and nothing of it clipped on screen (its clipped bounds are its size). */
    private fun wholeInside(clear: SemanticsNode, viewport: SemanticsNode): Boolean {
        val shown = clear.boundsInWindow
        return chrome.inside(clear, viewport) && shown.height >= clear.size.height - EDGE_PX &&
            shown.width >= clear.size.width - EDGE_PX
    }

    private fun describe(clear: SemanticsNode, viewport: SemanticsNode) =
        "Clear ${chrome.top(clear)}..${chrome.bottom(clear)} shown ${clear.boundsInWindow}, viewport " +
            "${chrome.top(viewport)}..${chrome.bottom(viewport)} scroll ${chrome.scroll(viewport)}"

    // 01
    @Test fun withTheKeyboardOpenARealTouchOnClearsVisiblePartActivatesIt() {
        typedWithKeyboard()
        val clear = chrome.clearButton()
        val visible = clear.boundsInWindow
        assertTrue("prerequisite: part of Clear is visible to touch ($visible)",
            visible.height >= 1f && visible.width >= 1f)
        val before = shell.fieldIdentity()
        LibraryTouchMode(ui).touch(clear, "Clear's visible part")
        assertEquals("a real touch on Clear's visible part activates it: the field is emptied (activation only, not " +
            "whole-target reachability)", "", chrome.typed().first)
        assertEquals("the same one field, now empty", LibraryShellFixtures.FieldIdentity(before.id, "", 1),
            shell.fieldIdentity())
        chrome.assertNothingDispatched("after touching Clear")
    }

    // 02
    @Test fun theStableKeyboardLayoutKeepsThePageAboveTheKeyboardAndClearIsRevealedWholeThere() {
        val stable = typedWithKeyboard()
        assertTrue("prerequisite: the keyboard is shown in the stable layout ($stable)", stable.keyboard)
        // Owner 399 (2842c3c6) left the narrow footer only its count, so the count places the footer (baseline 538); it
        // was the touch hint beside it before.
        chrome.await("the footer's count of the typed words") { chrome.resultCountNode() != null }
        val count = checkNotNull(chrome.resultCountNode()) { "the footer's count is shown" }
        val footer = checkNotNull(chrome.viewportOf(count)) { "the footer's count is in no viewport" }
        val keyboardTop = stable.decorHeight - stable.bottomInset
        val footerBottom = stable.viewTop + chrome.bottom(footer)
        assertTrue("the page's footer lies wholly above the keyboard's top as Android reports it (footer bottom " +
            "$footerBottom, keyboard top $keyboardTop; $stable)", footerBottom <= keyboardTop + EDGE_PX)
        chrome.assertRevealed(chrome.clearButton(), "Clear")
        assertTrue("prerequisite: the keyboard is still shown", chrome.keyboardUp())
    }

    // 03
    @Test fun aKeyboardChangingTheLayoutBetweenARevealAndItsMeasurementIsNamed() {
        typedWithKeyboard()
        chrome.reveal(chrome.clearButton())
        chrome.key(KeyEvent.KEYCODE_BACK)
        shell.awaitKeyboard(false)
        val named = runCatching { chrome.assertSameLayout("Clear") }.exceptionOrNull()
        assertTrue("a layout change between a reveal and its measurement is named, never measured whole ($named)",
            named is AssertionError && named.message.orEmpty().startsWith(CHANGED))
        assertEquals("the words survive the keyboard closing", WORDS, shell.fieldIdentity().words)
    }

    // 04 (189 C1)
    @Test fun withTheKeyboardOpenBoundedRealDraggingBringsTheWholeClearIntoViewBeforeItIsTouched() {
        val stable = typedWithKeyboard()
        val drag = LibraryRealDrag(ui)
        val start = clearAndViewport().let { (clear, viewport) -> describe(clear, viewport) }
        var drags = 0
        var now = clearAndViewport()
        while (!wholeInside(now.first, now.second) && drags < MAX_DRAGS) {
            val (clear, viewport) = now
            drag.drag(viewport, up = chrome.bottom(clear) > chrome.bottom(viewport))
            drags++
            now = clearAndViewport()
        }
        val (clear, viewport) = now
        assertTrue("a person's bounded real dragging brings the whole Clear inside its viewport ($drags of " +
            "$MAX_DRAGS drags; from $start to ${describe(clear, viewport)})", wholeInside(clear, viewport))
        val after = chrome.awaitLayoutSettled("after dragging")
        assertTrue("prerequisite: the dragging ran on the one stable layout under the keyboard ($stable to $after)",
            after.sameLayout(stable))
        assertTrue("prerequisite: the keyboard is still shown", chrome.keyboardUp())
        val before = shell.fieldIdentity()
        LibraryTouchMode(ui).touch(clear, "the whole Clear")
        assertEquals("a real touch on the whole Clear empties the field", "", chrome.typed().first)
        assertEquals("the same one field, now empty", LibraryShellFixtures.FieldIdentity(before.id, "", 1),
            shell.fieldIdentity())
        chrome.assertNothingDispatched("after dragging and touching Clear")
    }

    private companion object {
        const val WORDS = "zelda"
        const val MAX_DRAGS = 6
        const val CHANGED = "prerequisite: the keyboard did not change the layout " +
            "between the reveal and its measurement"
    }
}
