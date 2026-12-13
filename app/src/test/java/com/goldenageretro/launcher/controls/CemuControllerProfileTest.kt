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
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.w3c.dom.Element

class CemuControllerProfileTest {
    private val pad = DetectedController(
        68, "Pad <L> & \"R\" 🎮", 8224, 273, "device<&>'\"", true, false, true, true, true,
        controllerNumber = 3,
        motionAxes = setOf(0, 1, 11, 14, 15, 16, 17, 18, 22, 23),
        supportedKeys = setOf(19, 20, 21, 22, 96, 97, 99, 100, 102, 103, 104, 105, 106, 107, 108, 109),
    )

    @Test fun roundTripsTheDescriptorAndAllGamePadBindingsUsingCemuAndroid05Numbers() {
        assertEquals(
            listOf(97, 96, 100, 99, 102, 103, 104, 105, 108, 109, 34, 35, 36, 37, 106, 107,
                45, 39, 44, 38, 47, 41, 46, 40),
            inputs(pad),
        )
    }

    @Test fun nintendoFacesDpadButtonsRotationAxesAndDedicatedAnalogTriggers() {
        val alternate = pad.copy(
            motionAxes = setOf(0, 1, 12, 13, 17, 18),
            supportedKeys = pad.supportedKeys - setOf(104, 105),
        )
        assertEquals(
            listOf(96, 97, 99, 100, 102, 103, 42, 43, 108, 109, 19, 20, 21, 22, 106, 107,
                45, 39, 44, 38, 47, 41, 46, 40),
            inputs(alternate, ControllerFaceLayout.NINTENDO),
        )
    }

    @Test fun choosesEachHatAndTriggerIndependentlyWhenOnlyOneAxisIsPresent() {
        val mixed = pad.copy(motionAxes = pad.motionAxes - 15 - 17, supportedKeys = pad.supportedKeys - 105)
        val inputs = inputs(mixed)
        assertEquals(listOf(104, 43), inputs.subList(6, 8))
        assertEquals(listOf(34, 35, 21, 22), inputs.subList(10, 14))
    }

    @Test fun refusesAbsentOrUnsafeIdentitiesWithoutSubstitutingTransientIds() {
        for (controller in listOf(null, pad.copy(descriptor = ""), pad.copy(descriptor = " "),
            pad.copy(descriptor = "bad\u0000id"), pad.copy(name = "bad\uD800"))) {
            assertThrows(IllegalArgumentException::class.java) {
                CemuControllerProfile.generate(controller, ControllerFaceLayout.XBOX)
            }
        }
    }

    @Test fun unsupportedSticksDpadOrBrakeOnlyTriggersNeverProduceACompleteProfile() {
        for (device in listOf(
            pad.copy(motionAxes = pad.motionAxes - 0),
            pad.copy(motionAxes = pad.motionAxes - 14),
            pad.copy(supportedKeys = pad.supportedKeys - 106),
            pad.copy(motionAxes = pad.motionAxes - 16, supportedKeys = pad.supportedKeys - 19),
            pad.copy(motionAxes = pad.motionAxes - 17, supportedKeys = pad.supportedKeys - 104),
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                CemuControllerProfile.generate(device, ControllerFaceLayout.XBOX)
            }
        }
    }

    private fun inputs(
        device: DetectedController,
        layout: ControllerFaceLayout = ControllerFaceLayout.XBOX,
    ): List<Int> {
        val xml = CemuControllerProfile.generate(device, layout)
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val root = factory.newDocumentBuilder().parse(xml.byteInputStream()).documentElement
        assertEquals("emulated_controller", root.tagName)
        assertEquals("Wii U GamePad", root.only("type").textContent)
        val controller = root.only("controller")
        assertEquals("Android", controller.only("api").textContent)
        assertEquals(device.descriptor, controller.only("uuid").textContent)
        assertEquals(device.name, controller.only("display_name").textContent)
        val entries = controller.only("mappings").getElementsByTagName("entry")
        assertEquals(24, entries.length)
        return List(entries.length) { i ->
            val entry = entries.item(i) as Element
            assertEquals(i + 1, entry.only("mapping").textContent.toInt())
            entry.only("button").textContent.toInt()
        }
    }

    private fun Element.only(name: String): Element {
        val matches = getElementsByTagName(name)
        assertEquals(1, matches.length)
        return matches.item(0) as Element
    }
}
