/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.LibraryChromeHarness.Profile
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The empty library's one action at the wide 960×540 profile (baseline 184; INV-44/49/50/51/129/181/321), the size
 * where an API 30 snapshot showed Add game folders clipped below the content's bottom and API 37 whole. With the
 * bundled default theme on the actual shell and store, the action lies in the footer's own scrolling viewport, which
 * holds no count since owner 399 put a wide page's count beneath the platform list (baseline 581); revealed by that
 * viewport's own scroll it is wholly inside it and on screen, at least the theme's
 * action height and width, its label whole; and the shell's keyboard route lands on it, focused and whole, without
 * acting. A failure reports the action's layout against its viewport, the root and the window (system bars, density,
 * font, API) before anything is put back, with native pixels when `-e nativeCapture true`. It needs a runner profile
 * whose library is empty (a prerequisite, never a result). No product layout is changed by this test.
 */
@RunWith(AndroidJUnit4::class)
class LibraryWideActionTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val shell = LibraryShellFixtures(ui, chrome)
    private val route = LibraryRouteFixtures(ui, chrome)

    private fun assertZeroLibrary() {
        val (total, _, hidden) = chrome.storeState()
        assertTrue("prerequisite: this runner profile's library is empty ($total shown, $hidden hidden)",
            total == 0L && hidden == 0L)
    }

    private fun diagnosed(method: String, block: () -> Unit) = try {
        block()
    } catch (failure: Throwable) {
        LibraryFailureProbe.report("the wide action", method, "W960", ui, chrome, failure) {
            LibraryFailureProbe.geometry(ui, chrome, ADD)
        }
        throw failure
    }

    // 01
    @Test fun atWide960TheZeroLibraryActionIsWholeInItsOwnViewport() {
        assertZeroLibrary()
        chrome.show(Profile.W960)
        diagnosed("atWide960TheZeroLibraryActionIsWholeInItsOwnViewport") {
            shell.assertInWideFooterViewport(route.offered(ADD), ZERO_SHOWN, "'$ADD'")
            shell.assertWholeActivation(route.offered(ADD), "'$ADD'")
            chrome.assertWhole(ADD)
            chrome.assertNothingDispatched("after revealing '$ADD'")
        }
    }

    // 02
    @Test fun atWide960TheKeyboardRouteReachesTheActionWhole() {
        assertZeroLibrary()
        chrome.show(Profile.W960)
        try {
            // The failure is reported here, before the original touch-mode cleanup below (184 R1).
            diagnosed("atWide960TheKeyboardRouteReachesTheActionWhole") {
                route.assertFocusedByTheRoute(ADD)
                chrome.assertRevealed(route.offered(ADD), "the focused '$ADD'")
            }
        } finally {
            chrome.restoreTouchMode()
        }
    }

    private companion object {
        const val ZERO_SHOWN = "0 of 0 shown"
        const val ADD = "Add game folders"
    }
}
