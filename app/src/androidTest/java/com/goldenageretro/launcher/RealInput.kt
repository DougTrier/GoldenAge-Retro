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
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * A person's real input through Android's own input pipeline (baseline 182; INV-307/329): a finger press and release
 * injected by `UiAutomation` at a node's place on the screen, physical keys injected with a gamepad source for gamepad
 * buttons and a keyboard source otherwise (the AttackInputTest pattern), and words as key presses
 * (`Instrumentation.sendStringSync`). Never a semantic click, semantic text input or an `InputMethodManager` call. A
 * D-pad route moves only by real keys, bounded, toward the target's measured place; it never requests focus. Each
 * action is marked on the [timeline] first. Keyboard checks read Android's own window insets.
 */
internal class RealInput(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val timeline: ImeTimeline,
) {
    init {
        FrontWindow.watch()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var priorTouchMode: Boolean? = null

    /** Attaches the timeline to the activity now in front, on its main thread. */
    fun attach() = ui.activityRule.scenario.onActivity { timeline.attachTo(it) }

    /** Retires the timeline's listeners on the main thread. */
    fun retire() = instrumentation.runOnMainSync { timeline.retire() }

    fun windowFocused(): Boolean = ui.runOnUiThread { ui.activity.hasWindowFocus() }

    /** Whether Android shows the on-screen keyboard over the window now. */
    fun keyboardUp(): Boolean = ui.runOnUiThread { ImeTimeline.imeVisible(ui.activity.window.decorView) }

    private fun inTouchMode(): Boolean = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }

    /** A prerequisite given a bounded time; its failure is never the case's result. */
    fun await(what: String, millis: Long = WAIT_MS, condition: () -> Boolean) =
        assertTrue("prerequisite: $what within $millis ms", within(millis, condition))

    private fun within(millis: Long, condition: () -> Boolean) = try {
        ui.waitUntil(millis) { condition() }
        true
    } catch (_: ComposeTimeoutException) {
        false
    }

    /**
     * Before every raw action (182C1): the current activity is in front, its window focused on the display injected
     * input lands on ([FrontWindow], baseline 555; awaited, never requested), and the timeline is a whole account of
     * that activity.
     */
    fun ready(what: String) {
        FrontWindow.require(ui.activity, what)
        assertComplete()
    }

    /** A recreation watched across: the mark before it and the old and new activities' identities. */
    data class Recreation(val from: Int, val old: Int, val new: Int)

    /**
     * A real recreation (182C1): a mark before it, the timeline following the new activity from its post-create,
     * before its window's first layout; the new activity proven to be another one and watched completely.
     */
    fun recreate(): Recreation {
        var before: Activity? = null
        ui.activityRule.scenario.onActivity { before = it }
        val previous = checkNotNull(before)
        val from = timeline.mark("recreating activity ${ImeTimeline.identity(previous)}")
        timeline.followNext(previous.application, previous)
        ui.activityRule.scenario.recreate()
        var after: Activity? = null
        ui.activityRule.scenario.onActivity { after = it }
        val current = checkNotNull(after)
        assertTrue("prerequisite: a new activity replaced the old one", current !== previous)
        assertComplete()
        val at = Recreation(from, ImeTimeline.identity(previous), ImeTimeline.identity(current))
        assertTrue("prerequisite: the old and new activities have distinct timeline identities", at.old != at.new)
        return at
    }

    /** The recreated window showed no keyboard of its own; an unresolvable transition is BLOCKED, not a pass. */
    fun assertNoKeyboardInTheNewWindow(at: Recreation) {
        val seen = timeline.transition(at.from, at.old, at.new)
        assertTrue("prerequisite BLOCKED: the recreated activity's window gave no keyboard reading ($seen)",
            seen != ImeTimeline.Transition.NOT_OBSERVED && seen != ImeTimeline.Transition.NO_READING)
        assertTrue("prerequisite BLOCKED: passive observation cannot tell the old keyboard closing from the new " +
            "activity's own opening across the recreation", seen != ImeTimeline.Transition.UNRESOLVED_CARRIED)
        assertEquals("the recreated activity's window showed no keyboard", ImeTimeline.Transition.NONE_SHOWN, seen)
    }

    /** One finger press and release at the middle of [node]'s visible bounds; returns its timeline position. */
    fun touch(node: SemanticsNode, what: String): Int {
        ready("touching $what")
        val origin = IntArray(2)
        ui.runOnUiThread { ui.activity.window.decorView.getLocationOnScreen(origin) }
        val middle = node.boundsInWindow.center
        val x = origin[0] + middle.x
        val y = origin[1] + middle.y
        val at = timeline.mark("raw touch on $what at ${x.toInt()},${y.toInt()}")
        val down = SystemClock.uptimeMillis()
        touchEvent(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0))
        touchEvent(MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0))
        settle()
        return at
    }

    /** One physical key pressed and let go; returns its timeline position. */
    fun press(code: Int, what: String): Int {
        ready(what)
        val at = timeline.mark("raw key ${KeyEvent.keyCodeToString(code)} ($what)")
        val source = if (KeyEvent.isGamepadButton(code)) InputDevice.SOURCE_GAMEPAD else InputDevice.SOURCE_KEYBOARD
        val down = SystemClock.uptimeMillis()
        keyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, source))
        keyEvent(KeyEvent(down, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, source))
        settle()
        return at
    }

    /** [words] as key presses into whatever holds focus. */
    fun type(words: String) {
        ready("typing '$words'")
        timeline.mark("raw keys '$words'")
        instrumentation.sendStringSync(words)
        settle()
    }

    private fun touchEvent(event: MotionEvent) {
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            check(instrumentation.uiAutomation.injectInputEvent(event, true)) { "prerequisite: Android took the touch" }
        } finally {
            event.recycle()
        }
    }

    private fun keyEvent(event: KeyEvent) =
        check(instrumentation.uiAutomation.injectInputEvent(event, true)) { "prerequisite: Android took the key" }

    private fun settle() {
        instrumentation.waitForIdleSync()
        ui.waitForIdle()
    }

    /** Out of touch mode by the baseline 173 route: the activity in front, then one real D-pad key. */
    fun leaveTouchMode() {
        FrontWindow.require(ui.activity, "leaving touch mode")
        priorTouchMode = inTouchMode()
        instrumentation.setInTouchMode(false)
        instrumentation.waitForIdleSync()
        press(KeyEvent.KEYCODE_DPAD_RIGHT, "leaving touch mode")
        assertFalse("prerequisite: the window has left touch mode", inTouchMode())
    }

    fun restoreTouchMode() {
        priorTouchMode?.let {
            instrumentation.setInTouchMode(it)
            instrumentation.waitForIdleSync()
        }
    }

    fun focused(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Focused) == true

    /** The innermost node holding focus now, if any. */
    fun focusedNode(): SemanticsNode? = ui.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
        .fetchSemanticsNodes().minByOrNull { it.size.width.toLong() * it.size.height }

    /**
     * Real D-pad moves toward [target]'s measured place, at most [MAX_PRESSES]; never a focus request. Returns the
     * route's timeline position; whether it arrived is the caller's prerequisite.
     */
    fun reach(target: () -> SemanticsNode, what: String): Int {
        val from = timeline.mark("passive D-pad route toward $what")
        var presses = 0
        while (!focused(target()) && presses < MAX_PRESSES) {
            press(direction(focusedNode(), target()), "toward $what")
            presses++
        }
        return from
    }

    private fun direction(from: SemanticsNode?, to: SemanticsNode): Int {
        val there = to.boundsInWindow
        val here = from?.boundsInWindow ?: return KeyEvent.KEYCODE_DPAD_DOWN
        return when {
            there.bottom <= here.top -> KeyEvent.KEYCODE_DPAD_UP
            there.top >= here.bottom -> KeyEvent.KEYCODE_DPAD_DOWN
            there.right <= here.left -> KeyEvent.KEYCODE_DPAD_LEFT
            else -> KeyEvent.KEYCODE_DPAD_RIGHT
        }
    }

    /** The timeline is a whole account of the activity now in front: anything else is unresolved, never a pass. */
    fun assertComplete() = assertEquals("prerequisite: the timeline is a whole account (not missing, stale or " +
        "overflowed)", ImeTimeline.Verdict.COMPLETE, timeline.verdict(ui.activity))

    /** [what] opened the keyboard, it stayed shown for [QUIET_MS], and it opened exactly once after [from]. */
    fun assertOpensOnce(what: String, from: Int) {
        assertTrue("$what opens the keyboard within $WAIT_MS ms", within(WAIT_MS) { keyboardUp() })
        assertFalse("$what: the keyboard stays shown for $QUIET_MS ms", within(QUIET_MS) { !keyboardUp() })
        assertComplete()
        assertTrue("prerequisite: the timeline observed the keyboard opening", timeline.openings(from) >= 1)
        assertEquals("$what: the keyboard opened exactly once", 1, timeline.openings(from))
    }

    /** [what] closed the keyboard within the bound. */
    /** [what] holds within [millis]: the case's own assertion (not a prerequisite) for a state the app settles into. */
    fun assertWithin(what: String, millis: Long, condition: () -> Boolean) =
        assertTrue("$what within $millis ms", within(millis, condition))

    fun assertCloses(what: String) =
        assertTrue("$what closes the keyboard within $WAIT_MS ms", within(WAIT_MS) { !keyboardUp() })

    /** The keyboard stays closed for [QUIET_MS], and no opening was observed after [from] (a bounded observation). */
    fun assertStaysClosed(what: String, from: Int) {
        assertFalse("$what: the keyboard stays closed for $QUIET_MS ms", within(QUIET_MS) { keyboardUp() })
        assertComplete()
        assertEquals("$what: no keyboard opening was observed", 0, timeline.openings(from))
    }

    /** The field named [fieldName]'s typed words. */
    fun words(fieldName: String): String = ui.onNode(hasContentDescription(fieldName), useUnmergedTree = true)
        .fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    fun fields(fieldName: String): Int =
        ui.onAllNodes(hasContentDescription(fieldName), useUnmergedTree = true).fetchSemanticsNodes().size

    /** The moment, for a diagnosis: the field, its focus and words, the focused node, window focus and the keyboard. */
    fun describe(fieldName: String): String = runCatching {
        val all = ui.onAllNodes(hasContentDescription(fieldName), useUnmergedTree = true).fetchSemanticsNodes()
        val field = all.firstOrNull()
        val words = field?.config?.getOrNull(SemanticsProperties.EditableText)?.text
        "fields ${all.size}, field ${field?.id} focused ${field?.let(::focused)} words '$words' bounds " +
            "${field?.boundsInWindow}, focused node ${focusedNode()?.id}, window focus ${windowFocused()}, " +
            ui.runOnUiThread { ImeTimeline.imeState(ui.activity.window.decorView) }
    }.getOrElse { "the moment could not be read (${it.javaClass.simpleName}: ${it.message})" }

    companion object {
        const val WAIT_MS = 20_000L
        const val QUIET_MS = 2_000L
        const val MAX_PRESSES = 12
    }
}
