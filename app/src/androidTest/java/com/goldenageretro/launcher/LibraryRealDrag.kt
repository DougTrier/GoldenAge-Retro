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
import android.view.MotionEvent
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue

/**
 * One person's short, deliberate finger drag inside a scrolling viewport (baseline 189 C1; INV-20/44/51/329), injected
 * through Android's own input pipeline as [LibraryTouchMode]'s touch is. It starts [EDGE_DP] in from the viewport's
 * visible left edge and [EDGE_DP] up from its visible bottom, on the band's own padding where no control lies, moves
 * [DRAG_DP] in [STEPS] moves [FRAME_MS] apart, holds still, and lets go [REST_MS] after the last move. A release that
 * late reads as stopped to Compose's velocity tracker (pinned 1.12.1: a pointer is assumed stopped after 40 ms, and
 * only the last 100 ms count), so the drag scrolls only as far as the finger went and never flings past its target.
 * The event times are platform uptimes set on the events themselves; nothing here sleeps, requests focus, scrolls by
 * semantics, or touches the keyboard.
 */
internal class LibraryRealDrag(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** Drags inside [viewport] so its content moves [up] (the finger moving up) or down, then waits for idleness. */
    fun drag(viewport: SemanticsNode, up: Boolean) {
        val origin = IntArray(2)
        ui.runOnUiThread { ui.activity.window.decorView.getLocationOnScreen(origin) }
        val visible = viewport.boundsInWindow
        val density = ui.density.density
        val x = origin[0] + visible.left + EDGE_DP * density
        val low = origin[1] + visible.bottom - EDGE_DP * density
        val high = low - DRAG_DP * density
        assertTrue("prerequisite: the drag fits inside the viewport's visible part ($visible)",
            high >= origin[1] + visible.top + EDGE_DP * density)
        val (from, to) = if (up) low to high else high to low
        val down = SystemClock.uptimeMillis()
        motion(down, down, MotionEvent.ACTION_DOWN, x, from)
        for (step in 1..STEPS) motion(down, down + step * FRAME_MS, MotionEvent.ACTION_MOVE, x,
            from + (to - from) * step / STEPS)
        val still = down + STEPS * FRAME_MS + REST_MS
        motion(down, still, MotionEvent.ACTION_MOVE, x, to)
        motion(down, still, MotionEvent.ACTION_UP, x, to)
        instrumentation.waitForIdleSync()
        ui.waitForIdle()
    }

    private fun motion(down: Long, at: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(down, at, action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            assertTrue("prerequisite: Android took the drag's event",
                instrumentation.uiAutomation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }

    companion object {
        const val EDGE_DP = 7f
        const val DRAG_DP = 24f
        const val STEPS = 6
        const val FRAME_MS = 16L
        const val REST_MS = 150L
    }
}
