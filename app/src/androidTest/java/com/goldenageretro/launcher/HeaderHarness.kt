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
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * The actual app header on the actual shell (baseline 172): `FoundationShell` with the shipped bundled theme, its five
 * header tabs and pages, and two of its own callbacks counted, never carried out (Android Home settings, answering
 * "unavailable", and each departure from Library). Labels are measured through each tab label's own laid-out lines
 * (glyph extents against the label node's actual width, ellipsis, height), and each tab's whole activation node
 * against the screen, never an allocated paragraph width or partial visibility. Expected labels, pages and order are
 * written out here. Each case states its profile as a named prerequisite.
 */
internal class HeaderHarness(private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>) {
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    val homes = AtomicInteger()
    val departures = AtomicInteger()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var priorTouchMode: Boolean? = null

    /** The geometry and text-size profiles cases are planned for. */
    enum class Profile { P360, W960, F2_360, F2_320 }

    /** The Manual's place for these tests only (baseline 178C1), as LocalNavigationShellTest gives its routes. */
    private val manualSlots = ManualSearchHarness(ui)

    fun show() {
        // From the topic list every time: the Manual tab opens at its remembered place, and another test (or the person)
        // left one, so "the Manual tab opens its page" waited for topics that were not shown (QA-01.08, 2026-11-06).
        val slot = ManualSearchHarness.workspace("header-harness")
        manualSlots.remember(ManualPlace(), slot)
        val keeper = manualSlots.keeper(slot)
        ui.activityRule.scenario.onActivity {
            it.setContent {
                CompositionLocalProvider(LocalManualPlaceKeeper provides keeper) {
                    FoundationShell(theme, onLibraryExit = { departures.incrementAndGet() }) {
                        homes.incrementAndGet()
                        false
                    }
                }
            }
        }
        await("the shell's Library is shown") { drawn(SEARCH) }
    }

    fun assertProfile(profile: Profile) {
        var density = 1f
        var scale = 1f
        ui.activityRule.scenario.onActivity {
            density = it.resources.displayMetrics.density
            scale = it.resources.configuration.fontScale
        }
        val width = rootWidthPx() / density
        val met = when (profile) {
            Profile.P360 -> width in NARROWEST_DP..COMPACT_DP && scale < LARGE
            Profile.W960 -> width >= WIDE_DP && scale < LARGE
            Profile.F2_360 -> width in NARROWEST_DP..PHONE_DP && scale >= TWICE
            Profile.F2_320 -> width < NARROWEST_DP && scale >= TWICE
        }
        assertTrue("prerequisite: profile $profile; measured $width dp, font $scale", met)
    }

    fun await(what: String, condition: () -> Boolean) {
        val met = try {
            ui.waitUntil(WAIT_MS) { condition() }
            true
        } catch (_: ComposeTimeoutException) { false }
        assertTrue("prerequisite: $what within $WAIT_MS ms", met)
    }

    private fun windowFocused(): Boolean = ui.runOnUiThread { ui.activity.hasWindowFocus() }
    private fun inTouchMode(): Boolean = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }

    /**
     * Takes the shell's window out of touch mode (baseline 173), the project's proven route (FoundationTest,
     * GameCardTest): with the window focused, leave touch mode and send one real Android D-pad key, so tabs become
     * keyboard-focusable. It only moves focus; that it opened nothing is asserted by each case. [restoreTouchMode]
     * puts the window back.
     */
    fun keyboardMode() {
        await("the activity's window has focus") { windowFocused() }
        priorTouchMode = inTouchMode()
        instrumentation.setInTouchMode(false)
        instrumentation.waitForIdleSync()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        instrumentation.waitForIdleSync()
        ui.waitForIdle()
        assertFalse("prerequisite: the window has left touch mode", inTouchMode())
    }

    fun restoreTouchMode() = priorTouchMode?.let {
        instrumentation.setInTouchMode(it)
        instrumentation.waitForIdleSync()
    }

    /** One real page-entry movement lets the page's documented primary-focus steering run before a tab request. */
    fun enterPageByKeyboard() {
        await("the current page's native window has focus") { windowFocused() }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        instrumentation.waitForIdleSync()
        ui.waitForIdle()
    }

    /** Gives [label]'s tab keyboard focus and proves it has it, and that the window still has focus. */
    fun focus(label: String) {
        tab(label).performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()
        val focused = tab(label).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Focused)
        assertTrue("prerequisite: the $label tab has keyboard focus", focused == true)
        assertTrue("prerequisite: the activity's window still has focus", windowFocused())
    }

    fun drawn(text: String) = ui.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun isTab(label: String) =
        hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    fun tab(label: String) = ui.onNode(isTab(label))
    fun button(label: String) =
        ui.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))

    /** Presses [label]'s tab and waits for the page it opens to show [shows]; a tab not opening it fails by name. */
    fun open(label: String, shows: (HeaderHarness) -> Boolean) {
        tab(label).performClick()
        val opened = try {
            ui.waitUntil(WAIT_MS) { shows(this) }
            true
        } catch (_: ComposeTimeoutException) { false }
        assertTrue("the $label tab opens its page", opened)
    }

    private fun rootWidthPx() = ui.onMainRoot().fetchSemanticsNode().size.width
    private fun rootHeightPx() = ui.onMainRoot().fetchSemanticsNode().size.height

    /** The tab's own label text node, inside the tab. */
    private fun labelNode(label: String): SemanticsNode {
        val tabRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
        val nodes = ui.onAllNodes(hasText(label) and hasAnyAncestor(tabRole), useUnmergedTree = true)
            .fetchSemanticsNodes()
        assertEquals("the $label tab has one label", 1, nodes.size)
        return nodes.single()
    }

    fun layout(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        var produced = false
        ui.runOnIdle {
            produced = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results) == true
        }
        assertTrue("the label's layout is available", produced && results.size == 1)
        return results.single()
    }

    /** [label] is read whole: every glyph line within its node's actual width, nothing ellipsized or cut in height. */
    fun assertLabelWhole(label: String): TextLayoutResult {
        val node = labelNode(label)
        val laid = layout(node)
        assertEquals("the $label tab's label is exactly '$label'", label, laid.layoutInput.text.text)
        val cut = laid.didOverflowHeight || (0 until laid.lineCount).any {
            laid.isLineEllipsized(it) || laid.getLineLeft(it) < -EDGE_PX ||
                laid.getLineRight(it) > node.size.width + EDGE_PX
        }
        assertFalse("the $label tab's label is not cut off", cut)
        return laid
    }

    /** [label]'s whole activation node lies on screen and is at least the theme's compact height. */
    fun assertActivationOnScreen(label: String) = assertActivationOnScreen(label, tab(label).fetchSemanticsNode())

    /** The same whole-target/minimum-height requirement for a fixed button; it needs no scroll ancestor. */
    fun assertButtonOnScreen(label: String) = assertActivationOnScreen(label, button(label).fetchSemanticsNode())

    private fun assertActivationOnScreen(label: String, node: SemanticsNode) {
        val at = node.positionInRoot
        assertTrue("the $label control's whole activation area is on screen",
            at.x >= 0f && at.y >= 0f && at.x + node.size.width <= rootWidthPx() + EDGE_PX &&
                at.y + node.size.height <= rootHeightPx() + EDGE_PX)
        val compact = theme.metric(MetricRole.COMPACT) * ui.density.density
        assertTrue("the $label control is at least the compact height", node.size.height >= compact - EDGE_PX)
    }

    /** Every tab's label whole and activation area on screen. */
    fun assertEveryTabReachable() = TABS.forEach {
        assertLabelWhole(it)
        assertActivationOnScreen(it)
    }

    /** The tabs in reading order: top to bottom, then left to right. */
    fun tabOrder(): List<String> = TABS.map { it to tab(it).fetchSemanticsNode().positionInRoot }
        .sortedWith(compareBy({ it.second.y }, { it.second.x })).map { it.first }

    fun tabTop(label: String) = tab(label).fetchSemanticsNode().positionInRoot.y

    fun isCurrent(label: String) = assertLabelWhole(label).layoutInput.style.fontWeight == FontWeight(CURRENT_WEIGHT)

    /** The Manual page's own scroller, by the title it holds. */
    private val manual = hasScrollAction() and hasAnyDescendant(hasText(MANUAL_TITLE))

    fun manualScroller(): SemanticsNode = ui.onNode(manual).fetchSemanticsNode()

    /**
     * Scrolls the Manual by [END] at a time until its end, at most [END_STEPS] times: since baseline 618 its 46 topics at
     * font 2.0 on a 320 dp screen are longer than one step (nightly 10-14 reproduction, API 30).
     */
    fun scrollManualToEnd(): Pair<Float, Float> {
        var range: Pair<Float, Float>? = null
        repeat(END_STEPS) {
            var accepted = false
            ui.onNode(manual).performSemanticsAction(SemanticsActions.ScrollBy) { accepted = it(0f, END) }
            ui.waitForIdle()
            assertTrue("prerequisite: the Manual accepts the scroll", accepted)
            val axis = manualScroller().config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
            assertTrue("prerequisite: the Manual has a scroll range", axis != null)
            val now = checkNotNull(axis).value() to axis.maxValue()
            range = now
            if (now.first == now.second) return now
        }
        return checkNotNull(range)
    }

    fun back() {
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
    }

    fun assertNoDispatch(moment: String) {
        assertEquals("no Home settings $moment", 0, homes.get())
    }

    companion object {
        const val BBS = "BBS"
        const val LIBRARY = "Library"
        const val APPS = "Apps"
        const val MANUAL = "Manual"
        const val SETTINGS = "Settings"
        val TABS = listOf(BBS, LIBRARY, APPS, MANUAL, SETTINGS)
        const val SEARCH = "Search your games…"
        const val APPS_TITLE = "Your apps"
        const val MANUAL_TITLE = "Make yourself at home"
        // Settings882 opens the Library group; this overview-only caption vanishes inside Game folders.
        const val SETTINGS_TILE_LINE = "Choose your game folders and scan for games"
        const val BBS_OFF = "BBS: OFF"
        const val BBS_ON = "BBS: ON"
        const val SETTINGS_PANE = "Settings pane"
        const val SETTINGS_MESSAGE = "The Goldenage theme sets the colors, spacing and type on every screen."
        const val FOLDERS = "Game folders"
        const val CURRENT_WEIGHT = 600
        const val NARROWEST_DP = 340f
        const val PHONE_DP = 400f
        const val COMPACT_DP = 600f
        const val WIDE_DP = 700f
        const val LARGE = 1.5f
        const val TWICE = 2f
        const val EDGE_PX = 1f
        const val END = 100_000f
        const val END_STEPS = 8
        const val WAIT_MS = 10_000L
    }
}
