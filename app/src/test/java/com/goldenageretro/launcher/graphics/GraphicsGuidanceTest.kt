/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.graphics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-04.05 (baseline 649): the graphics check before Play and its catalog matching, T54, T55, T56, T62 and T64.
 * Test Tnn is INV-nn: no latest-wins (INV-54), exact hardware and emulator build (INV-55), observed is never the same as
 * loaded (INV-56), failures kept as evidence (INV-62), and an unreadable catalog leaves Play usable (INV-64).
 */
class GraphicsGuidanceTest {
    private val adreno = "Adreno (TM) 740"
    private val mali = "Mali-G57 MC2"
    private fun build(code: Long, name: String = "1.17", pkg: String = "org.ppsspp.ppsspp") =
        EmulatorBuild(pkg, "PPSSPP", name, code, emptyList())
    private fun seen(from: Long, to: Long, renderer: String = adreno, pauses: Boolean = true, route: String = "psp-ppsspp") =
        GraphicsObservation(route, "org.ppsspp.ppsspp", from, to, renderer, "Black screen in game", pauses, "test")

    /** INV-54: a newer build gets no observation's verdict by being newer, and another route never inherits one. */
    @Test fun noVersionWinsByBeingLatestAndNoRouteInheritsAnother() {
        val old = seen(100, 199)
        assertEquals(GraphicsMatch.Exact, GraphicsCatalog.match(old, "psp-ppsspp", build(150), adreno))
        assertEquals(GraphicsMatch.OtherVersion, GraphicsCatalog.match(old, "psp-ppsspp", build(250), adreno))
        assertEquals(GraphicsMatch.Unrelated, GraphicsCatalog.match(old, "psp-other", build(150), adreno))
        assertEquals(GraphicsMatch.Unrelated, GraphicsCatalog.match(old, "psp-ppsspp", build(150, pkg = "other.app"), adreno))
        val read = GraphicsCatalogRead.Read(1, listOf(old))
        assertNull("a newer build is not paused by an older build's observation",
            GraphicsCatalog.pausing(read, "psp-ppsspp", build(250), adreno))
    }

    /** INV-55: similar hardware is never the same hardware; an unknown GPU never matches anything. */
    @Test fun onlyTheExactGpuMatchesAndAnUnknownOneNeverPauses() {
        val read = GraphicsCatalogRead.Read(1, listOf(seen(100, 199)))
        assertEquals(GraphicsMatch.SimilarHardware, GraphicsCatalog.match(seen(100, 199), "psp-ppsspp", build(150), mali))
        assertEquals(GraphicsMatch.SimilarHardware, GraphicsCatalog.match(seen(100, 199), "psp-ppsspp", build(150), "Adreno (TM) 740 "))
        assertNull(GraphicsCatalog.pausing(read, "psp-ppsspp", build(150), mali))
        assertNull("an unread GPU never pauses", GraphicsCatalog.pausing(read, "psp-ppsspp", build(150), null))
    }

    /** INV-56 and INV-62: an observation that does not pause stays a report; nothing turns it into a verdict. */
    @Test fun anObservationThatDoesNotPauseNeverPausesEvenWhenExact() {
        val read = GraphicsCatalogRead.Read(1, listOf(seen(100, 199, pauses = false)))
        assertEquals(GraphicsMatch.Exact, GraphicsCatalog.match(seen(100, 199, pauses = false), "psp-ppsspp", build(150), adreno))
        assertNull(GraphicsCatalog.pausing(read, "psp-ppsspp", build(150), adreno))
        val both = GraphicsCatalogRead.Read(1, listOf(seen(100, 199, pauses = false), seen(100, 199)))
        assertEquals("the pausing one is found among others", true,
            GraphicsCatalog.pausing(both, "psp-ppsspp", build(150), adreno)?.pausesPlay)
    }

    /** INV-64: an unreadable catalog leaves Play usable. */
    @Test fun anUnreadableCatalogNeverPauses() {
        assertNull(GraphicsCatalog.pausing(GraphicsCatalogRead.Unreadable, "psp-ppsspp", build(150), adreno))
    }

    /** INV-56: steps checked for one version range say so outside it; an unreadable version is not checked. */
    @Test fun stepsAreCheckedOnlyFromTheirVersion() {
        val ppsspp = checkNotNull(GraphicsGuidance.of("org.ppsspp.ppsspp"))
        assertTrue(GraphicsGuidance.checked(ppsspp, build(1, "1.17")))
        assertTrue(GraphicsGuidance.checked(ppsspp, build(1, "v1.18.1-gold")))
        assertFalse(GraphicsGuidance.checked(ppsspp, build(1, "1.16.6")))
        assertFalse(GraphicsGuidance.checked(ppsspp, build(1, "nightly")))
        val unknown = checkNotNull(GraphicsGuidance.of("com.github.stenzek.duckstation"))
        assertFalse("no checked range means not checked", GraphicsGuidance.checked(unknown, build(1, "0.1")))
        assertEquals(DriverSupport.Unknown, unknown.support)
    }

    /** INV-57: every listed emulator's guidance is steps in its own app; none is a setting Goldenage writes. */
    @Test fun guidanceIsStepsOnlyAndEachEmulatorIsListedOnce() {
        val packages = GraphicsGuidance.EMULATORS.map { it.packageName }
        assertEquals(packages.size, packages.toSet().size)
        assertTrue(GraphicsGuidance.EMULATORS.all { it.steps != 0 && it.scope != 0 })
    }
}
