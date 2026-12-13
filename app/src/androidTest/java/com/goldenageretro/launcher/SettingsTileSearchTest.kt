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
import androidx.activity.compose.setContent
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.NavigationKind
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.theme.ThemeResolver
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Settings page and local search name the same tiles (baseline 521, INV-435), on the real page: every setting the
 * catalog exposes is a tile the page shows, and a landing that only highlights a tile presses nothing.
 */
@RunWith(AndroidJUnit4::class)
class SettingsTileSearchTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    private fun shown(text: String) = ui.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun everySettingTheCatalogExposesIsATileOnTheSettingsPage() {
        // A review service is present, as in an app with a library, so Needs review and Ignored files are tiles too.
        ui.activityRule.scenario.onActivity {
            it.setContent {
                SettingsTiles(theme, { false }, null, load = { NeedsReviewService.Load.Unavailable }, accountLookup = false,
                    onSection = {})
            }
        }
        val exposed = LocalNavigationDestination.entries.filter {
            it.kind == NavigationKind.SETTING && it.exposedBy(LocalNavigationAvailability(true, true))
        }
        ui.waitUntil(5_000) { shown(context.getString(R.string.folders_tile)) }
        var current = SettingsCategory882.LIBRARY
        for (destination in exposed) {
            val category = SettingsTileKey.of(destination)!!.category882()
            if (category != current) {
                awaitCategoryHost882()
                ui.onNodeWithText(context.getString(R.string.look872_dropdown, context.getString(current.label)))
                    .performClick()
                awaitCategoryDialog882()
                ui.onAllNodesWithText(context.getString(category.label)).filter(hasClickAction()).onFirst()
                    .performScrollTo().performClick()
                awaitCategoryHost882()
                current = category
            }
            assertTrue("$destination's tile is on the Settings page", shown(context.getString(destination.label)))
        }
        // The guided device setup tile followed BIOS files and Share Goldenage. Updates is build-dependent.
        val searchable = SettingsTileKey.entries.filterNot { it == SettingsTileKey.UPDATES }
        assertEquals("every searchable tile has its own destination", searchable.size, exposed.size)
        assertEquals(searchable.map { checkNotNull(it.destination) }.toSet(), exposed.toSet())
        assertTrue(LocalNavigationDestination.DEVICE_SETUP_TILE in exposed)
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

    @Test fun findingAndroidHomeHighlightsItsTileAndPressesNothing() {
        val pressed = AtomicInteger()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                SettingsTiles(theme, { pressed.incrementAndGet(); true }, null,
                    highlight = SettingsTileKey.HOME.landingHighlight, accountLookup = false, onSection = { pressed.incrementAndGet() })
            }
        }
        ui.waitUntil(5_000) { shown(context.getString(R.string.tile_home)) }
        ui.mainClock.advanceTimeBy(1_000)
        ui.waitForIdle()
        assertEquals("finding Android Home never opens Android's Home settings or a section", 0, pressed.get())
    }

    @Test fun aLandingThatOnlyHighlightsATilePressesNothing() {
        val pressed = AtomicInteger()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                SettingsTiles(theme, { pressed.incrementAndGet(); true }, null,
                    highlight = SettingsTileKey.SCRAPER.landingHighlight, accountLookup = false, onSection = { pressed.incrementAndGet() })
            }
        }
        ui.waitUntil(5_000) { shown(context.getString(R.string.scraper_title)) }
        ui.mainClock.advanceTimeBy(1_000)
        ui.waitForIdle()
        assertEquals("finding Artwork never opens its page or Android's settings", 0, pressed.get())
    }
}
