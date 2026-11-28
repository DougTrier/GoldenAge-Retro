/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.LaunchOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): IA-06.
/** INV-197: a reason Play gives never has a blank where a system belongs (found on the Odin 2026-09-27). */
@RunWith(AndroidJUnit4::class)
class PlayMessagesTest {
    private val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources

    @Test fun aGameWithNoSystemSaysSoInsteadOfNamingABlankSystem() {
        assertEquals(R.string.launch_needs_system, PlayBlock.reason(null))
        assertEquals(R.string.launch_needs_system, PlayBlock.reason(" "))
        assertNull(PlayBlock.reason("gameboy-color"))
        val message = resources.getString(R.string.launch_needs_system)
        assertTrue(message, message.isNotBlank() && "  " !in message)
    }

    @Test fun theNoEmulatorReasonNamesTheSystem() {
        val message = requireNotNull(launchMessage(resources, LaunchOutcome.Refused(LaunchOutcome.Reason.NoEmulator), "Game Boy Color"))
        assertTrue(message, "Game Boy Color" in message && "  " !in message)
    }
}
