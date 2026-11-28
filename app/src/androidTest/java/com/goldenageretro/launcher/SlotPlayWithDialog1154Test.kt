/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-841 on screen (the Thor, 2026-11-05): the slot machine's chooser draws the Verify cores row its note names, and
 * Close answers a real finger touch every time (one Close touch there did nothing; the next, reopened, worked).
 */
@RunWith(AndroidJUnit4::class)
class SlotPlayWithDialog1154Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val game = ReelGame("00000000-0000-0000-0000-000000000002", "All-Star Baseball 2001 (USA)", "nintendo-64", 1L)
    private val snapshot = LaunchChoiceSnapshot(UUID.fromString("00000000-0000-0000-0000-000000000001"), 1L, game.id,
        "nintendo-64", UUID.fromString("00000000-0000-0000-0000-000000000003"), 1L,
        LaunchPreference(null, null, null, 1L), LaunchPreference(null, null, null, 1L))
    private val request = RetroArchCoreAccessRequest("com.retroarch.ra32", "RetroArch (32-bit)", "test.provider",
        "/data/user/0/com.retroarch.ra32", "f".repeat(64), Uri.parse("content://test.provider/document/cores"))
    private val choices = RouteChoices(snapshot, listOf(
        RouteOption("route_m64", "M64Plus FZ", current = false, fingerprint = "a".repeat(64)),
        RouteOption("route_ra", "RetroArch (AArch64) · mupen64plus_next_gles3", current = false, fingerprint = "b".repeat(64))),
        RouteChoiceReason.Unchosen, coreInventoryUnknown = true, coreAccessRequests = listOf(request),
        unknownCoresIn = listOf("RetroArch (32-bit)"))
    private var sheet by mutableStateOf<SlotPlayWith?>(null)
    private var closes = 0
    private var verified = 0

    @Before fun proofOnly() = assertEquals("com.goldenageretro.launcher.proof", ui.activity.packageName)

    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    private fun open() {
        ui.runOnIdle { sheet = SlotPlayWith(game, choices) }
        ui.waitUntil(10_000) { shown(context.getString(R.string.view_close)) }
    }

    private fun shown(text: String) = ui.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** One real finger touch (down, then up 80 ms later) at the centre of the node showing [text], on the screen. */
    private fun touch(text: String) {
        // Brought into view first, as a person scrolls to a row before touching it: on the Thor the Verify cores row lay
        // below the chooser's visible part, so a touch at its centre landed outside the dialog (QA-01.08, 2026-11-06).
        val inScroller = ui.onAllNodes(hasText(text) and hasAnyAncestor(hasScrollAction()), useUnmergedTree = true)
        if (inScroller.fetchSemanticsNodes().isNotEmpty()) inScroller.onFirst().performScrollTo()
        ui.waitForIdle()
        val node = ui.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().first()
        val centre = node.positionOnScreen.let { it.x + node.size.width / 2f to it.y + node.size.height / 2f }
        val down = SystemClock.uptimeMillis()
        fun event(action: Int, at: Long) = MotionEvent.obtain(down, at, action, centre.first, centre.second, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        instrumentation.uiAutomation.injectInputEvent(event(MotionEvent.ACTION_DOWN, down), true)
        SystemClock.sleep(80)
        instrumentation.uiAutomation.injectInputEvent(event(MotionEvent.ACTION_UP, SystemClock.uptimeMillis()), true)
        ui.waitForIdle()
    }

    private fun render() {
        ui.activityRule.scenario.onActivity { it.setContent {
            sheet?.let { shown ->
                SlotPlayWithDialog(theme, "All-Star Baseball 2001", shown, onPick = { _, _ -> }, onConfirm = { },
                    onScope = { _, _ -> }, onAsk = { }, onRetryRead = { },
                    onCoreAccess = { if (it === shown.token) { verified++; sheet = null } },
                    onClose = { closes++; sheet = null })
            }
        } }
        ui.waitForIdle()
        assertTrue("the activity is drawn", ui.onAllNodes(isRoot()).fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun theNoteNamesVerifyCoresAndItsRowIsThere() {
        render(); open()
        assertTrue("the note offers Verify cores", shown(context.getString(R.string.emulator1049_cores_unchecked,
            "RetroArch (32-bit)")))
        assertTrue("the row the note names is drawn", shown(context.getString(R.string.emulator281_verify_cores)))
        touch(context.getString(R.string.emulator281_verify_cores))
        ui.waitUntil(5_000) { verified == 1 }
    }

    @Test fun closeAnswersARealTouchEveryTime() {
        render()
        repeat(5) { round ->
            open()
            touch(context.getString(R.string.view_close))
            ui.waitUntil(5_000) { closes == round + 1 }
            assertTrue("round ${round + 1}: the chooser is gone", !shown(context.getString(R.string.view_close)))
        }
    }
}
