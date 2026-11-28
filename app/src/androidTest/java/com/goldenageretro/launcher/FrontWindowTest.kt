/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Dialog
import android.view.Display
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.FrontWindow.History
import com.goldenageretro.launcher.FrontWindow.Verdict
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [FrontWindow]'s own proof (baseline 555). Its rule is checked as a table; the live cases use the shipped activity,
 * a plain Android dialog over it and androidx.test's own stop: a window over the activity or a stop is never taken
 * for the front, a front lost after input is a failure and is never brought back, only a launch that never reached
 * the front has its own task brought forward, once, and the touch harness injects nothing while another window is in
 * front. The content is a test-owned box that counts the taps reaching it.
 */
@RunWith(AndroidJUnit4::class)
class FrontWindowTest {
    init {
        FrontWindow.watch()
    }

    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val taps = AtomicInteger()

    private fun show() {
        ui.activityRule.scenario.onActivity {
            it.setContent { Box(Modifier.fillMaxSize().testTag(TARGET).clickable { taps.incrementAndGet() }) }
        }
        ui.waitForIdle()
    }

    /** A plain dialog window over [activity], shown once it holds focus instead of the activity's own window. */
    private fun cover(activity: MainActivity): Dialog {
        val dialog = ui.runOnUiThread {
            Dialog(activity).apply {
                setContentView(View(activity), ViewGroup.LayoutParams(SIDE_PX, SIDE_PX))
                show()
            }
        }
        ui.waitUntil(COVER_MS) { !ui.runOnUiThread { activity.hasWindowFocus() } }
        return dialog
    }

    private fun failure(block: () -> Unit): String = assertThrows(AssertionError::class.java) { block() }.message.orEmpty()

    @Test fun theRuleBringsForwardOnlyANeverFocusedFirstLaunchOnTheInputDisplay() {
        fun reading(state: Lifecycle.State = Lifecycle.State.CREATED, focused: Boolean = false,
            display: Int? = Display.DEFAULT_DISPLAY) = FrontWindow.Reading(state, focused, display, false, 1)
        val settled = FrontWindow.SETTLE_MS
        val end = FrontWindow.WAIT_MS
        fun verdict(reading: FrontWindow.Reading, held: Boolean = false, history: History = History.NEVER_FOCUSED,
            forward: Boolean = false, waited: Long = settled) =
            FrontWindow.verdict(reading, held, history, forward, waited, end)

        assertEquals("resumed, focused, on display 0", Verdict.FRONT,
            verdict(reading(Lifecycle.State.RESUMED, focused = true)))
        assertEquals("resumed under another window is not the front", Verdict.WAIT,
            verdict(reading(Lifecycle.State.RESUMED), held = true, waited = 0))
        assertEquals("focused on another display is not the front", Verdict.WAIT,
            verdict(reading(Lifecycle.State.RESUMED, focused = true, display = 2), held = true, waited = 0))
        assertEquals("a never-focused first launch is brought forward once settled", Verdict.BRING_FORWARD,
            verdict(reading()))
        assertEquals("not before it settles", Verdict.WAIT, verdict(reading(), waited = settled - 1))
        assertEquals("only once", Verdict.WAIT, verdict(reading(), forward = true))
        assertEquals("never a front held for earlier input", Verdict.WAIT, verdict(reading(), held = true))
        assertEquals("never once its window had focus", Verdict.WAIT, verdict(reading(), history = History.FOCUSED_BEFORE))
        assertEquals("never when not watched from launch", Verdict.WAIT, verdict(reading(), history = History.NOT_WATCHED))
        assertEquals("never on another display", Verdict.WAIT, verdict(reading(display = 2)))
        assertEquals("a front held and lost is a failure", Verdict.LOST, verdict(reading(), held = true, waited = end))
        assertEquals("a front never held is a prerequisite", Verdict.PREREQUISITE,
            verdict(reading(), forward = true, waited = end))
        // The nightly counts a prerequisite apart by this start (INV-410); a lost front is never counted so.
        assertTrue(FrontWindow.prerequisite("x", reading(), History.NEVER_FOCUSED, true, end, "-")
            .startsWith("prerequisite: "))
        assertFalse(FrontWindow.lost("x", reading(), end, "-").startsWith("prerequisite"))
    }

    @Test fun aLaunchedActivityIsInFrontOnTheInputDisplayBeforeItsFirstInput() {
        show()
        FrontWindow.require(ui.activity, "the first input")
        val reading = FrontWindow.read(ui.activity)
        assertTrue("in front: $reading", reading.front)
        assertEquals("on the display injected touches land on", Display.DEFAULT_DISPLAY, reading.display)
    }

    @Test fun aWindowOverTheActivityIsNeverTakenForTheFront() {
        show()
        val activity = ui.activity
        FrontWindow.require(activity, "the first input")
        val dialog = cover(activity)
        try {
            val message = failure { FrontWindow.require(activity, "a touch under a dialog", SHORT_MS) }
            assertFalse("a front held and lost is a failure, never a prerequisite: $message",
                message.startsWith("prerequisite"))
            assertTrue("it names the focus it read: $message", "window focus false" in message)
            assertFalse("nothing was brought forward", FrontWindow.broughtForward(activity))
        } finally {
            ui.runOnUiThread { dialog.dismiss() }
        }
    }

    @Test fun aFrontLostAfterInputIsAFailureAndNeverBroughtBack() {
        show()
        val activity = ui.activity
        FrontWindow.require(activity, "the first input")
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        try {
            val message = failure {
                FrontWindow.require(activity, "a touch after the stop", FrontWindow.SETTLE_MS + SHORT_MS)
            }
            assertFalse("a lost front is a failure, never a prerequisite: $message", message.startsWith("prerequisite"))
            assertFalse("its task was never brought forward", FrontWindow.broughtForward(activity))
            assertEquals("still stopped where the test put it", Lifecycle.State.CREATED, FrontWindow.read(activity).state)
        } finally {
            ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        }
    }

    @Test fun aLaunchThatNeverReachedTheFrontHasItsOwnTaskBroughtForwardOnce() {
        show()
        val activity = ui.activity
        ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        // A launch Android never gave the front: watched from its creation, never focused, never held for input.
        FrontWindow.forgetFocus(activity)
        FrontWindow.require(activity, "the first input of a covered launch")
        assertTrue("its own task was brought forward", FrontWindow.broughtForward(activity))
        val reading = FrontWindow.read(activity)
        assertTrue("now in front: $reading", reading.front)
        assertSame("the same activity, never relaunched", activity, ui.activity)
    }

    @Test fun theTouchHarnessInjectsNothingWhileAnotherWindowIsInFront() {
        show()
        val activity = ui.activity
        val touch = LibraryTouchMode(ui)
        FrontWindow.require(activity, "the first input")
        val target = ui.onNodeWithTag(TARGET).fetchSemanticsNode()
        val dialog = cover(activity)
        try {
            val message = failure { touch.touch(target, "the box under a dialog") }
            assertTrue("the harness asked FrontWindow first: $message", "lost it before the box under a dialog" in message)
            assertEquals("no tap reached the activity", 0, taps.get())
            assertTrue("nothing touched the dialog either", ui.runOnUiThread { dialog.isShowing })
        } finally {
            ui.runOnUiThread { dialog.dismiss() }
        }
    }

    private companion object {
        const val TARGET = "front-window-target"
        const val SIDE_PX = 200
        const val SHORT_MS = 2_000L
        const val COVER_MS = 10_000L
    }
}
