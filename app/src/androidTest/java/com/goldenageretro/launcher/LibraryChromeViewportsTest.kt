/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** ChromeViewports uses the real scrollers, including while the keyboard changes the height between frames. */
class LibraryChromeViewportsTest {
    @get:Rule val ui = createComposeRule()
    private var topProbes = 0
    private var footerProbes = 0

    @Test fun cappedTopAndRemainderMatchEveryFairSplitIncludingOddBudgets() {
        for (budget in 0..24) for (top in 0..30) for (footer in 0..30) {
            val available = minOf(top, chromeTopCap(budget, footer))
            val result = available to minOf(footer, budget - available)
            assertEquals("budget=$budget top=$top footer=$footer", chromeHeights(top, footer, budget), result)
        }
    }

    private class Slot(private val tall: Int, private val onProbe: () -> Unit) : MeasurePolicy {
        override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult =
            layout(constraints.maxWidth, minOf(constraints.maxHeight, tall)) {}

        override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurables: List<IntrinsicMeasurable>, width: Int): Int {
            onProbe()
            return tall
        }
    }

    @Composable
    private fun Viewport(height: Int, top: (@Composable () -> Unit)?, footer: (@Composable () -> Unit)?) {
        CompositionLocalProvider(
            LocalDensity provides Density(1f, 2f),
            LocalLayoutDirection provides LayoutDirection.Rtl,
        ) {
            Layout(content = {
                ChromeViewports(Modifier.testTag("viewport"), 3.dp, 31.dp, top,
                    body = { Box(Modifier.fillMaxSize().testTag("body")) }, footer = footer)
            }) { children, constraints ->
                val chrome = children.single().measure(Constraints(minWidth = 300, maxWidth = 300, maxHeight = height))
                layout(constraints.maxWidth, constraints.maxHeight) { chrome.place(0, 0) }
            }
        }
    }

    private fun checkAllocation(height: Int, top: Int?, footer: Int?) {
        val frame = ui.onNodeWithTag("viewport").fetchSemanticsNode()
        val body = ui.onNodeWithTag("body").fetchSemanticsNode()
        val above = if (top == null) 0 else 3
        val below = if (footer == null) 0 else 3
        val budget = (height - 31 - above - below).coerceAtLeast(0)
        val (first, last) = chromeHeights(top ?: 0, footer ?: 0, budget)
        val where = "height=$height top=$top footer=$footer"
        assertEquals(where, height, frame.size.height)
        assertEquals(where, above + first, (body.positionInRoot.y - frame.positionInRoot.y).toInt())
        assertEquals(where, height - first - last - above - below, body.size.height)
    }

    @Test fun resizedAndReplacedContentRebalancesWithoutProbingTheSearchTree() {
        val top = mutableStateOf<Int?>(87)
        val footer = mutableStateOf<Int?>(8)
        val height = mutableStateOf(138)
        ui.setContent {
            val a = top.value
            val b = footer.value
            Viewport(height.value,
                top = if (a == null) null else { { Layout({}, Modifier, Slot(a) { topProbes++ }) } },
                footer = if (b == null) null else { { Layout({}, Modifier, Slot(b) { footerProbes++ }) } })
        }
        fun step(h: Int, a: Int?, b: Int?) {
            ui.runOnIdle { height.value = h; top.value = a; footer.value = b }
            checkAllocation(h, a, b)
        }
        step(138, 87, 8)
        step(138, 87, 170)
        step(138, 25, 205)
        step(138, 87, 10)
        step(137, 87, 170)
        step(81, 87, 170)
        step(273, 87, 170)
        step(305, 87, 170)
        ui.runOnIdle { assertTrue(footerProbes > 0); footerProbes = 0 }
        step(127, null, 170)
        step(127, 170, null)
        step(127, null, null)
        ui.runOnIdle { assertEquals(0, topProbes); assertEquals(0, footerProbes) }
    }

    @Test fun unboundedHeightStillUsesBothNaturalSizesAndTheReservedBody() {
        ui.setContent {
            Viewport(Constraints.Infinity,
                top = { Layout({}, Modifier, Slot(94) { topProbes++ }) },
                footer = { Layout({}, Modifier, Slot(52) { footerProbes++ }) })
        }
        checkAllocation(183, 94, 52)
        ui.runOnIdle { assertTrue(topProbes > 0); assertTrue(footerProbes > 0) }
    }

    @Test fun largerRtlTextKeepsTheWholeActionReachableWhenTheFooterGrows() {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val expanded = mutableStateOf(false)
        var taps = 0
        ui.setContent {
            Viewport(344, top = {
                PlatformButton(theme, stringResource(R.string.browser_all_platforms) to null) {}
            }, footer = {
                Column(Modifier.testTag("footer")) {
                    if (expanded.value) Action(stringResource(R.string.browser_add_folders), theme) {}
                    Action(stringResource(R.string.batch_done), theme, Modifier.testTag("done")) { taps++ }
                }
            })
        }
        val before = ui.onNodeWithTag("footer").fetchSemanticsNode().size.height
        ui.runOnIdle { expanded.value = true }
        val footer = ui.onNodeWithTag("footer").fetchSemanticsNode()
        val done = ui.onNodeWithTag("done").assertIsDisplayed().fetchSemanticsNode()
        val frame = ui.onNodeWithTag("viewport").fetchSemanticsNode()
        assertTrue(footer.size.height > before)
        assertTrue(done.positionInRoot.y + done.size.height <= frame.positionInRoot.y + frame.size.height + 1f)
        assertTrue(done.boundsInRoot.height >= done.size.height - 1f)
        ui.onNodeWithTag("done").performClick()
        ui.runOnIdle { assertEquals(1, taps) }
    }
}
