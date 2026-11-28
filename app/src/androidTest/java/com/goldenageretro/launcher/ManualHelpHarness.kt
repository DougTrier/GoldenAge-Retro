/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.goldenageretro.theme.ThemeResolver
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * The actual shell on the actual activity with the shipped bundled theme (baseline 167): FoundationShell routes to the
 * Manual through its own header tab, Back and compact switch. Two of its own callbacks are counted, never carried out:
 * Android Home settings (answering "unavailable") and each departure from Library. They show what those callbacks did,
 * not that nothing else in the app touched a service or the network.
 *
 * Expected text is written out here, independently of the resources under test. Each case states its profile as a
 * named prerequisite rather than assuming the emulator's geometry or font scale.
 *
 * Each case starts from the Manual's contents at its top (baseline 533): [show] first sets the Manual's own
 * remembered place to the empty place through `ManualStartingPlace`, so a search or reading place another case left
 * in the shared store never decides where this case's Manual opens.
 */
internal class ManualHelpHarness(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
) {
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    val homes = AtomicInteger()
    val departures = AtomicInteger()

    fun show() {
        ManualStartingPlace.atTheContents()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                FoundationShell(theme, onLibraryExit = { departures.incrementAndGet() }) {
                    homes.incrementAndGet()
                    false
                }
            }
        }
        await("the shell's Library is shown") { drawn(SEARCH) }
    }

    private fun widthDp(): Float {
        var density = 1f
        ui.activityRule.scenario.onActivity { density = it.resources.displayMetrics.density }
        return ui.onMainRoot().fetchSemanticsNode().size.width / density
    }

    private fun fontScale(): Float {
        var scale = 1f
        ui.activityRule.scenario.onActivity { scale = it.resources.configuration.fontScale }
        return scale
    }

    /** P360: a phone held upright at ordinary text size. */
    fun assertCompact() {
        val (width, scale) = widthDp() to fontScale()
        assertTrue("prerequisite: a compact (< 600 dp) shell at ordinary text size; $width dp, font $scale",
            width < COMPACT_DP && scale < LARGE_TEXT)
    }

    /** W960: a wide shell whose workspace is well over 600 dp after its margins. */
    fun assertWide() {
        val (width, scale) = widthDp() to fontScale()
        assertTrue("prerequisite: a wide (>= $WIDE_DP dp) shell at ordinary text size; $width dp, font $scale",
            width >= WIDE_DP && scale < LARGE_TEXT)
    }

    /** F2: a compact shell with twice-size text. */
    fun assertTwiceSize() {
        val (width, scale) = widthDp() to fontScale()
        assertTrue("prerequisite: a compact (< 600 dp) shell with twice-size text; $width dp, font $scale",
            width < COMPACT_DP && scale >= TWICE)
    }

    /** Waits on the test thread for [condition]; running out of time fails by [what], never as a bare timeout. */
    fun await(what: String, condition: () -> Boolean) =
        assertTrue("prerequisite: $what within $WAIT_MS ms", met(condition))

    private fun met(condition: () -> Boolean) = try {
        ui.waitUntil(WAIT_MS) { condition() }
        true
    } catch (_: ComposeTimeoutException) { false }

    fun drawn(text: String) = ui.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    fun tab(label: String) =
        ui.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
    fun button(label: String) =
        ui.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

    /** Opens the Manual by its header tab; the tab not opening it is a named failure, not a prerequisite. */
    fun openManual() {
        tab(MANUAL).performClick()
        assertTrue("the Manual tab opens the Manual", met { drawn(MANUAL_TITLE) })
    }

    fun back() {
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
    }

    /** The scroller the Manual is read in: the shell's own, holding the Manual's title. */
    private val scrollerMatcher = hasScrollAction() and hasAnyDescendant(hasText(MANUAL_TITLE))
    fun scroller(): SemanticsNode? = ui.onAllNodes(scrollerMatcher).fetchSemanticsNodes().singleOrNull()
    fun scrolled(): Float = scroller()?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.value() ?: 0f

    /** Every text the Manual's scroller holds, top to bottom (one column: the compact Manual pane). */
    fun reading(): List<String> = ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) and
        hasAnyAncestor(scrollerMatcher), useUnmergedTree = true).fetchSemanticsNodes()
        .sortedBy { it.positionInRoot.y }.map { text(it) }

    fun text(node: SemanticsNode) =
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }

    /** The paragraph right below [heading] in the Manual, after asserting the topic is there at all. */
    fun paragraphAfter(heading: String): String {
        val texts = reading()
        val at = texts.indexOf(heading)
        assertTrue("the '$heading' topic is in the Manual", at >= 0 && at + 1 < texts.size)
        return texts[at + 1]
    }

    fun textNode(text: String): SemanticsNode {
        val nodes = ui.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("one '$text' is shown", 1, nodes.size)
        return nodes.single()
    }

    /** Scrolls [text] into view through the shell's own scroller; it is on screen afterwards. */
    fun reach(text: String): SemanticsNode {
        ui.onNode(hasText(text), useUnmergedTree = true).performScrollTo()
        assertTrue("'${text.take(SHORT)}…' is reached on screen",
            ui.onNode(hasText(text), useUnmergedTree = true).isDisplayed())
        return textNode(text)
    }

    /** The text's actual layout, through its own GetTextLayoutResult semantics action. */
    fun layout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        var produced = false
        ui.runOnIdle {
            produced = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results) == true
        }
        assertTrue("the text's layout is available", produced && results.size == 1)
        return results.single()
    }

    /**
     * [node]'s whole text is laid out: no line ellipsized, none taller than its node allows, every line's actual
     * left and right extent inside the node's actual width (1 px rounding), and the node inside the screen's width.
     * The width a paragraph was allocated can exceed the node it is drawn in, so hasVisualOverflow is not this check
     * (baseline 166).
     */
    fun assertEntire(what: String, node: SemanticsNode): TextLayoutResult {
        val laid = layout(node)
        assertEquals("$what: every character is laid out", text(node), laid.layoutInput.text.text)
        val cutOff = laid.didOverflowHeight || (0 until laid.lineCount).any {
            laid.isLineEllipsized(it) || laid.getLineLeft(it) < -EDGE_PX ||
                laid.getLineRight(it) > node.size.width + EDGE_PX
        }
        assertFalse("$what is not cut off", cutOff)
        assertFalse("$what is not ellipsized", (0 until laid.lineCount).any { laid.isLineEllipsized(it) })
        val left = node.positionInRoot.x
        assertTrue("$what lies inside the screen's width",
            left >= 0f && left + node.size.width <= ui.onMainRoot().fetchSemanticsNode().size.width + EDGE_PX)
        return laid
    }

    /** A topic read whole: its heading, then exactly [body] below it, both reached on screen and laid out entire. */
    fun assertTopic(heading: String, body: String, vararg says: Pair<String, String>) {
        val shown = paragraphAfter(heading)
        says.forEach { (what, sentence) -> assertTrue(what, sentence in shown) }
        assertEquals("the text under '$heading' says exactly this", body, shown)
        assertEntire("'$heading'", reach(heading))
        assertEntire("the text under '$heading'", reach(body))
    }

    /**
     * Reads [text] from its first line to its last through the shell's own scroll: each end is scrolled to, then
     * lies inside the scroller's visible height (1 px rounding). A paragraph taller than the screen never has to fit
     * at once; partly on screen is not reached.
     */
    fun assertReadEndToEnd(what: String, text: String) {
        reach(text)
        val first = scrollTo(text, 0, top = true)
        assertTrue("the first line of $what is on screen (scroll accepted: $first)", onScreen(text, 0))
        val last = layout(textNode(text)).lineCount - 1
        val moved = scrollTo(text, last, top = false)
        assertTrue("the last line of $what is on screen (scroll accepted: $moved)", onScreen(text, last))
    }

    private fun lineSpan(text: String, line: Int): Pair<Float, Float> {
        val node = textNode(text)
        val laid = layout(node)
        val top = node.positionInRoot.y
        return top + laid.getLineTop(line) to top + laid.getLineBottom(line)
    }

    private fun viewport(): Pair<Float, Float> {
        val view = scroller()
        assertTrue("the Manual scrolls", view != null)
        val top = checkNotNull(view).positionInRoot.y
        return top to top + view.size.height
    }

    /** Scrolls the shell by the distance that puts [line]'s top (or bottom) at the scroller's top (or bottom). */
    private fun scrollTo(text: String, line: Int, top: Boolean): Boolean {
        val (lineTop, lineBottom) = lineSpan(text, line)
        val (viewTop, viewBottom) = viewport()
        val by = if (top) lineTop - viewTop else lineBottom - viewBottom
        var accepted = by == 0f
        if (!accepted) {
            ui.onNode(scrollerMatcher).performSemanticsAction(SemanticsActions.ScrollBy) { accepted = it(0f, by) }
            ui.waitForIdle()
        }
        return accepted
    }

    private fun onScreen(text: String, line: Int): Boolean {
        val (lineTop, lineBottom) = lineSpan(text, line)
        val (viewTop, viewBottom) = viewport()
        return lineTop >= viewTop - EDGE_PX && lineBottom <= viewBottom + EDGE_PX
    }

    fun assertNoHome(moment: String) = assertEquals("no Home settings $moment", 0, homes.get())

    companion object {
        const val SEARCH = "Search your games…"
        const val MANUAL = "Manual"
        const val MANUAL_TITLE = "Make yourself at home"
        const val SETTINGS_PANE = "Settings pane"
        const val SETTINGS_MESSAGE = "The Goldenage theme sets the colors, spacing and type on every screen."
        const val ANDROID_HOME = "Android Home settings"
        const val HOME_UNAVAILABLE = "Home settings are unavailable here. Use Android Settings to choose your home app."
        const val COMPACT_DP = 600f
        const val WIDE_DP = 700f
        const val LARGE_TEXT = 1.5f
        const val TWICE = 2f
        const val EDGE_PX = 1f
        const val SHORT = 24
        const val WAIT_MS = 10_000L
    }
}
