/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the no-folder checklist with its actual package probe and strings. No game data or navigation. */
@RunWith(AndroidJUnit4::class)
class EmptyLibraryAccessibilityTest {
    @get:Rule val ui = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val steps = listOf(
        R.string.onboarding_step1_title, R.string.onboarding_step2_title, R.string.onboarding_step3_title,
    )
    private val actions = listOf(
        R.string.device_setup_title, R.string.browser_add_folders,
        R.string.onboarding_step2_action, R.string.onboarding_step3_action,
    )
    private val tapped = mutableListOf<Int>()
    private val pane = mutableStateOf(Pane(640, 480, 1f, LayoutDirection.Rtl))

    @Test fun shallowLandscapeShowsTheFolderActionBeforeScrolling() {
        // The library header, search and pinned controller hints have already taken their space.
        pane.value = Pane(640, 224, 1f, LayoutDirection.Ltr)
        mount()
        val label = context.getString(R.string.browser_add_folders)
        val button = ui.onNodeWithText(label).assertIsDisplayed()
        val node = button.fetchSemanticsNode()
        val message = ui.onNodeWithText(context.getString(R.string.browser_empty)).assertIsDisplayed()
            .fetchSemanticsNode()
        val detail = ui.onNodeWithText(context.getString(R.string.onboarding_step1_body)).fetchSemanticsNode()
        assertEquals(message.size.height.toFloat(), message.boundsInRoot.height, 0.5f)
        assertTrue(message.boundsInRoot.bottom <= node.boundsInRoot.top)
        assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, 0.5f)
        assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, 0.5f)
        assertTrue(node.boundsInRoot.bottom <= detail.positionInRoot.y)
        button.performTouchInput { click() }
        ui.runOnIdle { assertEquals(listOf(R.string.browser_add_folders), tapped) }
    }

    @Test fun fourByThreeMirrorsStepsThenStacksThemAtDoubleTextSize() {
        mount()
        val titles = stepPositions()
        assertTrue("RTL starts at the right", titles.zipWithNext().all { (a, b) -> a.x > b.x && a.y == b.y })
        ui.runOnIdle { pane.value = pane.value.copy(scale = 2f) }
        assertStacked()
        assertAllActions()
    }

    @Test fun aNarrowPhonePaneUsesItsOwnWidthInsideALargerDisplay() {
        pane.value = Pane(320, 500, 1f, LayoutDirection.Ltr)
        mount()
        assertStacked()
        assertAllActions()
    }

    @Test fun compactRtlKeepsTheBadgeAndButtonsWholeAtMaximumCaptionAndDoubleTextSize() {
        pane.value = Pane(256, 240, 2f, LayoutDirection.Rtl)
        mount(maximumCaption = true)
        assertStacked()
        assertAllActions()
    }

    private fun assertStacked() {
        assertTrue("Each step needs its own row", stepPositions().zipWithNext().all { (a, b) -> a.y < b.y })
    }

    private fun stepPositions() = steps.map { id ->
        ui.onNodeWithText(context.getString(id)).fetchSemanticsNode().positionInRoot
    }

    private fun assertAllActions() {
        val copy = listOf(
            R.string.onboarding_badge, R.string.onboarding_title, R.string.browser_empty,
            R.string.onboarding_step1_body, R.string.onboarding_step2_body, R.string.onboarding_step3_body,
        )
        for (id in copy + steps + actions) {
            val label = context.getString(id)
            val layout = ui.onNodeWithText(label, useUnmergedTree = true).assertWholeLabel(label)
            if (id == R.string.onboarding_badge) {
                // A smaller box around the very same rendered glyphs must fail on either axis.
                assertThrows(AssertionError::class.java) {
                    layout.copy(size = IntSize(1, layout.size.height)).checkLabelBounds(label)
                }
                assertThrows(AssertionError::class.java) {
                    layout.copy(size = IntSize(layout.size.width, 1)).checkLabelBounds(label)
                }
            }
        }
        for ((index, id) in actions.withIndex()) {
            val label = context.getString(id)
            val button = ui.onNodeWithText(label).performScrollTo().assertIsDisplayed()
            val node = button.fetchSemanticsNode()
            val facts = "$label node=${node.size} visible=${node.boundsInRoot}"
            assertEquals(facts, Role.Button, node.config[SemanticsProperties.Role])
            assertTrue(facts, node.size.height >= 48 && node.size.width >= 48)
            assertEquals(facts, node.size.width.toFloat(), node.boundsInRoot.width, 0.5f)
            assertEquals(facts, node.size.height.toFloat(), node.boundsInRoot.height, 0.5f)
            button.performTouchInput { click() }
            ui.runOnIdle { assertEquals(facts, actions.take(index + 1), tapped) }
        }
        ui.runOnIdle { assertEquals(actions, tapped) }
    }

    private fun mount(maximumCaption: Boolean = false) {
        val caption = MetricRole.CAPTION
        val overrides = if (maximumCaption) mapOf("metric.${caption.key}" to caption.permitted.endInclusive.toString())
            else emptyMap()
        val theme = ThemeResolver.bundled().resolve(overrides).theme
        if (maximumCaption) assertEquals(caption.permitted.endInclusive, theme.metric(caption), 0f)
        ui.setContent {
            val frame = pane.value
            CompositionLocalProvider(
                LocalDensity provides Density(1f, frame.scale),
                LocalLayoutDirection provides frame.direction,
            ) {
                Box(Modifier.requiredSize(frame.width.dp, frame.height.dp)) {
                    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        LibraryEmptyOnboarding(
                            theme = theme,
                            onOpenFolders = { tapped += R.string.browser_add_folders },
                            onOpenEmulators = { tapped += R.string.onboarding_step2_action },
                            onOpenSettings = { tapped += R.string.onboarding_step3_action },
                            onOpenDeviceSetup = { tapped += R.string.device_setup_title },
                        )
                    }
                }
            }
        }
    }

    private data class Pane(val width: Int, val height: Int, val scale: Float, val direction: LayoutDirection)
}

