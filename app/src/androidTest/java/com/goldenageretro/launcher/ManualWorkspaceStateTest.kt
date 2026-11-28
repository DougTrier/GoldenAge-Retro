/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualReadingShellFixture.Companion.MANUAL
import com.goldenageretro.launcher.ManualReadingShellFixture.Companion.MANUAL_TITLE
import com.goldenageretro.launcher.ManualReadingShellFixture.Companion.SETTINGS_MESSAGE
import com.goldenageretro.launcher.ManualReadingShellFixture.Companion.SETTINGS_PANE
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-25.
/**
 * The compact workspace's remembered choice after its move into ManualWorkspacePanels (baseline 180C3; INV-21/96/
 * 127/131), on the actual activity and its real recreation. The Settings pane chosen by the switch is still shown
 * after recreation, and the switch still brings the Manual back. A bundle saved by an earlier build is a documented
 * migration gap, not tested here: no cross-build restore is claimed.
 */
@RunWith(AndroidJUnit4::class)
class ManualWorkspaceStateTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val shell = ManualReadingShellFixture(ui)

    /** A behaviour under test that arrives asynchronously, given a bounded time. */
    private fun expect(what: String, condition: () -> Boolean) {
        val met = try {
            ui.waitUntil(WAIT_MS) { condition() }
            true
        } catch (_: ComposeTimeoutException) { false }
        assertTrue("$what within $WAIT_MS ms", met)
    }

    // 01
    @Test fun theChosenSettingsPaneIsStillShownAfterRecreation() {
        shell.openManual()
        shell.assertProfile()
        shell.button(SETTINGS_PANE).performScrollTo().performClick()
        shell.await("the switch shows Settings") { shell.drawn(SETTINGS_MESSAGE) }
        ui.activityRule.scenario.recreate()
        expect("the Settings pane is still shown after recreation") { shell.drawn(SETTINGS_MESSAGE) }
        assertFalse("the Manual is not shown in its place", shell.drawn(MANUAL_TITLE))
        shell.button(MANUAL).performScrollTo().performClick()
        expect("the switch still brings the Manual back") { shell.drawn(MANUAL_TITLE) }
        assertFalse("and Settings is gone", shell.drawn(SETTINGS_MESSAGE))
    }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
