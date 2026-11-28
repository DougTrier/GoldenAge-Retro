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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.semantics.Role
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.EDGE_PX
import com.goldenageretro.launcher.LibraryChromeHarness.Companion.FIELD
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * Baseline 179 acceptance fixtures over the actual shell, store and keyboard, independent of how the header and page
 * are allocated: they read only semantics geometry, real laid-out glyph lines, the real store and Android's own IME
 * insets. A paragraph is read line by line by [LibraryLineOracle]; whole activation bounds are a separate assertion;
 * nothing is called whole from a node's mere presence. The only store writer is [OwnedHiddenLibrary] (179C1).
 */
internal class LibraryShellFixtures(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val chrome: LibraryChromeHarness,
) {
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val lines = LibraryLineOracle(ui, chrome)

    /** The theme's action height, the smallest whole activation bounds (INV-51), in pixels. */
    fun actionPx(): Float = theme.metric(MetricRole.ACTION) * ui.density.density

    /** The five header tabs, by their written names, as Android exposes them: one Tab role each. */
    fun tab(name: String): SemanticsNode = ui.onNode(hasText(name) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab), useUnmergedTree = false).fetchSemanticsNode()

    /** Waits, bounded, until Android reports the on-screen keyboard [up] or not; a failure is a prerequisite. */
    fun awaitKeyboard(up: Boolean) = chrome.await("the on-screen keyboard is ${if (up) "shown" else "hidden"}") {
        chrome.keyboardUp() == up
    }

    /** The one search field's node id, its typed words, and how many search fields exist (exactly one, always). */
    data class FieldIdentity(val id: Int, val words: String, val fields: Int)

    fun fieldIdentity(): FieldIdentity {
        val fields = ui.onAllNodes(hasContentDescription(FIELD), useUnmergedTree = true).fetchSemanticsNodes()
        val field = fields.first()
        return FieldIdentity(field.id, field.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty(),
            fields.size)
    }

    /**
     * [node] is a whole activation target: revealed into its own viewport, wholly inside it and on screen, and at least
     * the theme's action height in both directions (INV-51). Text being whole is asserted separately.
     */
    fun assertWholeActivation(node: SemanticsNode, what: String) {
        val shown = chrome.reveal(node)
        chrome.assertRevealed(shown, what)
        assertTrue("$what keeps at least the action height (${shown.size.height})",
            shown.size.height >= actionPx() - EDGE_PX)
        assertTrue("$what keeps at least the action width (${shown.size.width})",
            shown.size.width >= actionPx() - EDGE_PX)
    }

    /** The paragraph [text] read line by line, each line wholly in view on the visible screen ([LibraryLineOracle]). */
    fun assertReadLineByLine(text: String): Pair<Int, Float> = lines.assertReadLineByLine(text)

    /**
     * The paragraph a search of [words] matching nothing puts in the cards' place: in a library with no games and none
     * hidden, the empty library's own answer (INV-565), else "Nothing matches" (October 15, 2026: the emulators'
     * libraries are empty, so these cases met the empty library's answer once INV-565 restored it).
     */
    fun noMatchParagraph(words: String): String {
        val (total, _, hidden) = chrome.storeState()
        return if (total == 0L && hidden == 0L) ui.activity.getString(R.string.browser_empty)
        else "Nothing matches “$words”."
    }

    /**
     * The typed words' laid-out style against the hint's (design r1, R3): the same font family, weight and style (the
     * one style the theme's role mapping resolves) and the same size, read from each label's own text layout. Call
     * with words typed; the hint is laid out by the same search box while it is empty, so [hint] is read first.
     */
    data class FieldStyle(val family: Any?, val weight: Any?, val style: Any?, val size: Any)

    fun styleOf(layout: androidx.compose.ui.text.TextLayoutResult) = layout.layoutInput.style.let {
        FieldStyle(it.fontFamily, it.fontWeight, it.fontStyle ?: androidx.compose.ui.text.font.FontStyle.Normal,
            it.fontSize)
    }

    /** The hint's style, read while the field is empty. */
    fun hintStyle(): FieldStyle = styleOf(chrome.layout(chrome.label(LibraryChromeHarness.SEARCH)))

    /** The typed words' style, read from the field's own text layout. */
    fun typedStyle(): FieldStyle = styleOf(chrome.layout(chrome.field()))

    /**
     * The moved primary action (design r1, R1) lies in the footer's own scrolling viewport, the same one as the
     * footer's count, never in the cards' body.
     */
    fun assertInFooterViewport(node: SemanticsNode, footerText: String, what: String) {
        val viewport = chrome.viewportOf(node)
        assertTrue("$what lies in a scrolling viewport", viewport != null)
        assertEquals("$what shares the footer's own viewport with '$footerText'",
            chrome.viewportOf(chrome.label(footerText))?.id, checkNotNull(viewport).id)
    }

    /**
     * On a wide page the moved primary action lies in the footer's own scrolling viewport, which holds no count: owner
     * 399 (2842c3c6) put a wide page's [count] beneath the platform list. The footer's viewport is the scroller below
     * the top chrome's, never the top chrome's own (baseline 581).
     */
    fun assertInWideFooterViewport(node: SemanticsNode, count: String, what: String) {
        val viewport = chrome.viewportOf(node)
        assertTrue("$what lies in a scrolling viewport", viewport != null)
        val top = chrome.topViewport()
        assertTrue("$what lies in the footer's own viewport, not the top chrome's", checkNotNull(viewport).id != top.id)
        assertTrue("$what's viewport lies below the top chrome's", chrome.top(viewport) >= chrome.bottom(top) - EDGE_PX)
        assertTrue("on a wide page '$count' is not in the footer's viewport (owner 399)",
            chrome.viewportOf(chrome.label(count))?.id != viewport.id)
    }
}
