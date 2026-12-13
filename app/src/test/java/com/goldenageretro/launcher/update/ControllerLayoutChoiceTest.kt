/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import com.goldenageretro.hardware.ControllerClassifier
import com.goldenageretro.hardware.ControllerDbEntry
import com.goldenageretro.hardware.ControllerFaceLayout.NINTENDO
import com.goldenageretro.hardware.ControllerFaceLayout.XBOX
import com.goldenageretro.hardware.DetectedController
import com.goldenageretro.launcher.controls.ControllerPad
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerLayoutChoiceTest {
    private val pad = DetectedController(
        3, "Xbox Wireless Controller", 1118, 765, "one", true, true, true, true, true,
        controllerNumber = 1, motionAxes = setOf(0, 1, 11, 14, 15, 16, 17, 18), supportedKeys = (96..109).toSet(),
    )
    private val entry = ControllerDbEntry("xbox", pad.name, pad.name, 1118, 765, "XBOX_SOUTH_CONFIRM", true, "test")
    private val match = ControllerClassifier.match(pad, listOf(entry))

    @Test fun freshXboxMatchRoutesBottomAThroughAllFiveProfileFormats() {
        val choice = ControllerLayoutChoice(null, match)
        assertEquals(XBOX, choice.layout)
        val markers = mapOf(
            "ppsspp" to "Cross = 10-96",
            "retroarch" to "input_b_btn = \"96\"",
            "dolphin" to "Buttons/B = `Android/1/Xbox Wireless Controller:Button A`",
            "cemu" to "<mapping>2</mapping><button>96</button>",
            "flycast" to "96:btn_a",
        )
        for ((id, marker) in markers) {
            val spec = EmulatorMappingProfiles.ALL_SPECS.single { it.id == id }
            val profile = EmulatorMappingProfiles.generateProfile(spec, choice.pad, choice.layout, isSecondary = false)
            assertTrue(id, profile.contains(marker))
        }
    }

    @Test fun manualChoiceWinsWithoutTurningAnInferredLayoutIntoAGlobalPreference() {
        val ambiguous = ControllerClassifier.match(pad, listOf(entry, entry.copy(faceLayoutHint = "NINTENDO")))
        assertEquals(NINTENDO, ControllerLayoutChoice(NINTENDO, match).layout)
        assertEquals(NINTENDO, ControllerLayoutChoice(null, ambiguous).layout)
        assertEquals(XBOX, ControllerLayoutChoice(XBOX, ambiguous).layout)
        assertEquals(NINTENDO, ControllerLayoutChoice(null, null).layout)
        assertEquals(XBOX, ControllerLayoutChoice(XBOX, null).layout)
    }

    @Test fun pickerRestorationAcceptsReorderedCapabilitiesButRejectsAnyDifferentSelection() {
        val key = ControllerLayoutChoice(null, match).reviewKey()
        val restored = pad.copy(motionAxes = pad.motionAxes.reversed().toSet())
        ControllerLayoutChoice(null, match.copy(controller = restored)).requireReviewed(key)
        for (changed in listOf(
            ControllerLayoutChoice(null, null),
            ControllerLayoutChoice(NINTENDO, match),
            ControllerLayoutChoice(null, match.copy(controller = pad.copy(descriptor = "other"))),
            ControllerLayoutChoice(null, match.copy(controller = pad.copy(id = 4))),
            ControllerLayoutChoice(null, match.copy(controller = pad.copy(motionAxes = setOf(0, 1)))),
        )) {
            assertThrows(ControllerPad.Unavailable::class.java) { changed.requireReviewed(key) }
        }
        assertThrows(ControllerPad.Unavailable::class.java) {
            ControllerLayoutChoice(null, match).requireReviewed(null)
        }
    }
}
