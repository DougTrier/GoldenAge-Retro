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
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.persistence.CoverStyle
import com.goldenageretro.persistence.CoverStyleFailure
import com.goldenageretro.persistence.CoverStyleStatus
import com.goldenageretro.persistence.CoverStyleView
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The real panel has a finite page viewport; no test-only scrolling parent hides clipping. */
@RunWith(AndroidJUnit4::class)
class CoverStyleLayout866Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test
    fun normalOdinPageShowsAndActivatesEveryStyleWithoutScrolling() {
        val chosen = mutableListOf<CoverStyle>()
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val view = CoverStyleView(CoverStyle.Flat, CoverStyle.Flat, CoverStyleStatus.Kept, null)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                    // 832x426 dp minus the ordinary shell header and page insets.
                    Box(Modifier.requiredSize(784.dp, 288.dp)) {
                        CoverStylePanel(theme, view, { chosen += it }, {}, {})
                    }
                }
            }
        }
        ui.waitForIdle()
        val styles = listOf(
            R.string.cover283_style_flat to CoverStyle.Flat,
            R.string.cover283_style_box3d to CoverStyle.Box3d,
            R.string.cover283_style_physical to CoverStyle.Physical
        )
        styles.forEach { (label, _) ->
            val name = ui.activity.getString(label)
            val node = ui.onNodeWithText(name).assertIsDisplayed()
            assertTrue("Whole minimum touch height", node.fetchSemanticsNode().boundsInRoot.height >= 48f)
        }
        styles.forEach { (label, _) ->
            ui.onNodeWithText(ui.activity.getString(label)).performTouchInput { click() }
        }
        ui.waitForIdle()
        assertEquals(styles.map { it.second }, chosen)
    }

    @Test
    fun normalPageKeepsPendingAndFailureRecoveryActionsWhole() {
        var view by mutableStateOf<CoverStyleView?>(
            CoverStyleView(CoverStyle.Box3d, CoverStyle.Flat, CoverStyleStatus.Pending, null)
        )
        var retries = 0
        var kept = 0
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                    Box(Modifier.requiredSize(784.dp, 288.dp)) {
                        CoverStylePanel(theme, view, {}, { retries++ }, { kept++ })
                    }
                }
            }
        }
        listOf(R.string.cover283_style_flat, R.string.cover283_style_box3d,
            R.string.cover283_style_physical).forEach { label ->
            ui.onNodeWithText(ui.activity.getString(label)).assertIsDisplayed()
        }
        ui.runOnIdle {
            view = CoverStyleView(
                CoverStyle.Physical, CoverStyle.Flat, CoverStyleStatus.Failed, CoverStyleFailure.Unavailable
            )
        }
        listOf(R.string.cover283_style_flat, R.string.cover283_style_box3d,
            R.string.cover283_style_physical).forEach { label ->
            ui.onNodeWithText(ui.activity.getString(label)).assertIsDisplayed()
        }
        val retry = ui.activity.getString(R.string.cover283_retry)
        val keep = ui.activity.getString(R.string.cover283_use_current,
            ui.activity.getString(R.string.cover283_style_flat))
        ui.onNodeWithText(retry).assertIsDisplayed().performTouchInput { click() }
        ui.onNodeWithText(keep).assertIsDisplayed().performTouchInput { click() }
        ui.runOnIdle {
            assertEquals(1, retries)
            assertEquals(1, kept)
            view = null
        }
        ui.onNodeWithText(retry).assertIsDisplayed().performTouchInput { click() }
        ui.onNodeWithText(ui.activity.getString(R.string.cover283_style_box3d)).assertDoesNotExist()
        ui.runOnIdle { assertEquals(2, retries) }
    }

    @Test
    fun actualPageViewportAtLargeTextScrollsToEveryWholeAction() {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val selected = mutableListOf<CoverStyle>()
        val view = CoverStyleView(CoverStyle.Flat, CoverStyle.Flat, CoverStyleStatus.Kept, null)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                    Box(Modifier.requiredSize(320.dp, 220.dp)) {
                        CoverStyleViewport(theme, view, { selected += it }, {}, {})
                    }
                }
            }
        }
        listOf(R.string.cover283_style_flat, R.string.cover283_style_box3d,
            R.string.cover283_style_physical).forEach { label ->
            val node = ui.onNodeWithText(ui.activity.getString(label)).performScrollTo().assertIsDisplayed()
            assertTrue("Whole minimum touch height", node.fetchSemanticsNode().boundsInRoot.height >= 48f)
            node.performTouchInput { click() }
        }
        ui.runOnIdle { assertEquals(listOf(CoverStyle.Flat, CoverStyle.Box3d, CoverStyle.Physical), selected) }
    }
}
