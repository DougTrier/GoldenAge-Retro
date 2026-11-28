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
import android.os.SystemClock
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-844: a press on a chooser acts once its window is in front. A chooser is drawn and touchable a moment before Android
 * gives its window focus; a press in that moment acts when focus arrives within [FRONT_SETTLE_MS], never while another
 * window holds focus past the settle, and never for a sheet that changed meanwhile. A real second window (a platform
 * dialog) takes focus from this activity's window, as the moment before a chooser's window gains focus does.
 */
@RunWith(AndroidJUnit4::class)
class WhenInFront1158Test {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val acted = AtomicInteger()

    @After fun cancel() = scope.cancel()

    private fun host(): View = ui.activity.window.decorView

    private fun await(what: String, millis: Long, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + millis
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > end) throw AssertionError("$what within $millis ms")
            SystemClock.sleep(20)
        }
    }

    /** A platform dialog over the activity, holding window focus until it is dismissed. */
    private fun cover(): Dialog {
        await("prerequisite: the activity's window has focus", 10_000) { ui.runOnUiThread { host().hasWindowFocus() } }
        val dialog = ui.runOnUiThread { Dialog(ui.activity).also { it.setContentView(View(ui.activity)); it.show() } }
        await("prerequisite: the dialog took focus from the activity's window", 10_000) {
            ui.runOnUiThread { !host().hasWindowFocus() }
        }
        return dialog
    }

    private fun press(current: () -> Boolean = { true }) =
        ui.runOnUiThread { scope.whenInFront(host(), current) { acted.incrementAndGet() } }

    @Test fun aPressBeforeTheWindowHasFocusActsWhenFocusArrivesWithinTheSettle() {
        val dialog = cover()
        press()
        assertEquals("nothing acts while another window holds focus", 0, acted.get())
        ui.runOnUiThread { dialog.dismiss() }
        await("the press acts once the window has focus", FRONT_SETTLE_MS + 1_000) { acted.get() == 1 }
        SystemClock.sleep(FRONT_SETTLE_MS)
        assertEquals("it acts once", 1, acted.get())
    }

    @Test fun aPressOnAWindowThatStaysBehindPastTheSettleNeverActs() {
        val dialog = cover()
        press()
        SystemClock.sleep(FRONT_SETTLE_MS + 300)
        ui.runOnUiThread { dialog.dismiss() }
        await("prerequisite: the window has focus again", 10_000) { ui.runOnUiThread { host().hasWindowFocus() } }
        SystemClock.sleep(300)
        assertEquals("a press past the settle never acts, not even when focus comes later", 0, acted.get())
    }

    @Test fun aPressForASheetThatChangedMeanwhileNeverActs() {
        val dialog = cover()
        press(current = { false })
        ui.runOnUiThread { dialog.dismiss() }
        await("prerequisite: the window has focus again", 10_000) { ui.runOnUiThread { host().hasWindowFocus() } }
        SystemClock.sleep(FRONT_SETTLE_MS)
        assertEquals("a press for a sheet no longer current never acts", 0, acted.get())
    }

    @Test fun aPressOnTheWindowInFrontActsAtOnce() {
        await("prerequisite: the activity's window has focus", 10_000) { ui.runOnUiThread { host().hasWindowFocus() } }
        press()
        assertEquals("a press on the window in front acts at once", 1, acted.get())
    }
}
