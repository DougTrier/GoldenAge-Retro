/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue

/**
 * The window's actual local input state and genuine changes to it (baseline 187; INV-19/20/307/329). Android 11's
 * `Instrumentation.setInTouchMode` only tells the window manager; the window's own touch mode changes at its own input
 * stage: a real touch's down enters it before the view hierarchy receives the touch, and a real navigation key leaves
 * it (ViewRootImpl r48). So every change here is real input injected through `UiAutomation`, with the same event
 * construction as [RealInput]'s touch and key, after [FrontWindow] proves the activity in front (baseline 555), never
 * by requesting focus. [RealInput] itself is not used: it couples each action to an `ImeTimeline` account, and the
 * typing route also runs inside diagnostics that attach their own timeline to the same activity. Nothing here requests
 * focus, shows or hides the keyboard, or waits on anything but Android's and Compose's own idleness.
 */
internal class LibraryTouchMode(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val afterRestore: () -> Unit = {},
) {
    init {
        FrontWindow.watch()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** The window's actual local touch mode now (its root view's, never the window manager's request). */
    fun touchMode(): Boolean = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }

    fun windowFocused(): Boolean = ui.runOnUiThread { ui.activity.hasWindowFocus() }

    /** One finger press and release at the middle of [node]'s bounds, as a person's finger: it enters touch mode. */
    fun touch(node: SemanticsNode, what: String) {
        awaitFront(what)
        val origin = IntArray(2)
        ui.runOnUiThread { ui.activity.window.decorView.getLocationOnScreen(origin) }
        val middle = node.boundsInWindow.center
        val x = origin[0] + middle.x
        val y = origin[1] + middle.y
        val down = SystemClock.uptimeMillis()
        motion(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0))
        motion(MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0))
        settle()
    }

    /** One real key pressed and let go, as a keyboard sends it; a navigation key leaves touch mode. */
    fun key(code: Int, what: String) {
        awaitFront(what)
        val down = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val event = KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD,
                0, 0, InputDevice.SOURCE_KEYBOARD)
            assertTrue("prerequisite: Android took the key", instrumentation.uiAutomation.injectInputEvent(event, true))
        }
        settle()
    }

    /**
     * Runs [block]; afterwards the window's **actual** prior touch mode is put back and observed on every path: the
     * setter and idle first, then, only when the actual mode still differs, one real input (a touch on [neutral]'s node
     * when the prior mode was touch, else one real D-pad key, the baseline 173 route). A mismatch is a failure. Every
     * restoration failure, thrown or observed, is kept as Kotlin's own `closeFinally` keeps a close failure:
     * suppressed onto the very same primary failure when there is one, and the failure itself when there is none.
     * Touch mode is restored exactly; a restoring key may move focus, which is not claimed restored.
     */
    fun <T> withPrior(neutral: () -> SemanticsNode, block: () -> T): T {
        val prior = touchMode()
        var primary: Throwable? = null
        try {
            return block()
        } catch (thrown: Throwable) {
            primary = thrown
            throw thrown
        } finally {
            restore(prior, neutral, primary)
        }
    }

    private fun restore(prior: Boolean, neutral: () -> SemanticsNode, primary: Throwable?) {
        val problem: Throwable? = try {
            val mismatch = restored(prior, neutral)
            afterRestore()
            mismatch
        } catch (thrown: Throwable) {
            thrown
        }
        if (problem != null) {
            if (primary == null) throw problem else primary.addSuppressed(problem)
        }
    }

    /** The prior mode put back and then observed; the mismatch observed, or null when it is actually back. */
    private fun restored(prior: Boolean, neutral: () -> SemanticsNode): AssertionError? {
        instrumentation.setInTouchMode(prior)
        instrumentation.waitForIdleSync()
        if (touchMode() != prior) {
            if (prior) touch(neutral(), "restoring touch mode") else key(KeyEvent.KEYCODE_DPAD_RIGHT, "restoring")
        }
        val actual = touchMode()
        return if (actual == prior) null else AssertionError("the window's actual prior touch mode is back: " +
            "expected $prior, observed $actual")
    }

    private fun motion(event: MotionEvent) {
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            assertTrue("prerequisite: Android took the touch",
                instrumentation.uiAutomation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }

    /** The activity in front before [what] reaches its window: a front never held is a prerequisite (baseline 555). */
    private fun awaitFront(what: String) = FrontWindow.require(ui.activity, what)

    private fun settle() {
        instrumentation.waitForIdleSync()
        ui.waitForIdle()
    }
}
