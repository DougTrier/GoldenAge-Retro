/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Operator-only compact-window regression, INV-495/571. Uses only the disposable proof app's stores and a three-title
 * transcript seam; never opens the microphone, sends a network request, chooses a game or changes device settings.
 * Touch opens the page; actual D-pad events must reveal and activate the previously undrawn action. Width, height and
 * text scale are constrained inside this composition, never Android display settings. Normal Voice use is not retested.
 */
@RunWith(AndroidJUnit4::class)
class CompactVoice736Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val context = instrument.targetContext

    @Before fun admitCompact736Operator() {
        check(context.packageName.endsWith(".proof"))
        check(InstrumentationRegistry.getArguments().getString("compact736-mode") == "operator")
    }

    @Test fun compact736Width320Text100() = compact736Scene(320, 1f)
    @Test fun compact736Width320Text130() = compact736Scene(320, 1.3f)
    @Test fun compact736Width320Text200() = compact736Scene(320, 2f)
    @Test fun compact736Width411Text100() = compact736Scene(411, 1f)
    @Test fun compact736Width411Text130() = compact736Scene(411, 1.3f)
    @Test fun compact736Width411Text200() = compact736Scene(411, 2f)

    @Test fun compact737Settings320Text100() = compact736Scene(320, 1f, true)
    @Test fun compact737Settings320Text130() = compact736Scene(320, 1.3f, true)
    @Test fun compact737Settings320Text200() = compact736Scene(320, 2f, true)
    @Test fun compact737Settings411Text100() = compact736Scene(411, 1f, true)
    @Test fun compact737Settings411Text130() = compact736Scene(411, 1.3f, true)
    @Test fun compact737Settings411Text200() = compact736Scene(411, 2f, true)

    @Test fun compact738Scraper320Text100() = compact736Scene(320, 1f, true, true)
    @Test fun compact738Scraper320Text130() = compact736Scene(320, 1.3f, true, true)
    @Test fun compact738Scraper320Text200() = compact736Scene(320, 2f, true, true)
    @Test fun compact738Scraper411Text100() = compact736Scene(411, 1f, true, true)
    @Test fun compact738Scraper411Text130() = compact736Scene(411, 1.3f, true, true)
    @Test fun compact738Scraper411Text200() = compact736Scene(411, 2f, true, true)

    private fun compact736Scene(width: Int, scale: Float, verifySettings: Boolean = false, verifyScraper: Boolean = false) {
        val games = listOf("Cloud Harbor Dash", "Sunset Karts", "Deep Orbit").mapIndexed { index, title ->
            SearchGame("compact736-title-" + index, title, "super-nintendo", emptySet(), false)
        }
        var launches = 0
        ui.activityRule.scenario.onActivity { it.setContent { } }
        ui.waitForIdle()
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val density = LocalDensity.current
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.width(width.dp).heightIn(max = 340.dp).fillMaxHeight().testTag("compact736-viewport")) {
                        CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                            FoundationShell(ThemeResolver.bundled().resolve(emptyMap()).theme,
                                voiceHooks = VoiceShellHooks({ null }, { SearchLibraryRead.Ready(games) },
                                    { _, _ -> launches++ }, restoreQuery = "racing games")) { false }
                        }
                    }
                }
            }
        }
        ui.waitUntil(5_000) { ui.activity.hasWindowFocus() }
        val settings = context.getString(R.string.settings)
        ui.onNode(hasText(settings) and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        compact882DeviceCategory()
        ui.waitUntil(5_000) {
            ui.onAllNodes(hasText(context.getString(R.string.tile_voice_line)) and hasClickAction())
                .fetchSemanticsNodes().size == 1
        }
        ui.onNode(hasText(context.getString(R.string.tile_voice_line)) and hasClickAction()).performScrollTo().performClick()
        val wanted = hasText(context.getString(R.string.voice_look_up_details)) and hasClickAction()
        ui.waitUntil(5_000) { ui.onAllNodes(wanted).fetchSemanticsNodes().size == 1 }
        assertFalse(ui.onAllNodes(hasText(context.getString(R.string.voice_let_go))).fetchSemanticsNodes().isNotEmpty())
        val prior = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
        instrument.setInTouchMode(false)
        try {
            val visited = mutableSetOf<Pair<Int, Int>>()
            var reached = false
            repeat(60) {
                if (!reached) {
                    val target = ui.onNode(wanted).fetchSemanticsNode()
                    val focused = ui.onAllNodes(isFocused()).fetchSemanticsNodes().singleOrNull()
                    if (focused?.id == target.id) reached = true
                    else {
                        val origin = focused?.let { compact736FullRectangle(it) }
                        val goal = compact736FullRectangle(target)
                        val vertical = if (origin == null || goal.center.y >= origin.center.y)
                            KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
                        val horizontal = if (origin == null || goal.center.x >= origin.center.x)
                            KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                        val directions = listOf(vertical, horizontal, KeyEvent.KEYCODE_DPAD_DOWN,
                            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT).distinct()
                        val next = directions.firstOrNull { (focused?.id ?: -1) to it !in visited }
                        check(next != null) { "Compact Voice focus traversal exhausted its edges" }
                        visited += (focused?.id ?: -1) to next
                        compact736Press(next)
                    }
                }
            }
            assertTrue("Real D-pad reaches Look up details", reached)
            ui.onNode(wanted).assertIsDisplayed()
            val target = ui.onNode(wanted).fetchSemanticsNode()
            val whole = compact736FullRectangle(target)
            val drawn = target.boundsInRoot
            assertTrue("Focused action has positive drawn bounds", drawn.width > 0 && drawn.height > 0)
            assertTrue("Focused action is wholly drawn: " + drawn + " / " + whole,
                drawn.left <= whole.left + 1 && drawn.top <= whole.top + 1 &&
                    drawn.right >= whole.right - 1 && drawn.bottom >= whole.bottom - 1)
            val viewport = ui.onNodeWithTag("compact736-viewport").fetchSemanticsNode().boundsInRoot
            assertTrue("Action is inside the compact viewport", viewport.contains(whole.center))
            android.util.Log.i("CompactVoice736", "width=" + width + " scale=" + scale +
                " viewport=" + viewport + " action=" + whole + " drawn=" + drawn)
            compact736Press(KeyEvent.KEYCODE_DPAD_CENTER)
            ui.waitUntil(5_000) {
                ui.onAllNodes(hasText(context.getString(R.string.scraper_tile_line))).fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue("Voice action opens ordinary Settings", ui.onAllNodes(wanted).fetchSemanticsNodes().isEmpty())
            if (verifySettings) {
                val artwork = hasText(context.getString(R.string.scraper_tile_line)) and hasClickAction()
                // Same first-entry preparation as GenreLookUpDetailsRouteTest: a changed page with no focus gets
                // one real Down. An existing focus is left untouched; the product must choose Artwork itself.
                if (ui.onAllNodes(isFocused()).fetchSemanticsNodes().isEmpty()) {
                    compact736Press(KeyEvent.KEYCODE_DPAD_DOWN)
                }
                ui.waitUntil(5_000) { ui.onAllNodes(artwork and isFocused()).fetchSemanticsNodes().size == 1 }
                compact737Whole(ui.onNode(artwork).fetchSemanticsNode(), "Artwork tile")
                compact737Whole(ui.onNodeWithText(context.getString(R.string.scraper_tile_line),
                    useUnmergedTree = true).fetchSemanticsNode(), "Artwork description")
                assertTrue("Artwork is focused without opening its page", ui.onAllNodes(
                    hasText(context.getString(R.string.scraper_details))).fetchSemanticsNodes().isEmpty())
                if (verifyScraper) {
                    compact736Press(KeyEvent.KEYCODE_DPAD_CENTER)
                    ui.waitUntil(20_000) {
                        ui.onAllNodes(hasTestTag(SOURCE_GENRES_ENABLE) and hasClickAction()).fetchSemanticsNodes().size == 1
                    }
                    val compact738Source = hasTestTag(SOURCE_GENRES_ENABLE) and hasClickAction()
                    compact738Reach(compact738Source)
                    compact737Whole(ui.onNode(compact738Source).fetchSemanticsNode(), "compact738SourceVisible")
                    val compact738Reading = hasText(context.getString(R.string.scraper_details_empty)) and isFocusable()
                    compact738Reach(compact738Reading)
                    compact737Whole(ui.onNode(compact738Reading).fetchSemanticsNode(), "compact738ReadingVisible")
                    compact737Whole(ui.onNodeWithText(context.getString(R.string.scraper_details_empty),
                        useUnmergedTree = true).fetchSemanticsNode(), "compact738TextVisible")
                    compact738Reach(compact738Source)
                    compact737Whole(ui.onNode(compact738Source).fetchSemanticsNode(), "compact738SourceReturnVisible")
                    assertTrue("compact738SourceStillOff", ui.onAllNodes(
                        hasTestTag(SOURCE_GENRES_ENABLE) and hasClickAction()).fetchSemanticsNodes().size == 1)
                }
            }
            assertEquals("No game dispatched", 0, launches)
        } finally {
            instrument.setInTouchMode(prior)
        }
    }

    private fun compact882DeviceCategory() {
        val voice = hasText(context.getString(R.string.tile_voice_line)) and hasClickAction()
        if (ui.onAllNodes(voice).fetchSemanticsNodes().isNotEmpty()) return
        val label = context.getString(R.string.look872_dropdown, context.getString(R.string.settings882_library))
        val anchor = ui.onNode(hasText(label) and hasClickAction())
        val scrolling = generateSequence(anchor.fetchSemanticsNode().parent) { it.parent }
            .any { it.config.contains(SemanticsActions.ScrollBy) }
        if (scrolling) anchor.performScrollTo()
        awaitCategoryHost882()
        anchor.assertIsDisplayed().performClick()
        awaitCategoryDialog882()
        ui.onNode(hasText(context.getString(R.string.settings882_device)) and hasClickAction())
            .performScrollTo().performClick()
        awaitCategoryHost882()
    }

    private fun awaitCategoryDialog882() {
        ui.waitUntil(5_000) { ui.runOnIdle { WindowInspector.getGlobalWindowViews().any {
            it.hasWindowFocus() &&
                (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION
        } } }
    }

    private fun awaitCategoryHost882() {
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
    }

    private fun compact738Reach(target: SemanticsMatcher) {
        val visited = mutableSetOf<Pair<Int, Int>>()
        repeat(60) {
            val goalNode = ui.onNode(target).fetchSemanticsNode()
            val from = ui.onAllNodes(isFocused()).fetchSemanticsNodes().singleOrNull()
            if (from?.id == goalNode.id) return
            val origin = from?.let { compact736FullRectangle(it) }
            val goal = compact736FullRectangle(goalNode)
            val vertical = if (origin == null || goal.center.y >= origin.center.y)
                KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
            val horizontal = if (origin == null || goal.center.x >= origin.center.x)
                KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
            val next = listOf(vertical, horizontal, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT).distinct()
                .firstOrNull { (from?.id ?: -1) to it !in visited }
            check(next != null) { "compact738TraversalExhausted" }
            visited += (from?.id ?: -1) to next
            compact736Press(next)
        }
        assertTrue("compact738TargetReached", ui.onAllNodes(target and isFocused()).fetchSemanticsNodes().size == 1)
    }

    private fun compact737Whole(node: SemanticsNode, label: String) {
        val whole = compact736FullRectangle(node)
        val drawn = node.boundsInRoot
        val viewport = ui.onNodeWithTag("compact736-viewport").fetchSemanticsNode().boundsInRoot
        assertTrue(label + " has a whole visible target: " + whole + " / " + drawn + " within " + viewport,
            whole.width > 0 && whole.height > 0 && drawn.left <= whole.left + 1 && drawn.top <= whole.top + 1 &&
                drawn.right >= whole.right - 1 && drawn.bottom >= whole.bottom - 1 &&
                whole.left >= viewport.left - 1 && whole.top >= viewport.top - 1 &&
                whole.right <= viewport.right + 1 && whole.bottom <= viewport.bottom + 1)
    }

    private fun compact736FullRectangle(node: SemanticsNode) = Rect(node.positionInRoot.x, node.positionInRoot.y,
        node.positionInRoot.x + node.size.width, node.positionInRoot.y + node.size.height)

    private fun compact736Press(code: Int) {
        val down = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            instrument.sendKeySync(KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_DPAD))
        }
        instrument.waitForIdleSync()
        ui.waitForIdle()
    }
}
