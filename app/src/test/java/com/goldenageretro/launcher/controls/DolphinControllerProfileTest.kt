/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import android.view.InputDevice
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.hardware.DetectedController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DolphinControllerProfileTest {
    private val pad = DetectedController(
        68, "Pad", 8224, 273, "desc", true, false, true, true, true,
        controllerNumber = 3,
        motionAxes = setOf(0, 1, 11, 14, 15, 16, 17, 18, 22, 23),
        supportedKeys = setOf(19, 20, 21, 22, 96, 97, 99, 100, 102, 103, 104, 105, 108, 109),
    )

    private fun active(controller: DetectedController): String =
        DolphinControllerProfile.generate(controller, ControllerFaceLayout.XBOX, isSecondary = false)

    @Test fun identifiesOnlyGameCubePortOneByControllerNumberAndExactAndroidName() {
        val name = "Manette: Contrôle (USB) #1"
        val profile = active(pad.copy(name = name))
        val device = "Android/3/$name"
        assertEquals(listOf("[GCPad1]"), profile.lines().filter { it.startsWith("[") })
        assertTrue("Device = $device" in profile.lines())
        assertTrue("Buttons/A = `$device:Button B`" in profile.lines())
        assertTrue("Buttons/B = `$device:Button A`" in profile.lines())
        assertTrue("Buttons/X = `$device:Button Y`" in profile.lines())
        assertTrue("Buttons/Y = `$device:Button X`" in profile.lines())
        assertTrue("Buttons/Z = `$device:Button R1`" in profile.lines())
        assertTrue("Buttons/Start = `$device:Start`" in profile.lines())
        assertFalse("Android/68/" in profile)
    }

    @Test fun profileUsesUnassignedZeroAndNintendoLayoutWithLegacyConstructor() {
        val old = DetectedController(77, "Pad", 11, 12, "desc", true, false, false, true, false)
        val profile = DolphinControllerProfile.generate(old, ControllerFaceLayout.NINTENDO, isSecondary = true)
        assertEquals(listOf("[Profile]"), profile.lines().filter { it.startsWith("[") })
        assertTrue("Device = Android/0/Pad" in profile.lines())
        assertTrue("Buttons/A = `Android/0/Pad:Button A`" in profile.lines())
        assertTrue("Buttons/Y = `Android/0/Pad:Button Y`" in profile.lines())
        assertFalse("Stick/" in profile)
        assertFalse("-Analog" in profile)
    }

    @Test fun prefersDedicatedTriggersAndHatOverDuplicateKeysAndAlternateAxes() {
        assertEquals(17, pad.leftTriggerAxis)
        assertEquals(18, pad.rightTriggerAxis)
        assertTrue(pad.hasHatAxes)
        val lines = active(pad).lines()
        assertTrue("Main Stick/Up = `Android/3/Pad:Axis 1-`" in lines)
        assertTrue("C-Stick/Right = `Android/3/Pad:Axis 11+`" in lines)
        assertTrue("C-Stick/Down = `Android/3/Pad:Axis 14+`" in lines)
        assertTrue("Triggers/L = `Android/3/Pad:Axis 17+`" in lines)
        assertTrue("Triggers/L-Analog = `Android/3/Pad:Axis 17+`" in lines)
        assertTrue("Triggers/R = `Android/3/Pad:Axis 18+`" in lines)
        assertTrue("Triggers/R-Analog = `Android/3/Pad:Axis 18+`" in lines)
        assertTrue("D-Pad/Up = `Android/3/Pad:Axis 16-`" in lines)
        assertTrue("D-Pad/Down = `Android/3/Pad:Axis 16+`" in lines)
        assertTrue("D-Pad/Left = `Android/3/Pad:Axis 15-`" in lines)
        assertTrue("D-Pad/Right = `Android/3/Pad:Axis 15+`" in lines)
    }

    @Test fun brakeIsLeftGasIsRightAndDigitalDirectionsUseDolphinsKeyNames() {
        val alternate = pad.copy(motionAxes = setOf(0, 1, 12, 13, 22, 23))
        assertEquals(23, alternate.leftTriggerAxis)
        assertEquals(22, alternate.rightTriggerAxis)
        assertFalse(alternate.hasHatAxes)
        val lines = active(alternate).lines()
        assertTrue("Triggers/L-Analog = `Android/3/Pad:Axis 23+`" in lines)
        assertTrue("Triggers/R-Analog = `Android/3/Pad:Axis 22+`" in lines)
        assertTrue("C-Stick/Up = `Android/3/Pad:Axis 13-`" in lines)
        assertTrue("C-Stick/Right = `Android/3/Pad:Axis 12+`" in lines)
        for (direction in listOf("Up", "Down", "Left", "Right")) {
            assertTrue("D-Pad/$direction = `Android/3/Pad:$direction`" in lines)
        }
    }

    @Test fun partialAxesUseTheirOwnAndroidSourceAndIndependentDigitalFallbacks() {
        val mixed = pad.copy(
            motionAxes = setOf(0, 1, 11, 15, 17),
            motionAxisSources = mapOf(15 to InputDevice.SOURCE_DPAD, 17 to InputDevice.SOURCE_GAMEPAD),
        )
        val profile = active(mixed)
        assertFalse("C-Stick/" in profile)
        assertFalse("R-Analog" in profile)
        assertTrue("D-Pad/Right = `Android/3/Pad:Dpad 15+`" in profile.lines())
        assertTrue("D-Pad/Up = `Android/3/Pad:Up`" in profile.lines())
        assertTrue("Triggers/L-Analog = `Android/3/Pad:Gamepad 17+`" in profile.lines())
        assertTrue("Triggers/R = `Android/3/Pad:Button R2`" in profile.lines())
    }

    @Test fun compactPadDoesNotDoubleBindTheRightShoulderOrAssumeMissingAxes() {
        val compact = pad.copy(
            hasAnalogTriggers = false, hasStickAxes = false, motionAxes = emptySet(),
            supportedKeys = pad.supportedKeys - setOf(104, 105),
        )
        val profile = active(compact)
        assertTrue("Triggers/L = `Android/3/Pad:Button L1`" in profile.lines())
        assertTrue("Triggers/R = `Android/3/Pad:Button R1`" in profile.lines())
        assertTrue("Buttons/Z = `Android/3/Pad:Select`" in profile.lines())
        assertFalse("Axis " in profile)
        assertFalse("-Analog" in profile)
    }

    @Test fun axesOnlyDeviceDoesNotInheritKeysFromTheGenericTemplate() {
        val axesOnly = pad.copy(
            hasAnalogTriggers = false, hasFaceButtons = false, motionAxes = setOf(0, 1), supportedKeys = emptySet(),
        )
        val profile = active(axesOnly)
        assertTrue("Main Stick/" in profile)
        assertFalse("D-Pad/" in profile)
        assertFalse("Buttons/" in profile)
        assertFalse("Triggers/" in profile)
    }

    @Test fun deviceNameCannotAddAnotherSectionOrTerminateAnInputExpression() {
        for (bad in listOf("Pad\n[GCPad2]", "Pad\rInjected", "Pad\u0000", "Pad\u2028[Profile]", "Pad ")) {
            assertThrows(IllegalArgumentException::class.java) { active(pad.copy(name = bad)) }
        }
        val profile = active(pad.copy(name = "Pad` | `Other"))
        assertTrue("Device = Android/3/Pad` | `Other" in profile.lines())
        assertTrue("Buttons/A = `Button B`" in profile.lines())
        assertFalse(profile.lines().any { "Buttons/" in it && "Other" in it })
    }
}
