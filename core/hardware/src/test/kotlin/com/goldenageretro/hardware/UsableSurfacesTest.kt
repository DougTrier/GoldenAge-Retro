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
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/baselines/IMPLEMENTATION-BASELINE-11.md §5 and §6. */
class UsableSurfacesTest {
    private val unknown = Observed.Unknown(UnknownReason.NotExposed)

    private fun display(id: Int, isDefault: Boolean = false, valid: Boolean = true, private: Boolean = false,
        state: Observed<DisplayState> = Observed.Known(DisplayState.On), name: String = "Display $id") = DisplayObservation(
        sessionId = id, isDefault = isDefault, valid = valid, name = Observed.text(name), state = state,
        private = private, presentation = !isDefault, secure = false,
        builtIn = if (isDefault) Observed.Known(true) else unknown, productName = unknown,
        currentMode = Observed.Known(DisplayMode(1920, 1080, 60f)), supportedModes = unknown,
        densityDpi = Observed.Known(320), physicalSizeMm = unknown, rotationDegrees = Observed.Known(0))

    private val device = DeviceFields(Observed.text("OdinLite_M2"), Observed.text("odinlite_6877_fhd_v1"),
        Observed.text("mt6877"), Observed.Known(listOf("arm64-v8a")), Observed.text("fingerprint"),
        Observed.Unknown(UnknownReason.ApiUnavailable))
    private val input = InputObservation(1, 1, false, Observed.Known(true))

    private fun observation(vararg displays: DisplayObservation) = CapabilityObservation.bounded(device, displays.toList(), input)

    @Test
    fun `each classification row`() {
        assertEquals(SurfaceClass.Usable, UsableSurfaces.classify(display(0, isDefault = true)))
        assertEquals(SurfaceClass.Excluded(ExclusionReason.Private), UsableSurfaces.classify(display(1, private = true)))
        assertEquals(SurfaceClass.Excluded(ExclusionReason.Invalid), UsableSurfaces.classify(display(1, valid = false)))
        assertEquals(SurfaceClass.Excluded(ExclusionReason.Off), UsableSurfaces.classify(display(1, state = Observed.Known(DisplayState.Off))))
        assertEquals(SurfaceClass.Uncertain, UsableSurfaces.classify(display(1, state = Observed.Unknown(UnknownReason.ReadFailed))))
        // Doze and other non-off states still host UI; only a known Off excludes.
        assertEquals(SurfaceClass.Usable, UsableSurfaces.classify(display(1, state = Observed.Known(DisplayState.Doze))))
    }

    @Test
    fun `private wins over every other signal, and invalid wins over private`() {
        assertEquals(SurfaceClass.Excluded(ExclusionReason.Private),
            UsableSurfaces.classify(display(1, private = true, state = Observed.Unknown(UnknownReason.ReadFailed))))
        assertEquals(SurfaceClass.Excluded(ExclusionReason.Invalid), UsableSurfaces.classify(display(1, private = true, valid = false)))
    }

    @Test
    fun `the default display is always reported, even when off`() {
        val off = display(0, isDefault = true, state = Observed.Known(DisplayState.Off))
        val classified = UsableSurfaces.classifyAll(observation(off))
        assertEquals(1, classified.size)
        assertEquals(SurfaceClass.Excluded(ExclusionReason.Off), classified.single().surface)
    }

    @Test
    fun `classification never depends on enumeration order`() {
        val displays = listOf(display(0, isDefault = true), display(1, private = true), display(2),
            display(3, state = Observed.Unknown(UnknownReason.ReadFailed)), display(4, valid = false))
        val expected = displays.associate { it.sessionId to UsableSurfaces.classify(it) }
        for (permutation in listOf(displays, displays.reversed(), displays.shuffled(java.util.Random(7)), displays.shuffled(java.util.Random(11)))) {
            val result = UsableSurfaces.classifyAll(observation(*permutation.toTypedArray()))
            assertEquals(expected, result.associate { it.display.sessionId to it.surface })
            assertEquals(setOf(0, 2), UsableSurfaces.usable(observation(*permutation.toTypedArray())).map { it.sessionId }.toSet())
        }
    }

    @Test
    fun `second display setup is offered only with two usable displays`() {
        assertFalse(UsableSurfaces.offersArrangementSetup(observation(display(0, isDefault = true))))
        assertFalse(UsableSurfaces.offersArrangementSetup(observation(display(0, isDefault = true), display(1, private = true))))
        assertFalse(UsableSurfaces.offersArrangementSetup(observation(display(0, isDefault = true),
            display(1, state = Observed.Unknown(UnknownReason.NotExposed)))))
        assertTrue(UsableSurfaces.offersArrangementSetup(observation(display(0, isDefault = true), display(1))))
    }

    @Test
    fun `no model or name is consulted, so an unfamiliar device classifies the same`() {
        val a = display(1, name = "Built-in Screen")
        val b = display(1, name = "Totally Unknown Panel 9000")
        assertEquals(UsableSurfaces.classify(a), UsableSurfaces.classify(b))
    }

    @Test
    fun `more than eight displays are bounded and the overflow is counted`() {
        val many = (0 until 11).map { display(it, isDefault = it == 0) }
        val observation = CapabilityObservation.bounded(device, many, input)
        assertEquals(8, observation.displays.size); assertEquals(3, observation.displayOverflow)
        assertEquals(0, CapabilityObservation.bounded(device, many.take(2), input).displayOverflow)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `duplicate session ids are refused`() {
        CapabilityObservation(device, listOf(display(1), display(1)), 0, input)
    }

    @Test
    fun `blank and null platform values become unknowns, never data`() {
        assertEquals(Observed.Unknown(UnknownReason.ReadFailed), Observed.text(null))
        assertEquals(Observed.Unknown(UnknownReason.ReadFailed), Observed.text("  "))
        assertEquals(Observed.Unknown(UnknownReason.NotExposed), Observed.text("", UnknownReason.NotExposed))
        assertEquals(Observed.Known("mt6877"), Observed.text("mt6877"))
    }

    @Test
    fun `the device model has no field for manufacturer, brand or any per-unit identifier`() {
        val fields = DeviceFields::class.java.declaredFields.map { it.name.lowercase() }.filter { !it.contains("$") }
        assertEquals(setOf("model", "device", "board", "supportedabis", "fingerprint", "socmodel"), fields.toSet())
        for (forbidden in listOf("manufacturer", "brand", "serial", "imei", "androidid", "advertising")) {
            assertTrue(forbidden, fields.none { it.contains(forbidden) })
        }
    }
}
