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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeResolver
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Manual page floor's lifetime (baselines 180C1 and 180C2; Sol's r0 review point 4). A host on the activity's
 * window gives the real ShellViewports a header far taller than its window and a header unit smaller than any floor,
 * so the page is held at exactly the floor it reports: the larger of the theme's action height and the tallest active
 * target. A target shrinking lowers it; a retired target no longer counts, and an empty page reports the theme's
 * minimum; a role changed at an unchanged size counts at once, proven to come from no new size callback; a page that
 * leaves reports the theme's minimum, so its next showing is never held at the old tallest; a theme change
 * recomputes the minimum.
 */
@RunWith(AndroidJUnit4::class)
class ManualFloorTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val bundled = ThemeResolver.bundled().resolve(emptyMap()).theme

    private data class Target(val role: String, val tall: Int)

    private var targets by mutableStateOf(listOf<Target>())
    private var shown by mutableStateOf(true)
    private var look by mutableStateOf<Theme>(bundled)

    /** Every real size callback any target's listener has received (Sol's 180C2 role-fixture feedback). */
    private val sizeEvents = AtomicInteger()

    /**
     * One target, measured by its real size listener. The listener's identity is stable for the target's life and
     * reads the latest reporter, so a role change creates no new listener and so no new size callback: only the
     * reporter's own same-size re-report can make the new role count (control FK3).
     */
    @Composable
    private fun FloorTarget(target: Target) {
        val latest = rememberUpdatedState(rememberManualFloorUnit(target.role))
        val listener = remember { { size: IntSize -> sizeEvents.incrementAndGet(); latest.value(size.height) } }
        Box(Modifier.testTag(TAG + target.role).fillMaxWidth().height(target.tall.dp).onSizeChanged(listener))
    }

    /** A header far taller than the host, with no measured unit: the page is held at exactly its floor. */
    @Composable
    private fun TallHeader() = Column { repeat(HEADER_ROWS) { Box(Modifier.height(HEADER_ROW_DP.dp)) } }

    @Composable
    private fun Page() = Box(Modifier.fillMaxSize().testTag(PAGE)) {
        if (shown) ManualPageFloor(look) {
            // The real Manual measures natural targets inside its own vertical scroller.
            Column(Modifier.verticalScroll(rememberScrollState())) {
                targets.forEachIndexed { place, target -> key(place) { FloorTarget(target) } }
            }
        }
    }

    private fun host(start: List<Target>) {
        targets = start
        ui.activityRule.scenario.onActivity {
            it.setContent {
                Box(Modifier.requiredSize(HOST_DP.dp)) {
                    ShellViewports(Modifier.fillMaxSize(), gap = 0.dp, least = look.metric(MetricRole.ACTION).dp,
                        key = PAGE, header = { TallHeader() }, page = { Page() })
                }
            }
        }
        ui.waitForIdle()
    }

    /** The page's height: the floor the Manual reported, as the shell allotted it. */
    private fun page(): Int = ui.onNode(hasTestTag(PAGE)).fetchSemanticsNode().size.height

    private fun px(dp: Number) = dp.toFloat() * ui.density.density

    private fun assertFloor(dp: Float, moment: String) {
        val met = runCatching { ui.waitUntil(WAIT_MS) { abs(page() - px(dp)) <= EDGE_PX } }.isSuccess
        assertTrue("$moment: the page is held at $dp dp (now ${page()} px)", met)
    }

    private fun change(next: List<Target>) {
        ui.runOnIdle { targets = next }
        ui.waitForIdle()
    }

    private val action get() = bundled.metric(MetricRole.ACTION)

    // 01
    @Test fun aTallTargetShrinkingLowersTheFloor() {
        host(listOf(Target("row", TALL), Target("band", MIDDLE)))
        assertFloor(TALL.toFloat(), "at first")
        change(listOf(Target("row", SHORT), Target("band", MIDDLE)))
        assertFloor(MIDDLE.toFloat(), "after the row shrank")
    }

    // 02
    @Test fun aRetiredTargetNoLongerCountsAndAnEmptyPageReportsTheThemesMinimum() {
        host(listOf(Target("band", MIDDLE), Target("title", TALL)))
        assertFloor(TALL.toFloat(), "at first")
        change(listOf(Target("band", MIDDLE)))
        assertFloor(MIDDLE.toFloat(), "after the title left")
        change(emptyList())
        assertFloor(action, "with nothing shown")
    }

    // 03
    @Test fun aRoleChangedAtTheSameSizeCountsAtOnce() {
        host(listOf(Target("row:a", TALL), Target("band", MIDDLE)))
        assertFloor(TALL.toFloat(), "at first")
        val events = sizeEvents.get()
        change(listOf(Target("row:b", TALL), Target("band", MIDDLE)))
        assertEquals("prerequisite: the role change brought no new size callback, so only the re-report can count it",
            events, sizeEvents.get())
        assertFloor(TALL.toFloat(), "after the row's role changed at the same size")
        change(listOf(Target("row:b", SHORT), Target("band", MIDDLE)))
        assertFloor(MIDDLE.toFloat(), "after it shrank, with the old role retired")
    }

    // 04
    @Test fun aPageThatLeavesIsNeverHeldAtItsOldTallest() {
        host(listOf(Target("title", TALL)))
        assertFloor(TALL.toFloat(), "at first")
        ui.runOnIdle { shown = false }
        ui.waitForIdle()
        assertFloor(action, "after the page left")
        change(listOf(Target("band", SHORT)))
        ui.runOnIdle { shown = true }
        assertFloor(action, "on its next showing with only a short target")
    }

    // 05
    @Test fun aThemeChangeRecomputesTheMinimum() {
        host(emptyList())
        assertFloor(action, "with the bundled theme")
        val larger = ThemeResolver.bundled().resolve(mapOf("metric.actionDp" to "64")).theme
        assertTrue("prerequisite: the imported action height is accepted", larger.metric(MetricRole.ACTION) == 64f)
        ui.runOnIdle { look = larger }
        assertFloor(64f, "with the larger action height")
    }

    private companion object {
        const val TAG = "floor-"
        const val PAGE = "manual-page"
        const val HOST_DP = 400
        const val HEADER_ROWS = 40
        const val HEADER_ROW_DP = 20
        const val TALL = 200
        const val MIDDLE = 80
        const val SHORT = 30
        const val EDGE_PX = 1f
        const val WAIT_MS = 20_000L
    }
}
