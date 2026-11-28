/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * Baseline 545: the 302 RETURN display-size change, unchanged, for the owner397 replacement cases: only with Root's
 * explicit `goldenageDisplayOverride` argument on an emulator (a missing authority fails as a prerequisite, never a
 * skip), only the reviewed `wm size` read, override and restore, and the exact prior override (or none) restored and
 * verified in finally, also after a failure.
 */
internal class LibraryFilter397Display(
    private val ui: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>,
    private val chrome: LibraryChromeHarness,
    private val page: LibraryFilter397Harness,
    /** The exact `goldenageDisplayOverride` value the calling class states and Root passes for it. */
    private val authority: String,
) {
    private val automation get() = InstrumentationRegistry.getInstrumentation().uiAutomation

    /** Root's authority, required before anything else in the case: a missing or other value is a prerequisite. */
    fun assertAuthorized() {
        assertEquals("prerequisite: Root authorizes display override on this disposable emulator (goldenageDisplayOverride)",
            authority, InstrumentationRegistry.getArguments().getString("goldenageDisplayOverride"))
        assertTrue("prerequisite: an emulator, never a physical device (hardware ${Build.HARDWARE})",
            Build.HARDWARE in EMULATOR_HARDWARE)
    }

    /** [test] with the display's own narrow (portrait) and wide (landscape) sizes; the prior state is always restored. */
    fun withOverride(test: (narrow: String, wide: String) -> Unit) {
        assertAuthorized()
        val original = displaySize()
        val (w, h) = original.first.split('x').map(String::toInt)
        var failure: Throwable? = null
        try {
            test("${minOf(w, h)}x${maxOf(w, h)}", "${maxOf(w, h)}x${minOf(w, h)}")
        } catch (thrown: Throwable) {
            failure = thrown
            throw thrown
        } finally {
            shell(original.second?.let { "wm size $it" } ?: "wm size reset")
            val restored = displaySize()
            if (restored != original) {
                val unrestored = AssertionError("the display was not restored: $original, now $restored")
                failure?.addSuppressed(unrestored) ?: throw unrestored
            }
        }
    }

    /** Overrides the display to [size] and waits for the live activity to take that shape and settle. */
    fun resize(size: String, wide: Boolean) {
        shell("wm size $size")
        chrome.await("the window is ${if (wide) "wide" else "narrow"} at $size") {
            page.composed {
                val root = ui.onMainRoot().fetchSemanticsNode().size
                if (wide) root.width > root.height else root.height > root.width
            }
        }
        page.settle("at $size")
    }

    /** The root's width in pixels and the configuration's width in dp, read from the live activity. */
    fun width(): Pair<Int, Int> {
        var dp = 0
        ui.activityRule.scenario.onActivity { dp = it.resources.configuration.screenWidthDp }
        return ui.onMainRoot().fetchSemanticsNode().size.width to dp
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    /** `wm size` as Android reports it: the physical size and any override, exactly. */
    private fun displaySize(): Pair<String, String?> {
        val report = shell("wm size")
        val physical = Regex("Physical size: (\\d+x\\d+)").find(report)?.groupValues?.get(1)
        assertTrue("prerequisite: wm size reports a physical size ($report)", physical != null)
        return checkNotNull(physical) to Regex("Override size: (\\d+x\\d+)").find(report)?.groupValues?.get(1)
    }

    private companion object {
        val EMULATOR_HARDWARE = setOf("ranchu", "goldfish")
    }
}
