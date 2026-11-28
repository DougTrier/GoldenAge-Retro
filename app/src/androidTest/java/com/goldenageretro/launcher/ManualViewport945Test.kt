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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Bounded layout and ancestor visibility, independent of keyboard timing or personal device settings. */
@RunWith(AndroidJUnit4::class)
class ManualViewport945Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val manual = ManualSearchHarness(ui)

    @After fun dispose() = manual.dispose()

    private fun frame(tight: Boolean) {
        val action = theme.metric(MetricRole.ACTION).dp
        val header = action * 2
        val gap = theme.metric(MetricRole.GAP).dp
        val height = if (tight) header + gap / 2 else header + gap + action * 2
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Box(Modifier.requiredSize(320.dp, height)) {
                    ManualViewport945(theme, "fixture", Unit, header = {
                        Box(Modifier.fillMaxWidth().height(header).testTag("navigation")) {
                            Action("Navigation", theme) {}
                        }
                    }) {
                        Box(Modifier.fillMaxSize().testTag("reader")) { Copy("Reading", theme) }
                    }
                }
            }
        }
        ui.waitForIdle()
    }

    @Test fun tightHeightKeepsTheWholeNavigationAndReaderRevealable() {
        frame(tight = true)
        val navigation = ui.onNodeWithTag("navigation").fetchSemanticsNode()
        val viewport = checkNotNull(manual.viewportOf(navigation))
        assertTrue("navigation is not squeezed below its whole natural height",
            viewport.size.height >= navigation.size.height)
        manual.assertInView(manual.reveal(navigation), "whole navigation")
        val reader = ui.onNodeWithTag("reader").fetchSemanticsNode()
        assertTrue("the reader has positive height", reader.size.height > 0)
        manual.assertInView(manual.reveal(reader), "whole reader")
    }

    @Test fun ordinaryHeightKeepsTheHeaderAtItsNaturalHeight() {
        frame(tight = false)
        val navigation = ui.onNodeWithTag("navigation").fetchSemanticsNode()
        val viewport = checkNotNull(manual.viewportOf(navigation))
        assertEquals("a fitting header retains its natural height", navigation.size.height, viewport.size.height)
        manual.assertInView(navigation, "fitting navigation")
        manual.assertInView(ui.onNodeWithTag("reader").fetchSemanticsNode(), "fitting reader")
    }

    @Test fun anOuterClippedTargetIsRefusedUntilAllScrollOwnersRevealIt() {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Box(Modifier.fillMaxSize()) {
                    Column(Modifier.width(320.dp).height(80.dp).verticalScroll(rememberScrollState())) {
                        Spacer(Modifier.height(80.dp))
                        Column(Modifier.height(80.dp).verticalScroll(rememberScrollState())) {
                            Box(Modifier.testTag("target")) { Copy("Ancestor target", theme) }
                        }
                    }
                }
            }
        }
        ui.waitForIdle()
        val target = ui.onNodeWithTag("target").fetchSemanticsNode()
        assertThrows("a nearest-reader-only check must reject an outer-clipped target", AssertionError::class.java) {
            manual.assertInView(target, "outer-clipped target")
        }
        manual.assertInView(manual.reveal(target), "revealed through all ancestors")
    }
}
