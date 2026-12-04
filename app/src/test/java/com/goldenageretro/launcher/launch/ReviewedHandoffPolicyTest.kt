/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.launch

import org.junit.Assert.assertEquals
import org.junit.Test

/** Warm requests must follow the edition's public lifecycle rather than a universal task policy. */
class ReviewedHandoffPolicyTest {
    private fun route(id: String) = EmulatorRoutes.ALL.single { it.id == id }

    @Test fun melonRetainsItsNativeGameSwitchConfirmation() {
        assertEquals(false, (route("melonds.launch").handoff as Handoff.ExtraLink).clearTask)
    }

    @Test fun duckStationReplacesItsGameActivityRatherThanResumingTheOldGame() {
        assertEquals(true, (route("duckstation.boot").handoff as Handoff.ExtraLink).clearTask)
    }

    @Test fun flycastUsesTheReviewedDocumentContractAndReplacesItsTask() {
        val handoff = route("flycast.view").handoff as Handoff.ViewData
        assertEquals(false, handoff.path)
        assertEquals(false, handoff.bare)
        assertEquals(true, handoff.clearTask)
    }

    @Test fun playAcceptsTheTestedChdAndDoesNotStackGameActivities() {
        val play = route("play-ps2.view")
        assertEquals(FormatAnswer.Supported, play.formats.answer("chd"))
        assertEquals(true, (play.handoff as Handoff.ViewData).clearTask)
    }
}
