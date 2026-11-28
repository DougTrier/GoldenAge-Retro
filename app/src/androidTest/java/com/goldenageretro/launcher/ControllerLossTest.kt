/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.ParcelFileDescriptor
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.ThemeResolver
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-03, IA-20.
/**
 * A controller lost while a button is held (SUSTAINED-ABUSE-CONTRACT.md AV-14; INV-321, INV-19). A real virtual gamepad
 * is made with Android's own `uinput` tool, so the key comes through Android's input pipeline from a registered device
 * and the removal is Android's own: the pad holds A, then is unplugged mid-hold. RetroArch #16709 is the failure this
 * guards against: a disconnect mid-press left the button held.
 */
@RunWith(AndroidJUnit4::class)
class ControllerLossTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val confirmed = AtomicInteger()
    private val pressed = AtomicInteger()

    /** A virtual gamepad; closing it unplugs it (the tool ends at end of input and Android removes the device). */
    private class Pad : AutoCloseable {
        private val streams = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommandRw("uinput -")
        private val input: OutputStream = ParcelFileDescriptor.AutoCloseOutputStream(streams[1])
        private val output = ParcelFileDescriptor.AutoCloseInputStream(streams[0])

        init {
            // EV_KEY (1) with the gamepad buttons, so Android classes it as a gamepad and maps BTN_A to BUTTON_A.
            send("""{"id":1,"command":"register","name":"$NAME","vid":6353,"pid":17,"bus":"usb",""" +
                """"configuration":[{"type":100,"data":[1]},{"type":101,"data":[$BTN_A,$BTN_B,$BTN_X,$BTN_Y]}]}""")
            // Ready when Android lists it, never after a guessed wait: a key sent before that is lost (seen on the Flip 2).
            val until = android.os.SystemClock.uptimeMillis() + REGISTER_MS
            while (android.view.InputDevice.getDeviceIds().none { android.view.InputDevice.getDevice(it)?.name == NAME } &&
                android.os.SystemClock.uptimeMillis() < until) Thread.sleep(20)
            check(android.view.InputDevice.getDeviceIds().any { android.view.InputDevice.getDevice(it)?.name == NAME }) { "the pad was never added" }
            Thread.sleep(SETTLE_AFTER_ADD_MS)
        }

        fun key(code: Int, down: Boolean) = send("""{"id":1,"command":"inject","events":[1,$code,${if (down) 1 else 0},0,0,0]}""")

        private fun send(json: String) { input.write((json + "\n").toByteArray()); input.flush() }

        override fun close() { runCatching { input.close() }; runCatching { output.close() }; Thread.sleep(REMOVE_MS) }
    }

    private fun supported(): Boolean =
        ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("ls /system/bin/uinput")).use { it.readBytes().toString(Charsets.UTF_8) }.contains("uinput")

    /** A handheld's screen timing out mid-run sends keys nowhere (seen on the Flip 2): kept on while a test runs. */
    @org.junit.Before fun keepTheScreenOnWhileTesting() {
        ui.activityRule.scenario.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    /** Every key event that reaches the content, in order, with Android's cancelled mark; checked by each test. */
    private val seen = java.util.Collections.synchronizedList(mutableListOf<String>())

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        ui.activityRule.scenario.onActivity { it.setContent {
            Column(Modifier.onPreviewKeyEvent { e ->
                seen += "${e.type} ${e.nativeKeyEvent.keyCode}${if (e.nativeKeyEvent.isCanceled) " cancelled" else ""}" +
                    "${if (e.nativeKeyEvent.flags and android.view.KeyEvent.FLAG_FALLBACK != 0) " fallback" else ""} r${e.nativeKeyEvent.repeatCount}" +
                    " dev${e.nativeKeyEvent.deviceId} src${Integer.toHexString(e.nativeKeyEvent.source)} held${e.nativeKeyEvent.eventTime - e.nativeKeyEvent.downTime}"; false
            }) { content() }
        } }
        ui.waitForIdle()
    }

    /**
     * Presses [code] down on [pad] and waits until the window has seen it; a newly added device can take a while. The key
     * that arrives must be the one pressed (A arrives as the confirm key, centre), so a layout Goldenage learned for this
     * pad in an earlier run (X and Y swapped, INV-179) is named, never mistaken for a pass or a failure.
     */
    private fun downAndArrive(pad: Pad, code: Int) {
        pad.key(code, true)
        val until = android.os.SystemClock.uptimeMillis() + ARRIVE_MS
        while (seen.none { it.startsWith("KeyDown") } && android.os.SystemClock.uptimeMillis() < until) Thread.sleep(20)
        assertTrue("the pad's key never reached the window: $seen", seen.any { it.startsWith("KeyDown") })
        val expected = when (code) { BTN_A -> android.view.KeyEvent.KEYCODE_DPAD_CENTER; BTN_X -> android.view.KeyEvent.KEYCODE_BUTTON_X
            else -> android.view.KeyEvent.KEYCODE_BUTTON_Y }
        assertTrue("the pad's key arrived as another key (a learned layout from an earlier run?): $seen",
            seen.first { it.startsWith("KeyDown") }.startsWith("KeyDown $expected "))
    }

    /**
     * Holds [code] on a new pad until the window has seen it go down, then unplugs the pad with it still held. A pad
     * Goldenage has not met is asked "Press the button marked Y" on its first X or Y (INV-179) and that press is the
     * answer, so [answerYFirst] presses Y once first, as a person would; on a pad already learned it is an ordinary Y.
     */
    private fun holdThenUnplug(code: Int, answerYFirst: Boolean = false) {
        Pad().use { pad ->
            if (answerYFirst) { pad.key(BTN_Y, true); Thread.sleep(80); pad.key(BTN_Y, false); Thread.sleep(500); ui.waitForIdle(); seen.clear() }
            downAndArrive(pad, code)
            Thread.sleep(HELD_MS)
        }
        ui.waitForIdle()
    }

    @Test fun unpluggingAPadMidHoldNeverClearsTheLibrary() {
        assumeTrue("needs Android's uinput tool", supported())
        show { HoldToConfirm("Hold to clear", theme, clock = { ui.mainClock.currentTime }) { confirmed.incrementAndGet() } }
        ui.onNodeWithText("Hold to clear").performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()
        holdThenUnplug(BTN_A)
        runHoldClock()
        assertEquals("a pad lost mid-hold completed the hold; events $seen", 0, confirmed.get())
    }

    /**
     * The control for the two hold tests: the same pad holding A for the whole two seconds does clear, so "never
     * cleared" above means the hold ended, not that it never started.
     */
    @Test fun aFullHoldFromThePadClears() {
        assumeTrue("needs Android's uinput tool", supported())
        show { HoldToConfirm("Hold to clear", theme, clock = { ui.mainClock.currentTime }) { confirmed.incrementAndGet() } }
        ui.onNodeWithText("Hold to clear").performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()
        Pad().use { pad ->
            downAndArrive(pad, BTN_A)
            Thread.sleep(HOLD_MILLIS + SLACK_MS)
            runHoldClock()
            assertEquals("a full hold from the pad did not clear; events $seen", 1, confirmed.get())
            pad.key(BTN_A, false)
            Thread.sleep(ControllerPress.SETTLE_MS + SLACK_MS)
        }
    }

    /** The hold's loop runs on Compose's frame clock, which a sleeping test thread does not move: move it past the hold. */
    private fun runHoldClock() {
        repeat(((HOLD_MILLIS + SLACK_MS) / 16).toInt()) { ui.mainClock.advanceTimeBy(16) }
        ui.waitForIdle()
    }

    @Test fun unpluggingAPadMidPressNeverPressesTheFocusedButton() {
        assumeTrue("needs Android's uinput tool", supported())
        show { BasicText("Always", Modifier.testTag("always").clickable { pressed.incrementAndGet() }) }
        ui.onNodeWithTag("always").performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()
        holdThenUnplug(BTN_A)
        assertEquals("a pad lost mid-press pressed the focused button; events $seen", 0, pressed.get())
    }

    /** X held on a game row opens "Play with…" on its release; a pad unplugged mid-hold must not open it. */
    @Test fun unpluggingAPadMidHoldNeverOpensPlayWith() {
        assumeTrue("needs Android's uinput tool", supported())
        show { InsetRow(theme, onClick = {}, onMore = { pressed.incrementAndGet() }) { BasicText("Game row") } }
        ui.onNodeWithText("Game row").performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()
        holdThenUnplug(BTN_X, answerYFirst = true)
        assertEquals("a pad lost mid-hold opened Play with…; events $seen", 0, pressed.get())
    }

    /** A release Android marks as cancelled (the window losing focus mid-press) never presses the focused button. */
    @Test fun aCancelledReleaseNeverPresses() {
        show { BasicText("Always", Modifier.testTag("always").clickable { pressed.incrementAndGet() }) }
        ui.onNodeWithTag("always").performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (code in listOf(android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_BUTTON_A)) {
            val down = android.os.SystemClock.uptimeMillis()
            instrumentation.sendKeySync(android.view.KeyEvent(down, down, android.view.KeyEvent.ACTION_DOWN, code, 0))
            instrumentation.sendKeySync(android.view.KeyEvent(down, down + 300, android.view.KeyEvent.ACTION_UP, code, 0, 0,
                android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, android.view.KeyEvent.FLAG_CANCELED))
            ui.waitForIdle()
        }
        assertEquals("a cancelled release pressed the focused button; events $seen", 0, pressed.get())
    }

    /**
     * The withheld release still ends a hold: A held on Clear games database, then Android cancels the release (the
     * window losing focus); the hold must end at once, never complete two seconds later.
     */
    @Test fun aCancelledReleaseEndsAHoldWithoutConfirming() {
        show { HoldToConfirm("Hold to clear", theme, clock = { ui.mainClock.currentTime }) { confirmed.incrementAndGet() } }
        ui.onNodeWithText("Hold to clear").performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val down = android.os.SystemClock.uptimeMillis()
        instrumentation.sendKeySync(android.view.KeyEvent(down, down, android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_BUTTON_A, 0))
        Thread.sleep(HELD_MS)
        instrumentation.sendKeySync(android.view.KeyEvent(down, down + HELD_MS, android.view.KeyEvent.ACTION_UP,
            android.view.KeyEvent.KEYCODE_BUTTON_A, 0, 0, android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, android.view.KeyEvent.FLAG_CANCELED))
        Thread.sleep(HOLD_MILLIS + SLACK_MS)
        runHoldClock()
        assertEquals("a hold whose release was cancelled went on to clear; events $seen", 0, confirmed.get())
    }

    /** Holding A on a button presses nothing while it is held; letting go presses it once (found: it pressed mid-hold). */
    @Test fun aHeldAPressesOnlyWhenLetGo() {
        assumeTrue("needs Android's uinput tool", supported())
        show { BasicText("Always", Modifier.testTag("always").clickable { pressed.incrementAndGet() }) }
        ui.onNodeWithTag("always").performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()
        Pad().use { pad ->
            downAndArrive(pad, BTN_A)
            Thread.sleep(LONG_HOLD_MS)
            ui.waitForIdle()
            assertEquals("A pressed the button while still held; events $seen", 0, pressed.get())
            pad.key(BTN_A, false)
            Thread.sleep(ControllerPress.SETTLE_MS + SLACK_MS)
            ui.waitForIdle()
            assertEquals("letting A go did not press once; events $seen", 1, pressed.get())
        }
    }

    /** The control: a whole press from the same pad presses once, so the pad reaches the window at all. */
    @Test fun aWholePressFromThePadPressesOnce() {
        assumeTrue("needs Android's uinput tool", supported())
        show { BasicText("Always", Modifier.testTag("always").clickable { pressed.incrementAndGet() }) }
        ui.onNodeWithTag("always").performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()
        Pad().use { pad ->
            downAndArrive(pad, BTN_A); pad.key(BTN_A, false); Thread.sleep(ControllerPress.SETTLE_MS + SLACK_MS)
        }
        ui.waitForIdle()
        assertEquals("the pad's press did not reach the window; events $seen", 1, pressed.get())
    }

    private companion object {
        const val BTN_A = 304
        const val BTN_B = 305
        const val BTN_X = 307
        const val BTN_Y = 308
        const val NAME = "Goldenage test pad 2"
        const val REGISTER_MS = 10_000L
        const val SETTLE_AFTER_ADD_MS = 300L
        const val REMOVE_MS = 1_000L
        const val HELD_MS = 400L
        const val SLACK_MS = 1_000L
        const val ARRIVE_MS = 5_000L
        const val LONG_HOLD_MS = 1_500L
    }
}
