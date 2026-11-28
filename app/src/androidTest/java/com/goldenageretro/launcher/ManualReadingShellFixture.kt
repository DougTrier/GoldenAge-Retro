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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.rules.ActivityScenarioRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import kotlin.math.abs

/**
 * The actual app shell's Manual page across actual activity recreation (baseline 171): MainActivity's own content,
 * its header tab, its one Manual scroller and `ActivityScenario.recreate()`. Positions are read from the scroller's
 * own semantics range. Each case states its profile as a named prerequisite.
 *
 * Each case starts from the Manual's contents at its top (baseline 533): [openManual], every case's first step,
 * sets the Manual's own remembered place to the empty place through `ManualStartingPlace` before the tab is pressed,
 * so a place another case left in the shared store never decides where this case's Manual opens.
 */
internal class ManualReadingShellFixture(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
) {
    /** The scroll position and range of the Manual page, in pixels. */
    data class Range(val value: Float, val max: Float)

    private val scroller = hasScrollAction() and hasAnyDescendant(hasText(MANUAL_TITLE))

    fun await(what: String, condition: () -> Boolean) {
        val met = try {
            ui.waitUntil(WAIT_MS) { condition() }
            true
        } catch (_: ComposeTimeoutException) { false }
        assertTrue("prerequisite: $what within $WAIT_MS ms", met)
    }

    fun drawn(text: String) = ui.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    fun tab(label: String) =
        ui.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

    fun button(label: String) =
        ui.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

    fun openManual() {
        ManualStartingPlace.atTheContents()
        await("the shell is shown") { drawn(SEARCH) }
        tab(MANUAL).performClick()
        await("the Manual is shown") { drawn(MANUAL_TITLE) }
    }

    fun assertProfile(compact: Boolean = true, twiceSize: Boolean = false) {
        var density = 1f
        var scale = 1f
        ui.activityRule.scenario.onActivity {
            density = it.resources.displayMetrics.density
            scale = it.resources.configuration.fontScale
        }
        val width = ui.onMainRoot().fetchSemanticsNode().size.width / density
        assertTrue("prerequisite: a ${if (compact) "compact (< 600 dp)" else "wide"} shell; $width dp",
            (width < COMPACT_DP) == compact)
        assertTrue("prerequisite: ${if (twiceSize) "twice-size" else "ordinary"} text; font $scale",
            if (twiceSize) scale >= TWICE else scale < LARGE)
    }

    /**
     * The topic whose title is at or above the page's top now, in reading order: the reader's place as decision 23
     * (October 13, C1) defines it, the same place rather than the same pixel.
     */
    fun topicAtTop(): String {
        val top = ui.onNode(scroller).fetchSemanticsNode().positionInRoot.y
        var found = ManualSearchHarness.IDS.first()
        ManualSearchHarness.TITLES.forEachIndexed { index, title ->
            val node = ui.onAllNodes(hasText(title) and hasAnyAncestor(scroller), useUnmergedTree = true)
                .fetchSemanticsNodes().firstOrNull() ?: return@forEachIndexed
            if (node.positionInRoot.y <= top + EDGE_PX) found = ManualSearchHarness.IDS[index]
        }
        return found
    }

    /** Read existing layout positions without moving the reader or changing a test result. */
    fun printReadingGeometry(moment: String) {
        val message = runCatching {
            val viewport = ui.onNode(scroller).fetchSemanticsNode()
            val axis = viewport.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
            val titles = listOf("manual.third_party", "manual.random_game").joinToString("; ") { id ->
                val title = ManualSearchHarness.TITLES[ManualSearchHarness.IDS.indexOf(id)]
                val nodes = ui.onAllNodes(hasText(title) and hasAnyAncestor(scroller), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                val node = nodes.firstOrNull()
                val parent = node?.parent
                "$id count=${nodes.size} position=${node?.positionInRoot} size=${node?.size}" +
                    " semanticParentPosition=${parent?.positionInRoot} semanticParentSize=${parent?.size}"
            }
            "Manual rotation $moment viewportPosition=${viewport.positionInRoot} viewportSize=${viewport.size}" +
                " scroll=${axis?.value?.invoke()} max=${axis?.maxValue?.invoke()}; $titles"
        }.getOrElse { "Manual rotation $moment geometry unavailable: ${it.javaClass.simpleName}" }
        println(message)
    }

    /**
     * Decision 23, C1: the same topic at the top as [topic], and no more than one caption line ([LINE_DP]) from
     * [value]. A caption above the reader can change the page's length by a line, so the pixel is not the place.
     */
    fun assertSamePlace(message: String, topic: String, value: Float) {
        assertEquals("$message: the same topic at the top", topic, topicAtTop())
        val now = range().value
        // One caption line at the text size in use: its 15 sp text grows with the font scale.
        val slack = LINE_DP * ui.density.density * ui.density.fontScale.coerceAtLeast(1f)
        assertTrue("$message: within one caption line ($value then $now, $slack px allowed)", abs(now - value) <= slack)
    }

    fun range(): Range {
        val axis =
            ui.onNode(scroller).fetchSemanticsNode().config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertTrue("prerequisite: the Manual page has a scroll range", axis != null)
        return Range(checkNotNull(axis).value(), axis.maxValue())
    }

    /** The Manual page's own viewport height, in pixels. */
    fun viewportHeight(): Float = ui.onNode(scroller).fetchSemanticsNode().size.height.toFloat()

    /** Scrolls the Manual page by [by] pixels through its own scroll action, as the reader would. */
    fun scrollBy(by: Float) {
        var accepted = false
        ui.onNode(scroller).performSemanticsAction(SemanticsActions.ScrollBy) { accepted = it(0f, by) }
        ui.waitForIdle()
        assertTrue("prerequisite: the Manual page accepts the scroll", accepted)
    }

    /** Scrolls to [fraction] of the page's range and returns where it settled. */
    fun scrollTo(fraction: Float): Range {
        val range = range()
        assertTrue("prerequisite: the Manual page overflows, range ${range.max}", range.max > 0f)
        scrollBy(range.max * fraction - range.value)
        return range()
    }

    /** Recreates the actual activity and waits until the Manual is drawn again in the new instance. */
    fun recreate() {
        ui.activityRule.scenario.recreate()
        await("the recreated activity shows the Manual") { drawn(MANUAL_TITLE) }
        ui.waitForIdle()
    }

    companion object {
        const val MANUAL = "Manual"
        const val MANUAL_TITLE = "Make yourself at home"
        const val SEARCH = "Search your games…"
        const val SETTINGS_PANE = "Settings pane"
        const val SETTINGS_MESSAGE = "The Goldenage theme sets the colors, spacing and type on every screen."
        const val COMPACT_DP = 600f
        const val LARGE = 1.5f
        const val TWICE = 2f
        const val END = 100_000f
        /** One caption line at ordinary text, the one step C1 accepts. */
        const val LINE_DP = 48f
        const val EDGE_PX = 4f
        const val WAIT_MS = 10_000L
    }
}
