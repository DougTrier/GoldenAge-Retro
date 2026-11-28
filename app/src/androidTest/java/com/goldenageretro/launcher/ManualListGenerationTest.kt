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
import androidx.compose.foundation.focusable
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
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.ManualReading.Reveal
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The selected result's Back reveal is bound to the list it began on (baseline 186 C1; INV-20/21/89/96/131/332), with
 * the product's own list generation, rows and [revealSelected] on MainActivity's real window, out of touch mode so a
 * row can genuinely take focus (the prior touch mode is put back on every path). Unreplaced, the reveal finishes and
 * focuses the selected row: the focus check can pass. When the list is replaced mid-reveal by one listing the same
 * topic, the old reveal is retired: it moves the page no more from that frame and focuses nothing, not even the
 * replacement's same-ID row. When the same list's own layout moves the target, the reveal is not retired and still
 * focuses it. The test clock is paused only to catch the reveal in flight; an unmet prerequisite fails as BLOCKED.
 * 186 C2: the reveal tracks the same live target and the live page. When the target moves, grows, or the page's
 * viewport shrinks mid-reveal, the target is first measured as visible as it can be at the very moment focus arrives,
 * before any focus scrolling; then focus; then every step is the app's own and nothing reaches the reader's channel. A
 * target the page cannot reach ends Unreachable and takes no focus. The wrapper's restoration of the actual prior
 * touch mode is observed, and is exercised after a real touch entered touch mode, on success and on a failing block.
 * 188: leaving touch mode for the cases is genuine too, by one real D-pad key when the setter alone does not change
 * the window's own mode (natively on API 30); the key's possible focus is named, and the focus record starts after it.
 */
