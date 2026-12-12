/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verifies INV-917: real gamepad filtering, dummy sensor rejection, and 1-button layout disambiguation. */
class ControllerClassifierTest {

    private val sampleCatalog = listOf(
        ControllerDbEntry(
            "odin_xbox", "Odin Controller", "Odin Controller",
            8224, 273, "XBOX_SOUTH_CONFIRM", true, "mit",
        ),
        ControllerDbEntry(
            "odin_nin", "Odin Controller", "Odin Controller",
            8224, 273, "NINTENDO_EAST_CONFIRM", true, "mit",
        ),
        ControllerDbEntry(
            "rp_ctrl", "Retroid Pocket Controller", "Retroid Pocket Controller",
            8226, 12289, "NINTENDO_EAST_CONFIRM", false, "mit",
        ),
        ControllerDbEntry(
            "rg556", "retrogame_joypad", "Anbernic RG556",
            18507, 4353, "MODE_SWITCHABLE_PROMPT_BOTTOM_BTN", true, "first-party",
        ),
    )

    @Test fun filtersDummyKernelInputsAndKeepsRealHandheldControllers() {
        val raw = listOf(
            DetectedController(1, "qbt_key_input", 1, 1, "d1", true, false, false, false, false),
            DetectedController(2, "fts_ts_3", 0, 0, "d2", true, false, false, false, false),
            DetectedController(3, "Power Button", 0, 1, "d3", true, false, false, false, false),
            DetectedController(4, "Retroid Pocket Controller", 8226, 12289, "d4", true, false, false, true, true),
        )
        val filtered = ControllerClassifier.filterRealGamepads(raw)
        assertEquals(1, filtered.size)
        assertEquals("Retroid Pocket Controller", filtered.first().name)
    }

    @Test fun modeSwitchableHandheldRequestsOneButtonProbe() {
        val thorPad = DetectedController(1, "Odin Controller", 8224, 273, "d1", true, false, true, true, true)
        val match = ControllerClassifier.match(thorPad, sampleCatalog)
        assertTrue(match.needsBottomButtonProbe)
        assertNull(match.inferredLayout)
        assertEquals(2, match.matchedEntries.size)
    }

    @Test fun firstPartyRg556MatchesAndPromptsBottomButton() {
        val rgPad = DetectedController(1, "retrogame_joypad", 18507, 4353, "d1", true, false, true, true, true)
        val match = ControllerClassifier.match(rgPad, sampleCatalog)
        assertEquals(1, match.matchedEntries.size)
        assertTrue(match.needsBottomButtonProbe)
    }

    @Test fun singleLayoutControllerInfersWithoutNeedingProbe() {
        val rpPad = DetectedController(
            1, "Retroid Pocket Controller", 8226, 12289, "d1", true, false, false, true, true,
        )
        val match = ControllerClassifier.match(rpPad, sampleCatalog)
        assertFalse(match.needsBottomButtonProbe)
        assertEquals(ControllerFaceLayout.NINTENDO, match.inferredLayout)
    }

    @Test fun bottomFaceKeyCodeLocksExactLayout() {
        assertEquals(ControllerFaceLayout.XBOX, ControllerClassifier.layoutFromBottomButtonKeyCode(96))
        assertEquals(ControllerFaceLayout.NINTENDO, ControllerClassifier.layoutFromBottomButtonKeyCode(97))
        assertNull(ControllerClassifier.layoutFromBottomButtonKeyCode(99))
    }
}
