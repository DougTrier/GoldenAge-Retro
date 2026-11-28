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

/** docs/baselines/IMPLEMENTATION-BASELINE-557.md: the launcher's own GPU reading (IMP-04.02; INV-125, proposed INV-A). */
class GpuObservationTest {
    private fun reading(renderer: Observed<String>) = GpuObservation(Observed.Known("ARM"), renderer,
        Observed.Known("OpenGL ES 3.2 v1.r26p0-01eac0"), Observed.Unknown(UnknownReason.ReadFailed), Observed.Known("fp"))

    /** Renderer strings as the platform reports them; the Odin's Mali and the TV's PowerVR are recorded in DRIVERS.md. */
    @Test fun theFamilyComesFromTheRendererStringOnly() {
        assertEquals(GpuFamily.Adreno, GpuFamily.of("Adreno (TM) 650"))
        assertEquals(GpuFamily.Mali, GpuFamily.of("Mali-G68 MC4"))
        assertEquals(GpuFamily.Mali, GpuFamily.of("Mali-G720-Immortalis MC12"))
        assertEquals(GpuFamily.PowerVR, GpuFamily.of("PowerVR B-Series BXE-4-32"))
        assertEquals(GpuFamily.Xclipse, GpuFamily.of("Samsung Xclipse 920"))
        assertEquals(GpuFamily.Other, GpuFamily.of("Android Emulator OpenGL ES Translator (Google SwiftShader)"))
        // A vendor or brand is not a renderer: "Qualcomm" or "ARM" alone names no family.
        assertEquals(GpuFamily.Other, GpuFamily.of("Qualcomm"))
        assertEquals(GpuFamily.Other, GpuFamily.of("ARM"))
        assertEquals(GpuFamily.Other, GpuFamily.of("Malicious-G68"))
        assertEquals(GpuFamily.Other, GpuFamily.of(""))
    }

    @Test fun anUnknownRendererLeavesTheFamilyUnknownAndTheVendorNeverFillsIt() {
        val unknown = reading(Observed.Unknown(UnknownReason.ReadFailed))
        assertEquals(Observed.Unknown(UnknownReason.ReadFailed), unknown.family)
        assertEquals(Observed.Known(GpuFamily.Mali), reading(Observed.Known("Mali-G68 MC4")).family)
    }

    @Test fun everyReadingIsTheLauncherProcessesOwnView() {
        assertEquals(GpuView.LauncherProcess, reading(Observed.Known("Adreno (TM) 740")).view)
        assertEquals(listOf(GpuView.LauncherProcess), GpuView.entries.toList())
    }

    @Test fun driverStringsAreBoundedDataAndBlankIsUnknown() {
        assertEquals(Observed.Unknown(UnknownReason.ReadFailed), GpuObservation.text(null))
        assertEquals(Observed.Unknown(UnknownReason.ReadFailed), GpuObservation.text("  \n "))
        assertEquals(Observed.Known("Mali-G68 MC4"), GpuObservation.text(" Mali-G68\u0000 MC4\u202E\n"))
        assertEquals(GpuObservation.MAX_TEXT, (GpuObservation.text("x".repeat(5000)) as Observed.Known).value.length)
    }

    @Test fun vulkanVersionIsUnpackedAndAbsenceIsNotDeclared() {
        // VK_MAKE_API_VERSION(0, 1, 3, 0) = 0x403000; 1.1.128 = 0x401080.
        val vulkan = VulkanFeatures(0x403000, 1, 0, 0x07E50301)
        assertTrue(vulkan.declared)
        assertEquals("1.3.0", vulkan.apiVersion)
        assertEquals("1.1.128", VulkanFeatures(0x401080, 0, null, null).apiVersion)
        val none = VulkanFeatures(null, null, null, null)
        assertFalse(none.declared)
        assertNull(none.apiVersion)
    }
}
