/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Rect as ScreenRect
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs
import org.junit.Assert.assertTrue

/**
 * Real reader input for the Manual's reveal cases (baseline 186; INV-20/21/91/96/129/332), through Android's own input
 * pipeline (UiAutomation): finger touches, a mouse wheel, a key, and an accessibility service's scroll action. The page
 * owner's accounting is read frame by frame on the main thread with the test clock paused, never waiting for idle, so
 * a reveal caught in flight stays in flight. Nothing here moves focus, the keyboard or the page by itself.
 */
internal class ManualRevealInput(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val reading: () -> ManualReading?,
) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /**
     * One moment of the page owner's accounting (scroll-value units), whether any scroll is in progress, and whether
     * the page itself is still shown (its viewport attached).
     */
    /** [held]: the page's movement keeping the text still as captions above it change (baseline 546), the app's own. */
    data class Frame(val value: Int, val own: Float, val reader: Float, val moves: Int, val revealing: Int,
        val reveals: Int, val last: ManualReading.Reveal?, val scrolling: Boolean, val pageShown: Boolean,
        val held: Float = 0f)

    fun owner(): ManualReading = checkNotNull(reading()) { "prerequisite: the Manual page is shown" }

    /** The owner's accounting now, read on the main thread without waiting for idle. */
    fun frame(): Frame {
        var seen: Frame? = null
        instrumentation.runOnMainSync {
            val page = owner()
            seen = Frame(page.scroll.value, page.ownRevealed, page.readerScrolled, page.moves, page.revealing,
                page.ownReveals, page.lastReveal, page.scroll.isScrollInProgress, page.viewport?.isAttached == true,
                page.heldStill)
        }
        return checkNotNull(seen)
    }

    /** With the clock paused: a frame at a time, at most [limit], every frame's accounting kept, until [done]. */
    fun frames(limit: Int = FRAMES, done: (Frame) -> Boolean = { false }): List<Frame> {
        val seen = mutableListOf(frame())
        while (seen.size <= limit && !done(seen.last())) {
            ui.mainClock.advanceTimeByFrame()
            seen += frame()
        }
        return seen
    }

    /** Runs [block] with the test clock paused, and lets it run again afterwards on every path. */
    fun <T> paused(block: () -> T): T {
        ui.mainClock.autoAdvance = false
        try {
            return block()
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    /**
     * Every step's movement is wholly the app's own reveal's or the reader's, within a pixel (the scroll value is a
     * whole number); none of it is unaccounted or counted twice.
     */
    fun assertAccounted(what: String, frames: List<Frame>) {
        frames.zipWithNext().forEachIndexed { step, (before, after) ->
            val moved = after.value - before.value
            val own = after.own - before.own
            val reader = after.reader - before.reader
            // October 14: the text held still under a caption that changed above it is the app's own movement too
            // (baseline 546), a third owner beside the field's reveal and the reader; it was missing here.
            val held = after.held - before.held
            assertTrue("$what: step $step moved $moved, the app's own $own plus the reader's $reader plus the text " +
                "held still $held", abs(moved - own - reader - held) <= PIXEL)
        }
    }

    /**
     * From the frame at which the reader's first consumed delta is counted, the app's own reveal moves the page no
     * more, and the reader's movement is counted as movement ([ManualReading.moves]). Returns that frame's index.
     */
    fun assertTheReaderOwnsFromTheFirstDelta(what: String, frames: List<Frame>): Int {
        val first = frames.indexOfFirst { it.reader != frames.first().reader }
        assertTrue("prerequisite BLOCKED unless the reader's $what moved the page within $FRAMES frames", first >= 0)
        val own = frames[first].own
        assertTrue("the app's own reveal moves the page no more once the reader's $what lands",
            frames.drop(first).all { it.own == own })
        assertTrue("the reader's $what is counted as the reader's movement from its first delta",
            frames[first].moves > frames.first().moves)
        return first
    }

    private fun onScreen(node: SemanticsNode): Pair<Float, Float> {
        val origin = IntArray(2)
        ui.runOnUiThread { ui.activity.window.decorView.getLocationOnScreen(origin) }
        val middle = node.boundsInWindow.center
        return (origin[0] + middle.x) to (origin[1] + middle.y)
    }

    private fun inject(event: MotionEvent) {
        try {
            assertTrue("prerequisite: Android took the input",
                instrumentation.uiAutomation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }

    private fun touch(action: Int, x: Float, y: Float, down: Long) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        inject(event)
    }

    /** A real finger tap on [node]. */
    fun tap(node: SemanticsNode) {
        val (x, y) = onScreen(node)
        val down = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, x, y, down)
        touch(MotionEvent.ACTION_UP, x, y, down)
    }

    /** A real finger drag upward from [node]'s middle (the page's value grows), in [STEPS] moves of [STEP_PX]. */
    fun drag(node: SemanticsNode) {
        val (x, y) = onScreen(node)
        val down = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, x, y, down)
        for (step in 1..STEPS) touch(MotionEvent.ACTION_MOVE, x, y - step * STEP_PX, down)
        touch(MotionEvent.ACTION_UP, x, y - STEPS * STEP_PX, down)
    }

    /** A real finger pressed on [node] and moved upward, still held; the function returned lifts it. */
    fun dragHeld(node: SemanticsNode): () -> Unit {
        val (x, y) = onScreen(node)
        val down = SystemClock.uptimeMillis()
        touch(MotionEvent.ACTION_DOWN, x, y, down)
        for (step in 1..STEPS) touch(MotionEvent.ACTION_MOVE, x, y - step * STEP_PX, down)
        return { touch(MotionEvent.ACTION_UP, x, y - STEPS * STEP_PX, down) }
    }

    /** One real mouse-wheel notch toward the page's end, over [node]'s middle. */
    fun wheel(node: SemanticsNode) {
        val (x, y) = onScreen(node)
        val properties = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        }
        val coordinates = MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            setAxisValue(MotionEvent.AXIS_VSCROLL, -1f)
        }
        val now = SystemClock.uptimeMillis()
        inject(MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(properties), arrayOf(coordinates),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0))
    }

    /** One real key press and release, as a keyboard or controller sends it. */
    fun key(code: Int) {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val event = KeyEvent(now, now, action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                InputDevice.SOURCE_KEYBOARD)
            assertTrue("prerequisite: Android took the key", instrumentation.uiAutomation.injectInputEvent(event, true))
        }
    }

    /**
     * One D-pad key pressed and let go as a controller's D-pad sends it (baseline 190 C3), never a keyboard's arrow:
     * attributed to an existing non-virtual input device of this image that supports `SOURCE_DPAD`, with that source,
     * through Android's own input pipeline. Compose's text field moves focus out of itself only for exactly that route
     * (pinned foundation 1.12.1 `interceptDPadAndMoveFocus`); a keyboard-sourced or virtual-device arrow stays in the
     * field as text navigation. With no such device this is BLOCKED, naming every device. Returns the device used. An
     * injected D-pad-sourced event, never claimed as a physical press.
     */
    fun dpad(code: Int): String {
        val devices = InputDevice.getDeviceIds().map { InputDevice.getDevice(it) }.filterNotNull()
        val pad = devices.firstOrNull { !it.isVirtual && it.supportsSource(InputDevice.SOURCE_DPAD) }
        assertTrue("prerequisite BLOCKED unless this image has a non-virtual D-pad input device (" +
            devices.joinToString { "${it.id} '${it.name}' virtual=${it.isVirtual} sources=0x" +
                Integer.toHexString(it.sources) } + ")", pad != null)
        val device = checkNotNull(pad)
        val now = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val event = KeyEvent(now, now, action, code, 0, 0, device.id, 0, 0, InputDevice.SOURCE_DPAD)
            assertTrue("prerequisite: Android took the D-pad key",
                instrumentation.uiAutomation.injectInputEvent(event, true))
        }
        return "${device.id} '${device.name}'"
    }

    /**
     * An accessibility service's real "scroll forward" on the scrolling node holding [node], as TalkBack sends it:
     * through UiAutomation's accessibility connection, never a semantics call inside the test.
     */
    fun accessibilityScroll(node: SemanticsNode) {
        val (x, y) = onScreen(node)
        val root = instrumentation.uiAutomation.rootInActiveWindow
        assertTrue("prerequisite: the window's accessibility tree is readable", root != null)
        val page = scrollingAt(checkNotNull(root), x.toInt(), y.toInt())
        assertTrue("prerequisite: a scrolling node holds the page at ($x, $y)", page != null)
        assertTrue("prerequisite: the accessibility scroll was accepted",
            checkNotNull(page).performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
    }

    /** The innermost scrollable node whose screen bounds hold ([x], [y]); at most [NODES] nodes visited. */
    private fun scrollingAt(root: AccessibilityNodeInfo, x: Int, y: Int): AccessibilityNodeInfo? {
        val queue = ArrayDeque(listOf(root))
        var found: AccessibilityNodeInfo? = null
        var visited = 0
        val bounds = ScreenRect()
        while (queue.isNotEmpty() && visited++ < NODES) {
            val next = queue.removeFirst()
            next.getBoundsInScreen(bounds)
            if (next.isScrollable && bounds.contains(x, y)) found = next
            for (index in 0 until next.childCount) next.getChild(index)?.let { queue += it }
        }
        return found
    }

    companion object {
        const val FRAMES = 40
        const val STEPS = 6
        const val STEP_PX = 40f
        const val NODES = 400
        const val PIXEL = 1f
    }
}
