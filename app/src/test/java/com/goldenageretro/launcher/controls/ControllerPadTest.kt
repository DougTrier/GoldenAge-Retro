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
import com.goldenageretro.launcher.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerPadTest {
    private val pad = DetectedController(
        2, "Gamepad", 11, 22, "descriptor", true, false, true, true, true,
        controllerNumber = 1, motionAxes = setOf(0, 1, 11, 14, 15, 16, 17, 18, 22, 23),
        supportedKeys = setOf(96, 97, 99, 100, 102, 103, 104, 105, 106, 107, 108, 109),
    )
    private val other = pad.copy(id = 3, descriptor = "other")
    private val specs = EmulatorMappingProfiles.ALL_SPECS

    private fun allowed(id: String, first: DetectedController, second: DetectedController): Boolean =
        ControllerPad.canUse(specs.single { it.id == id }, first, listOf(first, second))

    @Test fun deliveryRechecksLivePadsAndNeverRequiresHardwareForPlayerOne() {
        for (spec in specs) {
            if (EmulatorMappingProfiles.isPpsspp(spec.id)) {
                ControllerPad.requireCompatible(spec, null) { error("Player one must work before pairing") }
                continue
            }
            var attached = listOf(pad)
            fun checkPad() = ControllerPad.requireCompatible(spec, pad) { attached }
            assertEquals(attached, checkPad())
            for (changed in listOf(emptyList(), listOf(other), listOf(pad, pad.copy(id = 3)))) {
                attached = changed
                assertThrows(spec.id, ControllerPad.Unavailable::class.java) { checkPad() }
            }
        }
    }

    @Test fun hatOnlyAndDigitalDpadHandheldsKeepBothFaceLayoutsAndTriggerVariants() {
        // Observed controls on RG556 / RG DS and Flip 2 / RP5, without controller identifiers.
        val alternate = pad.copy(
            motionAxes = pad.motionAxes - setOf(17, 18),
            supportedKeys = pad.supportedKeys + (19..22),
        )
        for (device in listOf(pad, alternate)) {
            for (spec in specs) {
                assertTrue(spec.id, ControllerPad.canUse(spec, device, listOf(device)))
                for (layout in ControllerFaceLayout.entries) {
                    val profile = EmulatorMappingProfiles.generateProfile(spec, device, layout, isSecondary = false)
                    assertTrue(spec.id, profile.isNotBlank())
                }
            }
        }
    }

    @Test fun axesOnlyAndIncompleteFaceButtonsCannotReplaceDeviceSpecificControls() {
        val joystick = pad.copy(hasFaceButtons = false, supportedKeys = emptySet())
        val incomplete = listOf(96, 97, 99, 100).map { pad.copy(supportedKeys = pad.supportedKeys - it) }
        for (spec in specs.filterNot { EmulatorMappingProfiles.isPpsspp(it.id) }) {
            for (device in incomplete + joystick) {
                assertFalse(spec.id, ControllerPad.canUse(spec, device, listOf(device)))
            }
        }
    }

    @Test fun rejectedControllerNamesBlockThePickerAndTheWriterForTheSameFormats() {
        val dolphin = specs.single { it.id == "dolphin" }
        val retro = specs.filter { ControllerDestinations.retroArch(it) }
        assertEquals(2, retro.size)
        for (spec in retro + dolphin) {
            val rejected = if (spec == dolphin) listOf("Pad ", "Pad\u2028", "Pad\u2029A")
                else listOf("Pad\"A", "Pad\\A")
            for (name in rejected + listOf("Pad\nA", " ", "Pad\u0000A")) {
                val device = pad.copy(name = name)
                assertEquals(R.string.controls_pad_name, ControllerPad.profileWarning(spec, device))
                assertFalse(ControllerPad.canUse(spec, device, listOf(device)))
                assertThrows(IllegalArgumentException::class.java) {
                    EmulatorMappingProfiles.generateProfile(spec, device, ControllerFaceLayout.XBOX, false)
                }
            }
            val accepted = pad.copy(name = if (spec == dolphin) "Pad\"A" else "Pad ")
            assertNull(ControllerPad.profileWarning(spec, accepted))
            assertTrue(ControllerPad.canUse(spec, accepted, listOf(accepted)))
            val text = EmulatorMappingProfiles.generateProfile(spec, accepted, ControllerFaceLayout.XBOX, false)
            assertTrue(text.contains(accepted.name))
        }
        for (spec in specs.filter { EmulatorMappingProfiles.isPpsspp(it.id) }) {
            assertNull(ControllerPad.profileWarning(spec, null))
            assertTrue(ControllerPad.canUse(spec, null, emptyList()))
        }
    }

    @Test fun cemuOnlyOffersCompleteRepresentableGamePadMappings() {
        val cemu = specs.single { it.id == "cemu" }
        val digital = pad.copy(motionAxes = setOf(0, 1, 12, 13), supportedKeys = pad.supportedKeys + (19..22))
        val analog = pad.copy(supportedKeys = pad.supportedKeys - setOf(104, 105))
        for (device in listOf(digital, analog)) {
            assertTrue(ControllerPad.canUse(cemu, device, listOf(device)))
            for (key in device.supportedKeys) {
                val incomplete = device.copy(supportedKeys = device.supportedKeys - key)
                assertFalse("missing key $key", ControllerPad.canUse(cemu, incomplete, listOf(incomplete)))
            }
            for (axis in device.motionAxes - setOf(22, 23)) {
                val incomplete = device.copy(motionAxes = device.motionAxes - axis)
                assertFalse("missing axis $axis", ControllerPad.canUse(cemu, incomplete, listOf(incomplete)))
            }
        }
        for (device in listOf(pad.copy(name = "a\nb"), pad.copy(descriptor = "a\u0000b"))) {
            assertFalse(ControllerPad.canUse(cemu, device, listOf(device)))
        }
    }

    @Test fun emulatorSpecificIdentitiesMustBeUniqueEvenWhenTheFirstPadIsStillConnected() {
        assertFalse(allowed("dolphin", pad, other))
        assertFalse(allowed("dolphin", pad.copy(controllerNumber = -1), other.copy(controllerNumber = 0)))
        assertTrue(allowed("dolphin", pad, other.copy(controllerNumber = 2)))
        assertTrue(allowed("dolphin", pad, other.copy(name = "Different")))
        assertFalse(allowed("cemu", pad, other.copy(name = "Different", descriptor = pad.descriptor)))
        assertTrue(allowed("cemu", pad, other))
        assertFalse(allowed("flycast", pad.copy(name = "Pad/1"), other.copy(name = "Pad:1")))
        assertTrue(allowed("flycast", pad, other.copy(name = "Different")))
    }

    @Test fun bothRetroArchEditionsRejectCompetingNameOrHardwareIdentifiers() {
        for (id in listOf("retroarch", "retroarch32")) {
            assertFalse(allowed(id, pad, other))
            assertFalse(allowed(id, pad, other.copy(name = "Different")))
            assertFalse(allowed(id, pad, other.copy(productId = 23)))
            assertTrue(allowed(id, pad, other.copy(name = "Different", productId = 23)))
            val unknown = pad.copy(vendorId = 0, productId = 0)
            assertTrue(allowed(id, unknown, unknown.copy(id = 3, name = "Different")))
        }
    }

    @Test fun deviceSpecificProfilesRejectMissingDisconnectedAndReplacedPads() {
        for (spec in specs.filterNot { EmulatorMappingProfiles.isPpsspp(it.id) }) {
            assertFalse(spec.id, ControllerPad.canUse(spec, null, emptyList()))
            assertFalse(spec.id, ControllerPad.canUse(spec, pad, emptyList()))
            assertFalse(spec.id, ControllerPad.canUse(spec, pad, listOf(other)))
            assertFalse(spec.id, ControllerPad.canUse(spec, pad, listOf(other, pad)))
            assertTrue(spec.id, ControllerPad.canUse(spec, pad, listOf(pad)))
        }
    }

    @Test fun pspPlayerOneCanBePreparedBeforePairingButAmbiguousPadsCannotBeBound() {
        for (spec in specs.filter { EmulatorMappingProfiles.isPpsspp(it.id) }) {
            assertTrue(spec.id, ControllerPad.canUse(spec, null, emptyList()))
        }
        val unknown = pad.copy(descriptor = "")
        assertFalse(ControllerPad.canUse(specs.single { it.id == "cemu" }, unknown, listOf(unknown)))
        assertFalse(ControllerPad.canUse(specs.single { it.id == "flycast" }, pad, listOf(pad, other)))
    }
}