/** As in ManualHelpHarness, unused paragraph space beyond the last glyph is independent of drawn text. */
internal fun SemanticsNodeInteraction.assertWholeLabel(label: String): TextLayoutResult {
    val results = mutableListOf<TextLayoutResult>()
    performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(label, it(results)) }
    val layout = results.single()
    val node = fetchSemanticsNode()
    val facts = "$label node=${node.size} visible=${node.boundsInRoot} text=${layout.size} " +
        "paragraph=${layout.multiParagraph.width}x${layout.multiParagraph.height} " +
        "overflowWidth=${layout.didOverflowWidth} overflowHeight=${layout.didOverflowHeight}"
    if (layout.hasVisualOverflow) {
        val lines = (0 until layout.lineCount).joinToString { line ->
            "line $line x=${layout.getLineLeft(line)}..${layout.getLineRight(line)} " +
                "y=${layout.getLineTop(line)}..${layout.getLineBottom(line)}"
        }
        Log.i("AccessibilityBounds", "$facts $lines")
    }
    assertEquals(facts, label, layout.layoutInput.text.text)
    assertEquals(facts, node.size, layout.size)
    layout.checkLabelBounds(facts)
    return layout
}

private fun TextLayoutResult.checkLabelBounds(facts: String) {
    val text = layoutInput.text.text
    assertTrue("$facts no lines", lineCount > 0)
    assertFalse("$facts vertical overflow", didOverflowHeight)
    assertEquals("$facts incomplete text", text.length, getLineEnd(lineCount - 1, visibleEnd = false))
    for (line in 0 until lineCount) {
        assertFalse("$facts line $line ellipsized", isLineEllipsized(line))
        val left = getLineLeft(line)
        val right = getLineRight(line)
        val top = getLineTop(line)
        val bottom = getLineBottom(line)
        assertTrue("$facts line $line x=$left..$right", left >= 0f && right <= size.width)
        assertTrue("$facts line $line y=$top..$bottom", top >= 0f && bottom <= size.height)
    }
    for (offset in text.indices) {
        if (text[offset].isWhitespace() || text[offset].isLowSurrogate()) continue
        val box = getBoundingBox(offset)
        assertTrue("$facts glyph $offset $box", box.left >= 0f && box.top >= 0f &&
            box.right <= size.width && box.bottom <= size.height)
    }
}
