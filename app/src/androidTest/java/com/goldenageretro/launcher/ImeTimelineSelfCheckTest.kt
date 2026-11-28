/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Activity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The timeline's own honesty (baseline 182): a timeline never attached, overflowed by records or bytes, or watching a
 * retired or replaced activity is unresolved, never complete; a retired timeline hears nothing more; keyboard openings
 * are counted per transition, not per record; a diagnosis throws the same failure again and its own failure never
 * replaces it. 182C1 adds: a destroyed activity or a dead observer is stale and retire reaches the live observer; a
 * followed recreation is watched before the new window's first layout; transitions are classified per window; a raw
 * action refuses to run without a complete timeline. 182C2 adds: an early followed attachment is handed off to the live
 * observer at Android's own attach; missing or null-only new-window readings are never closed and are blocked at the
 * consumer. On MainActivity's real window and its real lifecycle; nothing here touches the keyboard or any store.
 */
@RunWith(AndroidJUnit4::class)
class ImeTimelineSelfCheckTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val timeline = ImeTimeline()
    private val input = RealInput(ui, timeline)

    @After fun retire() = input.retire()

    private fun content(side: Int) {
        ui.activityRule.scenario.onActivity { it.setContent { Box(Modifier.size(side.dp)) } }
        ui.waitForIdle()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }

    // 01
    @Test fun aTimelineNeverAttachedIsMissing() {
        timeline.mark("an action with nothing attached")
        assertEquals("a timeline never attached is missing", ImeTimeline.Verdict.MISSING, timeline.verdict(ui.activity))
    }

    // 02
    @Test fun recordsBeyondTheCapAreCountedAsDropped() {
        val small = ImeTimeline(records = 2)
        repeat(MARKS) { small.mark("action $it") }
        assertEquals("the timeline keeps at most its record cap", 2, small.all().size)
        assertEquals("every refused record is counted", MARKS - 2, small.dropped)
        assertEquals("an overflowed timeline is unresolved", ImeTimeline.Verdict.OVERFLOW, small.verdict(ui.activity))
    }

    // 03
    @Test fun bytesBeyondTheCapAreCountedAsDropped() {
        val small = ImeTimeline(bytes = SMALL_BYTES)
        small.mark("x".repeat(SMALL_BYTES * 2))
        assertEquals("the timeline keeps nothing past its byte cap", 0, small.all().size)
        assertEquals("the refused record is counted", 1, small.dropped)
        assertEquals("an overflowed timeline is unresolved", ImeTimeline.Verdict.OVERFLOW, small.verdict(ui.activity))
    }

    // 04
    @Test fun aReplacedOrRetiredActivityLeavesTheTimelineStale() {
        input.attach()
        assertEquals("prerequisite: attached to the activity in front", ImeTimeline.Verdict.COMPLETE,
            timeline.verdict(ui.activity))
        ui.activityRule.scenario.recreate()
        assertEquals("a replaced activity leaves the timeline stale", ImeTimeline.Verdict.STALE,
            timeline.verdict(ui.activity))
        input.attach()
        assertEquals("prerequisite: attached again to the new activity", ImeTimeline.Verdict.COMPLETE,
            timeline.verdict(ui.activity))
        input.retire()
        assertEquals("a retired timeline is stale", ImeTimeline.Verdict.STALE, timeline.verdict(ui.activity))
    }

    // 05
    @Test fun aRetiredTimelineHearsNothingMore() {
        input.attach()
        content(SIDE)
        content(SIDE * 2)
        assertTrue("prerequisite: the attached listener hears real layouts", timeline.layouts.get() > 0)
        input.retire()
        val heard = timeline.layouts.get()
        val kept = timeline.all().size
        content(SIDE * 3)
        assertEquals("a retired timeline hears no more layouts", heard, timeline.layouts.get())
        assertEquals("a retired timeline records nothing more by itself", kept, timeline.all().size)
    }

    // 06
    @Test fun keyboardOpeningsAreCountedPerTransition() {
        listOf(false, true, true, false, true).forEachIndexed { at, shown ->
            timeline.record("layout", "observation $at", shown)
        }
        assertEquals("two openings in false, true, true, false, true", 2, timeline.openings(0))
        assertEquals("from the third record the keyboard was already shown: one more opening", 1,
            timeline.openings(2))
    }

    // 07
    @Test fun theSameFailureIsThrownAgainAndAFailingDiagnosisNeverReplacesIt() {
        val original = AssertionError("the original failure")
        val first = runCatching { timeline.diagnosed("self-check", { "observed" }) { raise(original) } }
        assertSame("the same failure is thrown again", original, first.exceptionOrNull())
        val second = runCatching {
            timeline.diagnosed("self-check", { raise(UnsupportedOperationException("a failing diagnosis")) }) {
                raise(original)
            }
        }
        assertSame("a failing diagnosis never replaces the original failure", original, second.exceptionOrNull())
        assertEquals("a passing block's value comes back", VALUE, timeline.diagnosed("self-check", { "" }) { VALUE })
    }

    // 08 (182C1)
    @Test fun aDestroyedActivityLeavesTheTimelineStale() {
        var held: Activity? = null
        ui.activityRule.scenario.onActivity {
            held = it
            timeline.attachTo(it)
        }
        val old = checkNotNull(held)
        assertEquals("prerequisite: attached to the activity in front", ImeTimeline.Verdict.COMPLETE,
            timeline.verdict(old))
        ui.activityRule.scenario.recreate()
        assertTrue("prerequisite: Android destroyed the old activity", old.isDestroyed)
        assertEquals("the same destroyed activity leaves the timeline stale", ImeTimeline.Verdict.STALE,
            timeline.verdict(old))
    }

    // 09 (182C1)
    @Test fun aDeadObserverLeavesTheTimelineStaleAndRetireReachesTheLiveOne() {
        var floating: View? = null
        ui.activityRule.scenario.onActivity {
            val view = View(it)
            floating = view
            timeline.attachTo(it, view)
        }
        assertEquals("prerequisite: attached to a view not yet in the window", ImeTimeline.Verdict.COMPLETE,
            timeline.verdict(ui.activity))
        ui.activityRule.scenario.onActivity { it.addContentView(checkNotNull(floating), ViewGroup.LayoutParams(1, 1)) }
        ui.waitForIdle()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertTrue("prerequisite: the merged listener hears the window's real layouts", timeline.layouts.get() > 0)
        assertEquals("an observer merged into the window and no longer alive leaves the timeline stale",
            ImeTimeline.Verdict.STALE, timeline.verdict(ui.activity))
        input.retire()
        assertTrue("retire removes the listeners from the live window observer",
            timeline.all().last { it.kind == "retire" }.detail.endsWith("live window observer"))
        val heard = timeline.layouts.get()
        content(SIDE * 4)
        assertEquals("a retired timeline hears no more layouts from the live window observer", heard,
            timeline.layouts.get())
    }

    // 10 (182C1)
    @Test fun aFollowedRecreationIsWatchedBeforeTheNewWindowsFirstLayout() {
        input.attach()
        val at = input.recreate()
        val fresh = timeline.all().filter { it.owner == at.new }
        val attached = fresh.indexOfFirst { it.kind == "attach" }
        val laid = fresh.indexOfFirst { it.kind == "layout" }
        assertTrue("prerequisite: the new window's layouts were heard", laid >= 0)
        assertTrue("the new activity is watched from its post-create, before its window's first layout",
            attached in 0 until laid)
        timeline.dump()
        val handed = fresh.indexOfFirst { it.kind == "handoff" }
        val ready = fresh.indexOfFirst { it.kind == "observer-ready" }
        if (ready < 0) {
            assertTrue("the new window's early observer is handed off to the live one before its first layout",
                handed in 0 until laid)
        } else {
            assertTrue("the already attached live observer is watched before the new window's first layout",
                ready in 0 until laid)
        }
        assertEquals("the followed new window is completely watched", ImeTimeline.Verdict.COMPLETE,
            timeline.verdict(ui.activity))
    }

    // 11 (182C1)
    @Test fun transitionsAreClassifiedPerWindow() {
        assertEquals("the old keyboard closing, nothing in the new window", ImeTimeline.Transition.NONE_SHOWN,
            transition(OLD to true, OLD to false, NEW to false))
        assertEquals("closed before, then shown in the new window", ImeTimeline.Transition.OPENED_IN_NEW,
            transition(OLD to false, NEW to false, NEW to true))
        assertEquals("open before, then shown and closed in the new window: unresolved",
            ImeTimeline.Transition.UNRESOLVED_CARRIED, transition(OLD to true, NEW to true, NEW to false))
        assertEquals("open before and still shown in the new window", ImeTimeline.Transition.OPENED_IN_NEW,
            transition(OLD to true, NEW to true))
    }

    private fun transition(vararg shown: Pair<Int, Boolean>): ImeTimeline.Transition {
        val own = ImeTimeline()
        shown.forEach { (owner, ime) -> own.record("layout", "window $owner", ime, owner) }
        return own.transition(0, OLD, NEW)
    }

    // 12 (182C1)
    @Test fun aRawActionRefusesToRunWithoutACompleteTimeline() {
        val refused = runCatching { input.press(KeyEvent.KEYCODE_DPAD_DOWN, "a gated key") }.exceptionOrNull()
        assertTrue("a raw action refuses to run without a complete timeline",
            refused is AssertionError && refused.message.orEmpty().startsWith(
                "prerequisite: the timeline is a whole account"))
        assertTrue("nothing was injected: no action was marked", timeline.all().none { it.kind == "mark" })
    }

    // 13 (182C2)
    @Test fun anOwnHandoffFollowsARealAttachToTheLiveObserver() {
        var view: View? = null
        ui.activityRule.scenario.onActivity {
            val own = View(it)
            view = own
            timeline.attachTo(it, own, handoff = true)
        }
        ui.activityRule.scenario.onActivity { it.addContentView(checkNotNull(view), ViewGroup.LayoutParams(1, 1)) }
        ui.waitForIdle()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertTrue("a verified handoff is recorded at Android's own attach",
            timeline.all().any { it.kind == "handoff" })
        assertEquals("a verified handoff keeps the timeline complete", ImeTimeline.Verdict.COMPLETE,
            timeline.verdict(ui.activity))
        assertTrue("prerequisite: the handed-off listener hears the window's real layouts", timeline.layouts.get() > 0)
        input.retire()
        assertTrue("retire removes the listeners from the handed-off observer",
            timeline.all().last { it.kind == "retire" }.detail.endsWith("attached observer"))
        val heard = timeline.layouts.get()
        content(SIDE * 5)
        assertEquals("a retired timeline hears no more layouts after a handoff", heard, timeline.layouts.get())
    }

    // 14 (182C2)
    @Test fun missingNewWindowReadingsAreNeverClosed() {
        assertEquals("a new window never read is not observed", ImeTimeline.Transition.NOT_OBSERVED,
            readings(OLD to false))
        assertEquals("a new window read only as null has no reading", ImeTimeline.Transition.NO_READING,
            readings(OLD to false, NEW to null, NEW to null))
        assertEquals("a genuine closed reading counts as none shown", ImeTimeline.Transition.NONE_SHOWN,
            readings(OLD to false, NEW to null, NEW to false))
        assertEquals("an unknown old reading is as unattributable as an open one",
            ImeTimeline.Transition.UNRESOLVED_CARRIED, readings(NEW to true, NEW to false))
    }

    private fun readings(vararg shown: Pair<Int, Boolean?>): ImeTimeline.Transition {
        val own = ImeTimeline()
        shown.forEach { (owner, ime) -> own.record("layout", "window $owner", ime, owner) }
        return own.transition(0, OLD, NEW)
    }

    // 15 (182C2)
    @Test fun theConsumerBlocksAMissingNewWindowReading() {
        val empty = runCatching { input.assertNoKeyboardInTheNewWindow(RealInput.Recreation(0, OLD, NEW)) }
        timeline.record("layout", "window $NEW", null, NEW)
        val nulls = runCatching { input.assertNoKeyboardInTheNewWindow(RealInput.Recreation(0, OLD, NEW)) }
        listOf("no new-window record" to empty, "a null-only new-window record" to nulls).forEach { (what, result) ->
            assertTrue("$what is blocked, never a pass or a plain failure",
                result.exceptionOrNull()?.message.orEmpty().startsWith(BLOCKED))
        }
    }

    private fun raise(failure: Throwable): Nothing = throw failure

    private companion object {
        const val MARKS = 5
        const val SMALL_BYTES = 64
        const val SIDE = 40
        const val VALUE = 7
        const val OLD = 1
        const val NEW = 2
        const val BLOCKED = "prerequisite BLOCKED: the recreated activity's window gave no " +
            "keyboard reading"
    }
}
