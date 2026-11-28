/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.Surface
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T127 "cutouts" (DISPLAY-TEST-MAPPING.md, IMPLEMENTATION-BASELINE-547; INV-127, INV-44): with a display cutout, every
 * control a person can press or type into on Library, Settings and Arrange your screens lies inside the safe area, in
 * portrait and in both landscapes, where the cutout moves to a side no status bar covers. Android's own cutout emulation
 * overlay (developer options, "Simulate a display with a cutout") provides the cutout, and the rotation is set through
 * Android's user rotation. Both are display overrides of a disposable emulator only, when Root passes
 * [DISPLAY_ARGUMENT]; a missing authority fails as a prerequisite, never a skip, and the prior cutout overlay and
 * rotation settings are restored in finally and verified, as DisplayDensityIdentityTest does for its density.
 *
 * A control's visible part (its bounds as its window clips them) is what must stay inside the safe area: a control
 * scrolled partly out of its list is clipped by the list, which lies inside; a control cut short by its own container is
 * a fitting test's concern (INV-44, INV-51), not this one.
 */
@RunWith(AndroidJUnit4::class)
class DisplayCutoutSafeAreaTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    /** The cutout emulation overlays Android lists, each with whether it is enabled. */
    private fun cutoutOverlays(): Map<String, Boolean> = Regex("\\[([x ])\\]\\s+(${Regex.escape(CUTOUT_PREFIX)}[A-Za-z0-9_.]+)")
        .findAll(shell("cmd overlay list")).associate { it.groupValues[2] to (it.groupValues[1] == "x") }

    private fun enabledCutouts() = cutoutOverlays().filterValues { it }.keys

    /** A system setting's value, or null when it is not set. */
    private fun setting(name: String): String? = shell("settings get system $name").trim().takeUnless { it == "null" || it.isEmpty() }

    private fun restoreSetting(name: String, value: String?) {
        shell(if (value == null) "settings delete system $name" else "settings put system $name $value")
    }

    private fun text(id: Int) = context.getString(id)
    private fun shown(id: Int) = ui.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty()
    private fun tap(id: Int) {
        ui.onAllNodesWithText(text(id)).filter(hasClickAction()).onFirst().scrollIfNeeded().performTouchInput { down(center); up() }
        ui.waitForIdle()
    }

    /** Waits until the live activity shows [rotation] with the emulated cutout on its screen. */
    private fun rotate(rotation: Int) {
        shell("settings put system user_rotation $rotation")
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!ui.activity.let { it.display?.rotation == rotation && it.display?.cutout?.boundingRects?.isNotEmpty() == true }) {
            check(SystemClock.elapsedRealtime() < deadline) { "Environment: rotation $rotation with the cutout did not settle within 20 s" }
            SystemClock.sleep(100)
        }
        ui.waitForIdle()
    }

    /** The safe area of the screen in its current rotation, and the cutout's own areas, both in screen pixels. */
    private fun safeArea(): Pair<Rect, List<Rect>> {
        val activity = ui.activity
        val cutout = checkNotNull(activity.display?.cutout) { "the emulated cutout is on the screen" }
        val screen = Rect(activity.windowManager.maximumWindowMetrics.bounds)
        val safe = Rect(screen.left + cutout.safeInsetLeft, screen.top + cutout.safeInsetTop,
            screen.right - cutout.safeInsetRight, screen.bottom - cutout.safeInsetBottom)
        return safe to cutout.boundingRects
    }

    private fun describe(node: SemanticsNode): String = node.config.getOrNull(SemanticsProperties.Text)?.joinToString()
        ?: node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: "node ${node.id}"

    /** Every visible control on the page now shown lies inside the safe area and off the cutout itself. */
    private fun assertControlsInside(where: String) {
        val (safe, cutouts) = safeArea()
        val controls = ui.onAllNodes(hasClickAction() or hasSetTextAction()).fetchSemanticsNodes()
        assertTrue("prerequisite: $where shows controls", controls.isNotEmpty())
        for (node in controls) {
            val clipped = node.boundsInWindow
            if (clipped.width <= 0f || clipped.height <= 0f) continue
            // The window's place on the screen: the same for every node of one window.
            val shift = node.positionOnScreen - node.positionInWindow
            val visible = clipped.translate(shift)
            val box = Rect(visible.left.toInt(), visible.top.toInt(), kotlin.math.ceil(visible.right).toInt(),
                kotlin.math.ceil(visible.bottom).toInt())
            assertTrue("$where: \"${describe(node)}\" at $box is inside the safe area $safe", safe.contains(box))
            assertTrue("$where: \"${describe(node)}\" at $box is off the cutout $cutouts",
                cutouts.none { Rect.intersects(it, box) })
        }
    }

    private fun assertEveryPage(rotation: Int) {
        val at = "rotation $rotation"
        ui.waitUntil(20_000) { shown(R.string.settings) }
        tap(R.string.library)
        assertControlsInside("Library, $at")
        tap(R.string.settings)
        assertControlsInside("Settings, $at")
        selectSettingsCategory(ui, SettingsCategory882.DEVICE)
        tap(R.string.arrange_title)
        ui.waitUntil(10_000) {
            shown(R.string.arrange_look) || shown(R.string.arrange_unavailable) || shown(R.string.arrange_one_screen_only)
        }
        assertControlsInside("Arrange your screens, $at")
    }

    @Test fun everyControlStaysInsideTheSafeAreaWithACutoutInEveryRotation() {
        assertEquals("prerequisite: Root authorizes display override on this disposable emulator ($DISPLAY_ARGUMENT)",
            DISPLAY_AUTHORIZED, InstrumentationRegistry.getArguments().getString(DISPLAY_ARGUMENT))
        assertTrue("prerequisite: an emulator, never a physical device (hardware ${Build.HARDWARE})",
            Build.HARDWARE in EMULATOR_HARDWARE)
        val overlays = cutoutOverlays()
        assertTrue("prerequisite: this emulator image offers Android's tall cutout emulation ($overlays)", TALL in overlays)
        val originalCutouts = enabledCutouts()
        val originalAuto = setting(AUTO_ROTATE)
        val originalRotation = setting(USER_ROTATION)
        var failure: Throwable? = null
        try {
            shell("cmd overlay enable-exclusive --category $TALL")
            shell("settings put system $AUTO_ROTATE 0")
            for (rotation in listOf(Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_270)) {
                rotate(rotation)
                assertEveryPage(rotation)
            }
        } catch (thrown: Throwable) {
            failure = thrown
            throw thrown
        } finally {
            restoreSetting(USER_ROTATION, originalRotation)
            restoreSetting(AUTO_ROTATE, originalAuto)
            val previous = originalCutouts.singleOrNull()
            shell(if (previous != null) "cmd overlay enable-exclusive --category $previous" else "cmd overlay disable $TALL")
            // While this test's UiAutomation is connected Android keeps rotation frozen and thaws it when the connection
            // closes: on API 37 auto-rotate put back to 1 reads 0 until the run ends, then 1 (October 14, read from the
            // shell after the run). So auto-rotate that was on may read off here; the cutout and rotation must be back.
            val original = listOf(originalCutouts, originalAuto, originalRotation)
            fun now(): List<Any?> = listOf(enabledCutouts(),
                setting(AUTO_ROTATE).let { if (originalAuto == "1" && it == "0") originalAuto else it }, setting(USER_ROTATION))
            val deadline = SystemClock.elapsedRealtime() + 10_000
            while (now() != original && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
            val restored = now()
            if (restored != original) {
                val unrestored = AssertionError("the cutout and rotation were not restored: $original, now $restored")
                failure?.addSuppressed(unrestored) ?: throw unrestored
            }
        }
    }

    private companion object {
        const val DISPLAY_ARGUMENT = "goldenageDisplayOverride"
        const val DISPLAY_AUTHORIZED = "avd"
        const val CUTOUT_PREFIX = "com.android.internal.display.cutout.emulation."
        const val TALL = "com.android.internal.display.cutout.emulation.tall"
        const val AUTO_ROTATE = "accelerometer_rotation"
        const val USER_ROTATION = "user_rotation"
        val EMULATOR_HARDWARE = setOf("ranchu", "goldfish")
    }
}
