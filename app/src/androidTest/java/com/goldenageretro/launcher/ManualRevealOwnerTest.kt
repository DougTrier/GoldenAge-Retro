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
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualReading.Reveal
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The page owner's own reveal itself (baseline 186; INV-20/21/91/96/129/332), on MainActivity's real window with a
 * real scrolling page wearing [manualReading] and real targets laid out in it: an own reveal moves the page
 * programmatically, wholly accounted as the app's and never reaching the reader's channel; a target detached while
 * the reveal is in flight retires it before it moves the page again; and a reveal asked while the reader's finger is
 * still scrolling the page is refused, never started, so the reader wins a tie. Driven by the paused test clock and
 * real injected touches; an unmet prerequisite fails as BLOCKED, never as a pass. 186 C2: a live target moving
 * mid-reveal ends Done only when measured as visible as it can be, all of it the app's own; a target the page
 * cannot reach ends Unreachable, never visible, within the reveal's bound.
 */
@RunWith(AndroidJUnit4::class)
class ManualRevealOwnerTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val reading = ManualReading(0)
    private val input = ManualRevealInput(ui) { reading }
    private var shown by mutableStateOf(true)
    private var lead by mutableStateOf(LEAD_DP)
    private var targetOffset by mutableStateOf(0)
    private val spec = object : BringIntoViewSpec {}
    @Volatile private var target: LayoutCoordinates? = null
    @Volatile private var scope: CoroutineScope? = null
    @Volatile private var outcome: Reveal? = null

    /** A page [PAGE_DP] high over [CONTENT_DP] of content, its target [TARGET_DP] high below the first page. */
    private fun page() {
        ui.activityRule.scenario.onActivity {
            it.setContent {
                scope = rememberCoroutineScope()
                Column(Modifier.testTag(PAGE).fillMaxWidth().height(PAGE_DP.dp).manualReading(reading)) {
                    Box(Modifier.fillMaxWidth().height(lead.dp))
                    if (shown) {
                        Box(Modifier.offset(y = targetOffset.dp).fillMaxWidth().height(TARGET_DP.dp)
                            .onGloballyPositioned { target = it })
                    }
                    Box(Modifier.fillMaxWidth().height(CONTENT_DP.dp))
                }
            }
        }
        ui.waitForIdle()
        assertTrue("prerequisite: the page scrolls", ui.runOnUiThread { reading.scroll.maxValue } > 0)
        assertTrue("prerequisite: the target is laid out", ui.runOnUiThread { target?.isAttached == true })
    }

    /** The target's whole bounds against the page, or null once detached. */
    private fun targetBounds(): Rect? =
        target?.let { reading.placed(it, Rect(Offset.Zero, it.size.toSize())) }

    private fun askReveal() = ui.runOnUiThread {
        checkNotNull(scope) { "prerequisite: the page's scope" }.launch {
            outcome = runCatching { reading.reveal(::targetBounds) }.getOrElse { Reveal.Interrupted }
        }
    }

    // 01
    @Test fun anOwnRevealMovesThePageWithoutReachingTheReadersChannel() {
        page()
        val frames = input.paused {
            askReveal()
            input.frames { outcome != null }
        }
        assertEquals("the own reveal finished", Reveal.Done, outcome)
        input.assertAccounted("the own reveal", frames)
        assertTrue("prerequisite: the own reveal moved the page", frames.last().own != frames.first().own)
        assertEquals("none of the own reveal is the reader's scrolling", frames.first().reader, frames.last().reader,
            0f)
        assertEquals("the own reveal is never counted as the reader's movement", frames.first().moves,
            frames.last().moves)
    }

    // 02
    @Test fun aTargetDetachedDuringTheRevealRetiresItBeforeItMovesAgain() {
        page()
        val (atDetach, after) = input.paused {
            askReveal()
            val moving = input.frames { it.revealing > 0 && it.own != 0f }.last()
            assertTrue("prerequisite BLOCKED unless the own reveal is caught moving the page",
                moving.revealing > 0 && moving.own != 0f)
            ui.runOnUiThread { shown = false }
            ui.mainClock.advanceTimeByFrame()
            assertFalse("prerequisite: the target was detached by its frame",
                ui.runOnUiThread { target?.isAttached == true })
            input.frame() to input.frames { outcome != null }
        }
        assertEquals("a detached target retires the reveal", Reveal.Retired, outcome)
        assertTrue("the reveal moves the page no more once its target is detached",
            after.all { it.own == atDetach.own })
        assertEquals("nothing is left in flight", 0, after.last().revealing)
    }

    // 03
    @Test fun aRevealAskedWhileTheReadersFingerScrollsIsRefusedNeverStarted() {
        page()
        val node = ui.onNode(hasTestTag(PAGE)).fetchSemanticsNode()
        val frames = input.paused {
            val lift = input.dragHeld(node)
            try {
                val held = input.frames { it.scrolling }
                assertTrue("prerequisite BLOCKED unless the reader's held drag is scrolling the page",
                    held.last().scrolling)
                askReveal()
                input.frames { outcome != null }
            } finally {
                lift()
            }
        }
        assertEquals("a reveal asked while the reader scrolls is refused, never started", Reveal.Refused, outcome)
        assertTrue("the refused reveal never moved the page", frames.all { it.own == frames.first().own })
    }

    // 04 (186 C2)
    @Test fun aLiveTargetMovingDuringTheRevealEndsDoneOnlyWhenMeasuredVisible() {
        page()
        val frames = input.paused {
            askReveal()
            val moving = input.frames { it.revealing > 0 && it.own != 0f }.last()
            assertTrue("prerequisite BLOCKED unless the own reveal is caught moving the page",
                moving.revealing > 0 && moving.own != 0f)
            ui.runOnUiThread { lead = LEAD_DP + MOVE_DP }
            listOf(moving) + input.frames { outcome != null }
        }
        ui.waitForIdle()
        assertEquals("the reveal follows the same live target to its end", Reveal.Done, outcome)
        val remaining = ui.runOnIdle {
            val page = reading.scroll.viewportSize.toFloat()
            targetBounds()?.let { spec.calculateScrollDistance(it.top, it.height, page) }
        }
        assertTrue("the live target is measured as visible as it can be when the reveal ends Done (remaining " +
            "$remaining)", remaining != null && abs(remaining) <= HALF_PIXEL)
        input.assertAccounted("the moved target's own reveal", frames)
        assertEquals("none of it is the reader's scrolling", frames.first().reader, frames.last().reader, 0f)
    }

    // 05 (186 C2)
    @Test fun aTargetThePageCannotReachEndsUnreachableAndStops() {
        targetOffset = BEYOND_DP
        page()
        val frames = input.paused {
            askReveal()
            input.frames { outcome != null }
        }
        assertEquals("a target beyond the page's reach ends unreachable, within its bound", Reveal.Unreachable,
            outcome)
        assertFalse("an unreachable reveal is never visible, so nothing focuses or forwards after it",
            checkNotNull(outcome).visible)
        assertTrue("prerequisite: it moved the page as far as the page goes", frames.last().own != 0f)
        assertEquals("nothing is left in flight", 0, frames.last().revealing)
    }

    private companion object {
        const val PAGE = "186 owner page"
        const val PAGE_DP = 300
        const val LEAD_DP = 600
        const val TARGET_DP = 80
        const val CONTENT_DP = 900
        const val MOVE_DP = 120
        const val BEYOND_DP = 4_000
        const val HALF_PIXEL = 0.5f
    }
}
