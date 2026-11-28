/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.EDGE_PX
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * The line-by-line reading oracle (baseline 179; corrected in 179C1 for Sol's finding that it claimed on-screen
 * evidence from the nearest viewport alone). Every laid-out glyph line of a paragraph is brought into view by its own
 * viewport's real semantics scroll and must then lie wholly inside that viewport, inside every scrolling ancestor, and
 * inside the window's visible area: the root's bounds less the part the on-screen keyboard covers. A paragraph merely
 * being present is never a line read. Not checked (a stated gap): clipping by an ancestor that does not scroll, and
 * any other window drawn over this one; semantics exposes neither.
 */
internal class LibraryLineOracle(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val chrome: LibraryChromeHarness,
) {
    /** A glyph line's place in the root, in pixels. */
    private data class Line(val top: Float, val bottom: Float, val left: Float, val right: Float)

    private fun line(node: SemanticsNode, laid: TextLayoutResult, index: Int) = Line(
        chrome.top(node) + laid.getLineTop(index), chrome.top(node) + laid.getLineBottom(index),
        chrome.left(node) + laid.getLineLeft(index), chrome.left(node) + laid.getLineRight(index))

    /** Every scrolling ancestor of [node], nearest first. */
    private fun scrollers(node: SemanticsNode): List<SemanticsNode> =
        generateSequence(node.parent) { it.parent }
            .filter { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }.toList()

    /** The bottom of what the user can see, in root pixels: the root's bottom, or the keyboard's top if higher. */
    private fun visibleBottom(): Float {
        val root = ui.onMainRoot().fetchSemanticsNode()
        val keyboardTop = ui.runOnUiThread {
            val decor = ui.activity.window.decorView
            val at = IntArray(2).also { decor.getLocationOnScreen(it) }
            val ime = ViewCompat.getRootWindowInsets(decor)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
            (at[1] + decor.height - ime).toFloat()
        }
        return minOf(root.size.height.toFloat(), keyboardTop - root.positionOnScreen.y)
    }

    private fun assertSeen(at: Line, node: SemanticsNode, what: String) {
        for (port in scrollers(node)) {
            assertTrue("$what lies wholly inside scrolling ancestor ${port.id}", within(port, at))
        }
        val width = ui.onMainRoot().fetchSemanticsNode().size.width
        assertTrue("$what lies wholly in the window's visible area",
            at.top >= -EDGE_PX && at.bottom <= visibleBottom() + EDGE_PX && at.left >= -EDGE_PX &&
                at.right <= width + EDGE_PX)
    }

    /** Scrolls [port] so [at] lies inside it, if it does not; returns how far it moved. */
    private fun bringIn(port: SemanticsNode, at: Line): Float {
        val by = when {
            at.top < chrome.top(port) -> at.top - chrome.top(port)
            at.bottom > chrome.bottom(port) -> at.bottom - chrome.bottom(port)
            else -> 0f
        }
        if (by != 0f) {
            ui.onNode(chrome.byId(port.id), useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, by) }
            ui.waitForIdle()
        }
        return kotlin.math.abs(by)
    }

    private fun assertLaidWhole(text: String, node: SemanticsNode, laid: TextLayoutResult) {
        assertEquals("the paragraph is exactly '$text'", text, laid.layoutInput.text.text)
        assertFalse("'$text' is not ellipsized", (0 until laid.lineCount).any { laid.isLineEllipsized(it) })
        assertFalse("no line of '$text' is wider than its node", (0 until laid.lineCount).any {
            laid.getLineLeft(it) < -EDGE_PX || laid.getLineRight(it) > node.size.width + EDGE_PX
        })
    }

    /**
     * Reads [text] line by line (see the class): returns how many lines were read and how far the viewport scrolled
     * in all. When the paragraph is taller than its viewport the scroll must really advance.
     */
    fun assertReadLineByLine(text: String): Pair<Int, Float> {
        chrome.await("the exact paragraph '$text' is drawn before reading") { chrome.drawn(text) }
        val first = chrome.label(text)
        val laid = chrome.layout(first)
        assertLaidWhole(text, first, laid)
        val viewport = chrome.viewportOf(first)
        assertTrue("prerequisite: '$text' lies in its own scrolling viewport", viewport != null)
        val start = chrome.scroll(checkNotNull(viewport)).first
        var moved = 0f
        for (index in 0 until laid.lineCount) {
            val what = "line ${index + 1} of '$text'"
            val port = checkNotNull(chrome.viewportOf(chrome.label(text)))
            val before = line(chrome.label(text), laid, index)
            assertTrue("$what fits its viewport at all (${before.bottom - before.top} in ${port.size.height})",
                before.bottom - before.top <= port.size.height + EDGE_PX)
            moved += bringIn(port, before)
            val after = chrome.label(text)
            val at = line(after, laid, index)
            assertTrue("$what lies wholly inside its viewport", within(checkNotNull(chrome.viewportOf(after)), at))
            assertSeen(at, after, what)
        }
        if (laid.size.height > viewport.size.height + EDGE_PX) {
            val end = chrome.scroll(checkNotNull(chrome.viewportOf(chrome.label(text)))).first
            assertTrue("the viewport really scrolled to read '$text' ($start to $end)", end > start)
        }
        return laid.lineCount to moved
    }

    private fun within(port: SemanticsNode, at: Line) =
        at.top >= chrome.top(port) - EDGE_PX && at.bottom <= chrome.bottom(port) + EDGE_PX
}