@RunWith(AndroidJUnit4::class)
class ManualListGenerationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val reading = ManualReading(0)
    private val input = ManualRevealInput(ui) { reading }
    private var items by mutableStateOf(listOf("a", "b", SELECTED, "c"))
    private var lead by mutableStateOf(LEAD_DP)
    private var pageHeight by mutableStateOf(PAGE_DP)
    private var selectedHeight by mutableStateOf(ROW_DP)
    private var selectedOffset by mutableStateOf(0)
    @Volatile private var scope: CoroutineScope? = null
    @Volatile private var generation: ManualListGeneration? = null
    @Volatile private var focused: Pair<ManualListGeneration, String>? = null
    @Volatile private var outcome: Reveal? = null
    @Volatile private var selectedCoordinates: LayoutCoordinates? = null
    @Volatile private var remainingAtFocus: Float? = null
    private val spec = object : BringIntoViewSpec {}

    private fun page() {
        ui.activityRule.scenario.onActivity {
            it.setContent {
                scope = rememberCoroutineScope()
                val list = rememberManualListGeneration(items)
                generation = list
                Column(Modifier.fillMaxWidth().height(pageHeight.dp).manualReading(reading)) {
                    Box(Modifier.testTag(LEAD).fillMaxWidth().height(lead.dp))
                    items.forEach { id -> Box(Modifier.listedRow(list, id, selectedOffset, selectedHeight)) }
                    Box(Modifier.fillMaxWidth().height(TAIL_DP.dp))
                }
            }
        }
        ui.waitForIdle()
    }

    /**
     * One row; the selected one may be offset or resized (the state is read in composition and passed in). When it
     * takes focus, its remaining default-spec distance is measured at that very moment (main thread), before any
     * focus scrolling could move the page (baseline 186 C2).
     */
    private fun Modifier.listedRow(list: ManualListGeneration, id: String, offsetDp: Int, heightDp: Int): Modifier {
        val selected = id == SELECTED
        return offset(y = (if (selected) offsetDp else 0).dp).manualListRow(list, id).fillMaxWidth()
            .height((if (selected) heightDp else ROW_DP).dp)
            .onGloballyPositioned { if (selected) selectedCoordinates = it }
            .onFocusChanged { state ->
                if (state.isFocused) {
                    if (selected) remainingAtFocus = remainingNow()
                    focused = list to id
                }
            }.focusable()
    }

    /** The selected row's live remaining default-spec distance against the page (main thread); null unmeasured. */
    private fun remainingNow(): Float? = selectedCoordinates
        ?.let { reading.placed(it, Rect(Offset.Zero, it.size.toSize())) }
        ?.let { spec.calculateScrollDistance(it.top, it.height, reading.scroll.viewportSize.toFloat()) }

    private fun touchMode(): Boolean = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }

    /**
     * Runs [block] out of touch mode; afterwards the window's actual prior touch mode is put back and **observed**
     * (baseline 186 C2), on success and on a setup or block failure alike. A mismatch fails the case, added as
     * suppressed when another failure is already thrown so it never replaces it. 186 C3: so is any exception a
     * restoration operation throws; the primary failure is always the very same throwable.
     */
    private fun <T> outOfTouchMode(block: () -> T): T {
        val prior = touchMode()
        var failure: Throwable? = null
        try {
            instrumentation.setInTouchMode(false)
            instrumentation.waitForIdleSync()
            // 188: the setter only tells the window manager (Android 11 r48); while the window's own mode is still
            // touch, one real D-pad key leaves it, the baseline 173 route. That key may give focus to a first
            // focusable (leaveTouchMode's restoreDefaultFocus), a named effect: the focus record starts after it.
            if (touchMode()) {
                input.key(KeyEvent.KEYCODE_DPAD_RIGHT)
                instrumentation.waitForIdleSync()
                ui.waitForIdle()
            }
            focused = null
            assertFalse("prerequisite: out of touch mode",
                ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode })
            return block()
        } catch (thrown: Throwable) {
            failure = thrown
            throw thrown
        } finally {
            restoreTouchMode(prior, failure)
        }
    }

    /**
     * The setter and idle first; when the root is still not in the prior touch mode, one real touch on the page's inert
     * lead area enters it as a person's touch does (the setter alone does not establish root-local mode: 185 native).
     * A prior non-touch mode the setter does not restore is a named blocker: a real key would move focus.
     */
    private fun restoreTouchMode(prior: Boolean, failure: Throwable?) {
        // Every restoration failure, thrown by any operation or observed as a mismatch, is kept as Kotlin's own
        // closeFinally keeps a close failure (baseline 186 C3): suppressed onto the very same primary failure when
        // there is one, and the failure itself when there is none.
        val problem: Throwable? = try {
            val mismatch = restored(prior)
            restoreOperation()
            mismatch
        } catch (thrown: Throwable) {
            thrown
        }
        if (problem != null) {
            if (failure == null) throw problem else failure.addSuppressed(problem)
        }
    }

    /** The prior touch mode put back and then observed; the mismatch observed, or null when it is actually back. */
    private fun restored(prior: Boolean): AssertionError? {
        instrumentation.setInTouchMode(prior)
        instrumentation.waitForIdleSync()
        if (prior && !touchMode()) {
            // The lead is the page's top; a case that moved the page past it (06 reveals beyond its reach) left it off
            // the screen, where the tap touched nothing (QA-01.08, 2026-11-06). Restoration only, after the case's own
            // checks: the page goes back to its top so the touch lands on the lead.
            ui.runOnUiThread { reading.scroll.dispatchRawDelta(-reading.scroll.value.toFloat()) }
            ui.waitForIdle()
            ui.onAllNodes(hasTestTag(LEAD)).fetchSemanticsNodes().firstOrNull()?.let { input.tap(it) }
            instrumentation.waitForIdleSync()
        }
        val restored = touchMode()
        val blocker = if (prior) "" else " (blocker: only a focus-moving key could leave touch mode)"
        return if (restored == prior) null else AssertionError("the actual prior touch mode is back: expected " +
            "$prior, observed $restored$blocker")
    }

    /**
     * A test-only fault seam in the actual wrapper's restoration (baseline 186 C3): it runs after the real restoration
     * work, so the mode is still put back and observable, and stands for any restoration operation that throws.
     * Nothing outside this class's own fault cases sets it.
     */
    @Volatile private var restoreOperation: () -> Unit = {}

    /** With the clock paused: the selected row's reveal launched on the list shown now, caught moving the page. */
    private fun revealCaught(): ManualListGeneration {
        val list = checkNotNull(generation) { "prerequisite: the list is shown" }
        ui.runOnUiThread {
            checkNotNull(scope) { "prerequisite: the page's scope" }.launch {
                outcome = runCatching { reading.revealSelected(list, SELECTED) }.getOrElse { Reveal.Interrupted }
            }
        }
        val moving = input.frames { it.revealing > 0 && it.own != 0f }.last()
        assertTrue("prerequisite BLOCKED unless the selected row's reveal is caught moving the page",
            moving.revealing > 0 && moving.own != 0f)
        return list
    }

    // 01
    @Test fun unreplacedTheRevealFinishesAndFocusesTheSelectedRow() = outOfTouchMode {
        page()
        val list = input.paused {
            revealCaught().also { input.frames { outcome != null } }
        }
        ui.waitForIdle()
        assertEquals("the reveal on the list it began on finishes", Reveal.Done, outcome)
        assertEquals("that list's selected row takes focus", list to SELECTED, focused)
    }

    // 02
    @Test fun aSameIdReplacementListRetiresTheOldRevealBeforeItMovesOrFocuses() = outOfTouchMode {
        page()
        val (old, atReplacement, after) = input.paused {
            val old = revealCaught()
            ui.runOnUiThread { items = listOf("x", SELECTED, "c") }
            ui.mainClock.advanceTimeByFrame()
            Triple(old, input.frame(), input.frames { outcome != null })
        }
        ui.waitForIdle()
        assertTrue("prerequisite: the replacement list is a new generation listing the same topic",
            generation !== old && items.contains(SELECTED))
        assertTrue("the replaced list's generation is retired", old.retired)
        assertEquals("the old reveal is retired", Reveal.Retired, outcome)
        assertTrue("the old reveal moves the page no more once its list is replaced",
            after.all { it.own == atReplacement.own })
        assertNull("nothing takes focus for the old reveal, not even the replacement's same-ID row", focused)
    }

    /** Caught in flight, then [change] made to the same live target or page, then frames until the reveal ends. */
    private fun revealThrough(change: () -> Unit): Pair<ManualListGeneration, List<ManualRevealInput.Frame>> =
        input.paused {
            val list = revealCaught()
            val start = input.frame()
            ui.runOnUiThread(change)
            list to (listOf(start) + input.frames { outcome != null })
        }

    /**
     * The reveal's own movement, certified (baseline 186 C2): the target was measured as visible as it can be when
     * focus arrived, before any focus scrolling; no movement reached the reader's channel over the whole reveal or
     * afterwards; and every step was the app's own.
     */
    private fun assertMeasuredVisibleAtFocus(what: String) {
        val remaining = remainingAtFocus
        assertTrue("$what: the target was measured visible when focus arrived (remaining $remaining)",
            remaining != null && abs(remaining) <= HALF_PIXEL)
    }

    private fun assertAppOwned(what: String, frames: List<ManualRevealInput.Frame>) {
        input.assertAccounted(what, frames)
        val reader = ui.runOnIdle { reading.readerScrolled }
        assertEquals("$what: nothing reached the reader's channel, focus included", frames.first().reader, reader, 0f)
    }

    // 03
    @Test fun theSameListsOwnLayoutMovingTheTargetDoesNotRetireTheReveal() = outOfTouchMode {
        page()
        val (list, frames) = revealThrough { lead = LEAD_DP + SHIFT_DP }
        ui.waitForIdle()
        assertTrue("prerequisite: the list is the same generation", generation === list && !list.retired)
        assertEquals("the reveal is not retired by its own target's layout movement", Reveal.Done, outcome)
        assertMeasuredVisibleAtFocus("the moved target")
        assertEquals("the moved target still takes focus", list to SELECTED, focused)
        assertAppOwned("the moved target's reveal", frames)
    }

    // 04 (186 C2)
    @Test fun aPageViewportShrinkingMidRevealIsTrackedToAMeasuredVisibleEnd() = outOfTouchMode {
        page()
        val (list, frames) = revealThrough { pageHeight = PAGE_DP - SHRINK_DP }
        ui.waitForIdle()
        assertEquals("the reveal tracks the shrunken page to its end", Reveal.Done, outcome)
        assertMeasuredVisibleAtFocus("the shrunken page")
        assertEquals("the target then takes focus", list to SELECTED, focused)
        assertAppOwned("the shrunken page's reveal", frames)
    }

    // 05 (186 C2)
    @Test fun aTargetGrowingMidRevealIsTrackedToAMeasuredVisibleEnd() = outOfTouchMode {
        page()
        val (list, frames) = revealThrough { selectedHeight = ROW_DP + GROW_DP }
        ui.waitForIdle()
        assertEquals("the reveal tracks the grown target to its end", Reveal.Done, outcome)
        assertMeasuredVisibleAtFocus("the grown target")
        assertEquals("the target then takes focus", list to SELECTED, focused)
        assertAppOwned("the grown target's reveal", frames)
    }

    // 06 (186 C2)
    @Test fun aTargetThePageCannotReachEndsUnreachableAndTakesNoFocus() = outOfTouchMode {
        selectedOffset = BEYOND_DP
        page()
        val frames = input.paused {
            val list = checkNotNull(generation) { "prerequisite: the list is shown" }
            ui.runOnUiThread {
                checkNotNull(scope) { "prerequisite: the page's scope" }.launch {
                    outcome = runCatching { reading.revealSelected(list, SELECTED) }.getOrElse { Reveal.Interrupted }
                }
            }
            input.frames { outcome != null }
        }
        ui.waitForIdle()
        assertEquals("a target beyond the page's reach ends unreachable, within its bound", Reveal.Unreachable,
            outcome)
        assertNull("nothing takes focus for an unreachable reveal", focused)
        assertTrue("prerequisite: the reveal moved the page as far as it goes", frames.last().own != 0f)
        assertAppOwned("the unreachable reveal", frames)
    }

    // 07 (186 C2)
    @Test fun theWrapperPutsTheActualPriorTouchModeBackAfterARealTouch() {
        page()
        input.tap(ui.onNode(hasTestTag(LEAD)).fetchSemanticsNode())
        instrumentation.waitForIdleSync()
        assertTrue("prerequisite: a real touch entered touch mode", touchMode())
        outOfTouchMode { assertFalse("the block runs out of touch mode", touchMode()) }
        assertTrue("the actual prior touch mode is back after the wrapper", touchMode())
    }

    // 08 (186 C2)
    @Test fun theWrapperPutsTheActualPriorTouchModeBackWhenItsBlockFails() {
        page()
        input.tap(ui.onNode(hasTestTag(LEAD)).fetchSemanticsNode())
        instrumentation.waitForIdleSync()
        assertTrue("prerequisite: a real touch entered touch mode", touchMode())
        val failure = AssertionError("186 C2 block failure")
        val caught = runCatching { outOfTouchMode<Unit> { throw failure } }.exceptionOrNull()
        assertSame("the block's own failure is thrown", failure, caught)
        assertTrue("the actual prior touch mode is back after a failing block", touchMode())
    }

    /** [block] with the actual wrapper's restoration made to fail at its fault seam, the seam cleared on every path. */
    private fun <T> withFailingRestoration(fault: Throwable, block: () -> T): T {
        restoreOperation = { throw fault }
        try {
            return block()
        } finally {
            restoreOperation = {}
        }
    }

    // 09 (186 C3)
    @Test fun aBlockFailureStaysThePrimaryWhenARestorationOperationFails() {
        page()
        val prior = touchMode()
        val primary = AssertionError("186 C3 block failure")
        val fault = IllegalStateException("186 C3 restoration fault")
        val caught = withFailingRestoration(fault) {
            runCatching { outOfTouchMode<Unit> { throw primary } }.exceptionOrNull()
        }
        assertSame("the block's own failure is thrown, never the restoration's", primary, caught)
        assertTrue("the restoration failure is kept, suppressed on the primary failure",
            primary.suppressed.any { it === fault })
        assertEquals("the real restoration still ran before the fault: the prior mode is observed back", prior,
            touchMode())
    }

    // 10 (186 C3)
    @Test fun aRestorationFailureFailsASuccessfulBlock() {
        page()
        val prior = touchMode()
        val fault = IllegalStateException("186 C3 restoration fault")
        val caught = withFailingRestoration(fault) { runCatching { outOfTouchMode { Unit } }.exceptionOrNull() }
        assertSame("with no primary failure, the restoration failure is the failure", fault, caught)
        assertEquals("the real restoration still ran before the fault: the prior mode is observed back", prior,
            touchMode())
    }

    private companion object {
        const val SELECTED = "selected"
        const val PAGE_DP = 300
        const val LEAD_DP = 700
        const val ROW_DP = 64
        const val TAIL_DP = 900
        const val SHIFT_DP = 40
        const val SHRINK_DP = 100
        const val GROW_DP = 80
        const val BEYOND_DP = 4_000
        const val HALF_PIXEL = 0.5f
        const val LEAD = "186 lead"
    }
}
