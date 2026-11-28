/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.goldenageretro.launcher.ManualSearchHarness.Companion.EDGE_PX
import org.junit.Assert.assertTrue

/**
 * Whether a top-of-viewport expectation can be met at all (baseline 180; Sol's finding at 360×800: the result list's
 * remembered row lies below the page's last scroll position, so the product rightly clamps). A case first proves its
 * profile, then, before any "at the top" predicate, that the target's desired scroll position (where its title would
 * meet the viewport's top) is within the page's actual range; an inadmissible geometry is a failed prerequisite,
 * never a pass, and never fixed by padding the page.
 */
internal class ManualFeasibility(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val manual: ManualSearchHarness,
) {
    /** The display heights cases are planned for, each 360 dp wide at normal text. */
    enum class Height(val low: Float, val high: Float) { P800(760f, 840f), P640(600f, 680f) }

    fun assertProfile(height: Height) {
        var width = 0f
        var tall = 0f
        var scale = 1f
        ui.activityRule.scenario.onActivity {
            val density = it.resources.displayMetrics.density
            scale = it.resources.configuration.fontScale
            // The runner's display profile includes system bars; root semantics is the usable content only.
            val display = it.windowManager.maximumWindowMetrics.bounds
            width = display.width() / density
            tall = display.height() / density
        }
        assertTrue("prerequisite: profile 360×${height.name.drop(1)} at normal text; measured $width×$tall dp, " +
            "font $scale", width in ManualSearchHarness.NARROWEST_DP..ManualSearchHarness.PHONE_DP &&
            tall in height.low..height.high && scale < LARGE)
    }

    /** The scroll position at which [text]'s label would meet its viewport's top, and the page's maximum, in px. */
    fun desiredAndMax(text: String): Pair<Float, Float> {
        val label = manual.label(text)
        val port = checkNotNull(manual.viewportOf(label)) { "prerequisite: '$text' is in the page's viewport" }
        val range = checkNotNull(port.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange))
        return range.value() + manual.top(label) - manual.top(port) to range.maxValue()
    }

    /** The prerequisite: [text] can reach the viewport's top at all on this display. */
    fun assertTopFeasible(text: String) {
        val (desired, max) = desiredAndMax(text)
        assertTrue("prerequisite: '$text' can reach the viewport's top here (desired $desired, max $max)",
            desired <= max + EDGE_PX)
    }

    private companion object {
        const val LARGE = 1.5f
    }
}
