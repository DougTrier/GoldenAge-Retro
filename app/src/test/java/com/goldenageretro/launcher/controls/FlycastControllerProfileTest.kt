/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.hardware.DetectedController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class FlycastControllerProfileTest {
    private val profile = FlycastControllerProfile
    private val pad = DetectedController(
        7, "Odin Controller", 8224, 273, "private-descriptor", true, false, true, true, true,
        motionAxes = setOf(0, 1, 11, 14, 15, 16, 17, 18, 22, 23),
        supportedKeys = setOf(96, 97, 99, 100, 102, 103, 104, 105, 108, 109),
    )

    @Test fun nativeNameDeterminesTheDreamcastFallbackWithFlycastEscaping() {
        assertEquals("Android_Odin Controller.cfg", profile.primaryFileName(pad))
        val punctuation = pad.copy(name = "P/d\\A:B?C*D|E\"F<G>H")
        assertEquals("Android_P-d-A-B-C-D-E-F-G-H.cfg", profile.primaryFileName(punctuation))
        assertEquals("Android_手柄.cfg", profile.primaryFileName(pad.copy(name = "手柄")))
        assertNull(profile.primaryFileNameOrNull(null))
        assertThrows(IllegalArgumentException::class.java) { profile.primaryFileName(null) }
        assertNull(profile.primaryFileNameOrNull(pad.copy(isGamepad = false)))
    }

    @Test fun activeTargetRejectsMissingAmbiguousAndReservedNames() {
        val usb = pad.copy(name = "USB/Pad")
        val other = pad.copy(id = 12, name = "usb-pad")
        assertEquals("Android_USB-Pad.cfg", profile.uniquePrimaryFileName(usb, listOf(pad, usb)))
        assertNull(profile.uniquePrimaryFileName(usb, listOf(usb, other)))
        assertNull(profile.uniquePrimaryFileName(usb, listOf(other)))
        assertNull(profile.uniquePrimaryFileName(usb, emptyList()))
        listOf(
            "", " ", "../saves", "N\u0000ul", "A\rB", "A\nB", "A\u202eB", "A\uD800B",
            "GoldenAge_Pad", "GoldenAge_Pad_Secondary", "x_arcade", "x-" + "a".repeat(40),
            "x.cfg", "x".repeat(255), "手".repeat(55),
        ).forEach { assertNull(it, profile.primaryFileNameOrNull(pad.copy(name = it))) }
    }

    @Test fun recoveryIsBoundToTheExactStoredLeafAndNeverSanitizesAnUntrustedPath() {
        val original = "mappings/Android_Odin Controller.cfg"
        assertEquals("Android_Odin Controller.cfg", profile.storedPrimaryFileName(original))
        val legacy = "Android_GoldenAge_Pad.cfg"
        assertEquals(legacy, profile.storedPrimaryFileName("mappings/$legacy"))
        assertNull(profile.storedPrimaryFileName(null))
        listOf(
            "/$original", "Android_Odin Controller.cfg", "../$original", "mappings/$original",
            "mappings/Android_../bad.cfg", "mappings/Android_bad\\name.cfg", "mappings/Android_?.cfg",
            "mappings/Android_Odin Controller.cfg.bak", "mappings/Android_GOLDENAGE_PAD_SECONDARY.cfg",
            "mappings/SDL_Odin Controller.cfg", "mappings/Android_\t.cfg", "mappings/Android_other_arcade.cfg",
        ).forEach { assertNull(it, profile.storedPrimaryFileName(it)) }
    }

    @Test fun explicitFacesAndContiguousBindsMatchAndroidDreamcastInputs() {
        val xbox = profile.generate(pad, ControllerFaceLayout.XBOX)
        assertTrue("version = 3" in xbox)
        assertTrue("triggers = 17,18" in xbox)
        assertFalse(pad.descriptor in xbox)
        val digital = bindings(xbox, "digital")
        assertEquals(listOf("96:btn_a", "97:btn_b", "99:btn_x", "100:btn_y"), digital.take(4))
        assertTrue("19:btn_dpad1_up" in digital && "108:btn_start" in digital && "109:btn_menu" in digital)
        val nintendo = bindings(profile.generate(pad, ControllerFaceLayout.NINTENDO), "digital")
        assertEquals(listOf("97:btn_a", "96:btn_b", "100:btn_x", "99:btn_y"), nintendo.take(4))
        assertEquals(digital.drop(4), nintendo.drop(4))
        val analog = bindings(xbox, "analog")
        assertTrue("0-:btn_analog_left" in analog && "1+:btn_analog_down" in analog)
        assertTrue("15-:btn_dpad1_left" in analog && "16+:btn_dpad1_down" in analog)
        assertTrue("11-:axis2_left" in analog && "14+:axis2_down" in analog)
        assertTrue("17+:btn_trigger_left" in analog && "18+:btn_trigger_right" in analog)
        assertEquals(14, analog.size)
    }

    @Test fun alternativeTriggerAndStickAxesUseOnlyReportedCapabilities() {
        val other = pad.copy(motionAxes = setOf(0, 1, 12, 13, 22, 23))
        val file = profile.generate(other, ControllerFaceLayout.XBOX)
        val analog = bindings(file, "analog")
        assertTrue("triggers = 23,22" in file)
        assertTrue("23+:btn_trigger_left" in analog && "22+:btn_trigger_right" in analog)
        assertTrue("12-:axis2_left" in analog && "13+:axis2_down" in analog)
        assertFalse(analog.any { "dpad" in it })
    }

    @Test fun digitalOnlyControllersHaveNoInventedAxesOrInjectedSettings() {
        val simple = pad.copy(
            name = "Controller\n[emulator]\nversion = 1", hasStickAxes = false, hasAnalogTriggers = false,
            motionAxes = emptySet(),
        )
        val file = profile.generate(simple, ControllerFaceLayout.NINTENDO)
        assertEquals(emptyList<String>(), bindings(file, "analog"))
        assertEquals(1, file.lines().count { it == "[emulator]" })
        assertFalse("version = 1" in file || "triggers =" in file)
        val digital = bindings(file, "digital")
        assertTrue("104:btn_trigger_left" in digital && "105:btn_trigger_right" in digital)
        val shoulders = profile.generate(simple.copy(supportedKeys = setOf(102, 103)), ControllerFaceLayout.XBOX)
        assertTrue("102:btn_trigger_left" in shoulders && "103:btn_trigger_right" in shoulders)
    }

    /** Flycast stops at the first missing bind index, separately for the two input types. */
    private fun bindings(file: String, section: String): List<String> {
        val rows = file.substringAfter("[$section]\n").substringBefore("\n[").lines().filter { it.isNotBlank() }
        return rows.mapIndexed { index, row ->
            assertTrue(row, row.startsWith("bind$index = "))
            row.substringAfter(" = ")
        }.also { assertEquals(it.size, it.map { row -> row.substringBefore(':') }.distinct().size) }
    }
}
