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
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/baselines/IMPLEMENTATION-BASELINE-14.md §4. */
class ArrangementResolverTest {
    private val unknown = Observed.Unknown(UnknownReason.NotExposed)

    private fun display(id: Int, product: String?, size: Pair<Float, Float>, isDefault: Boolean = false, name: String? = null,
        state: DisplayState = DisplayState.On, private: Boolean = false) = DisplayObservation(
        sessionId = id, isDefault = isDefault, valid = true, name = Observed.text(name, UnknownReason.NotExposed),
        state = Observed.Known(state), private = private, presentation = !isDefault, secure = false,
        builtIn = if (isDefault) Observed.Known(true) else unknown, productName = Observed.text(product, UnknownReason.NotExposed),
        currentMode = Observed.Known(DisplayMode(1920, 1080, 60f)), supportedModes = unknown, densityDpi = Observed.Known(320),
        physicalSizeMm = Observed.Known(size), rotationDegrees = Observed.Known(0))

    private val device = DeviceFields(Observed.text("Flip"), Observed.text("flip"), Observed.text("board"),
        Observed.Known(listOf("arm64-v8a")), Observed.text("fp"), Observed.Unknown(UnknownReason.ApiUnavailable))
    private val input = InputObservation(1, 2, false, Observed.Known(true))
    private fun observe(vararg displays: DisplayObservation) = CapabilityObservation.bounded(device, displays.toList(), input)

    // The owner's handheld: a built-in bottom panel and a top panel, plus a TV dock.
    private val bottom = display(0, "Bottom", 55f to 90f, isDefault = true)
    private val top = display(1, "Top", 60f to 100f)
    private val tv = display(2, "Living Room TV", 600f to 1000f)
    private val handheld = Arrangement(mapOf(Label.One to DisplaySignature.of(bottom), Label.Two to DisplaySignature.of(top)),
        PhysicalLayout.Vertical(Label.Two, Label.One), ContentRoles(gamesOn = Label.Two, libraryOn = Label.One))
    private val docked = Arrangement(mapOf(Label.One to DisplaySignature.of(bottom), Label.Two to DisplaySignature.of(tv)),
        PhysicalLayout.SideBySide(Label.One, Label.Two), ContentRoles(gamesOn = Label.Two, libraryOn = Label.One))

    @Test
    fun `a confirmed record with all its screens present is applied`() {
        val result = ArrangementResolver.resolve(observe(bottom, top), listOf(handheld), false)
        assertEquals(Resolution.Apply(handheld, mapOf(Label.One to 0, Label.Two to 1), MatchConfidence.Confirmed), result)
    }

    @Test
    fun `losing a screen keeps its record untouched and returning restores it`() {
        val lost = ArrangementResolver.resolve(observe(bottom), listOf(handheld), false)
        assertEquals(Resolution.SingleScreen(0, listOf(handheld)), lost)
        // The top screen returns under a new session ID: the saved roles come back without re-choosing.
        val back = ArrangementResolver.resolve(observe(bottom, top.copy(sessionId = 7)), listOf(handheld), false)
        assertEquals(Resolution.Apply(handheld, mapOf(Label.One to 0, Label.Two to 7), MatchConfidence.Confirmed), back)
    }

    @Test
    fun `a screen discovered late is just a new resolution`() {
        assertTrue(ArrangementResolver.resolve(observe(bottom), listOf(handheld), false) is Resolution.SingleScreen)
        assertTrue(ArrangementResolver.resolve(observe(bottom, top), listOf(handheld), false) is Resolution.Apply)
    }

    @Test
    fun `identical panels are asked about, never guessed`() {
        // A second panel identical to the saved top screen appears: both fit label Two equally.
        val twin = top.copy(sessionId = 5)
        assertEquals(Resolution.NeedsIdentification(setOf(1, 5)), ArrangementResolver.resolve(observe(bottom, top, twin), listOf(handheld), false))
    }

    @Test
    fun `two truly identical external panels cannot be saved as different labels, so they return through setup`() {
        val a = display(3, null, 60f to 100f, name = "Panel"); val b = display(4, null, 60f to 100f, name = "Panel")
        assertTrue(runCatching { Arrangement(mapOf(Label.One to DisplaySignature.of(a), Label.Two to DisplaySignature.of(b)),
            PhysicalLayout.Vertical(Label.One, Label.Two), ContentRoles(Label.One, Label.Two)) }.isFailure)
        assertEquals(Resolution.NeedsSetup(setOf(3, 4)), ArrangementResolver.resolve(observe(a, b), emptyList(), false))
    }

    @Test
    fun `docking and undocking use separate records and neither is rewritten`() {
        val records = listOf(handheld, docked)
        val atDock = ArrangementResolver.resolve(observe(bottom, tv), records, false)
        assertEquals(Resolution.Apply(docked, mapOf(Label.One to 0, Label.Two to 2), MatchConfidence.Confirmed), atDock)
        val away = ArrangementResolver.resolve(observe(bottom, top), records, false)
        assertEquals(Resolution.Apply(handheld, mapOf(Label.One to 0, Label.Two to 1), MatchConfidence.Confirmed), away)
        // An unknown TV with no record is offered for setup, never taken over.
        val strangeTv = display(3, "Hotel TV", 700f to 1200f)
        assertEquals(Resolution.NeedsSetup(setOf(0, 3)), ArrangementResolver.resolve(observe(bottom, strangeTv), listOf(handheld), false))
    }

    @Test
    fun `with three screens a fitting pair is applied and the rest are left alone`() {
        val result = ArrangementResolver.resolve(observe(bottom, top, tv), listOf(handheld), false)
        assertEquals(Resolution.Apply(handheld, mapOf(Label.One to 0, Label.Two to 1), MatchConfidence.Confirmed), result)
        // With no fitting record, all usable screens are listed for the chooser.
        val other = display(4, "Other", 500f to 900f)
        assertEquals(Resolution.NeedsSetup(setOf(0, 2, 4)), ArrangementResolver.resolve(observe(bottom, tv, other), emptyList(), false))
    }

    @Test
    fun `two records fitting equally are a question, not a choice`() {
        val relabelled = Arrangement(mapOf(Label.One to DisplaySignature.of(top), Label.Two to DisplaySignature.of(bottom)),
            PhysicalLayout.Vertical(Label.One, Label.Two), ContentRoles(Label.One, Label.Two))
        val result = ArrangementResolver.resolve(observe(bottom, top), listOf(handheld, relabelled), false)
        assertEquals(Resolution.NeedsIdentification(setOf(0, 1)), result)
    }

    @Test
    fun `nothing moves under a running game`() {
        val onScreen = ArrangementResolver.resolve(observe(bottom, top), listOf(handheld), false)
        // The top screen disappears mid-game, but the launcher was on the bottom one: defer.
        val deferred = ArrangementResolver.resolve(observe(bottom), listOf(handheld), true, onScreen, launcherSessionId = 0)
        assertEquals(Resolution.Deferred(onScreen), deferred)
        // A screen arriving mid-game is also deferred.
        val single = ArrangementResolver.resolve(observe(bottom), listOf(handheld), false)
        assertEquals(Resolution.Deferred(single), ArrangementResolver.resolve(observe(bottom, top), listOf(handheld), true, single, 0))
        // Unchanged resolution during gameplay is simply returned.
        assertEquals(onScreen, ArrangementResolver.resolve(observe(bottom, top), listOf(handheld), true, onScreen, 0))
    }

    @Test
    fun `the launcher survives losing its own screen during a game`() {
        val onScreen = ArrangementResolver.resolve(observe(bottom, top), listOf(handheld), false)
        val moved = ArrangementResolver.resolve(observe(bottom), listOf(handheld), true, onScreen, launcherSessionId = 1)
        assertEquals(Resolution.SingleScreen(0, listOf(handheld)), moved)
    }

    @Test
    fun `there is always a surface when the default display is observed`() {
        val off = display(0, "Bottom", 55f to 90f, isDefault = true, state = DisplayState.Off)
        assertEquals(Resolution.SingleScreen(0, listOf(handheld)), ArrangementResolver.resolve(observe(off), listOf(handheld), false))
        assertEquals(Resolution.NoSurface, ArrangementResolver.resolve(observe(top.copy(private = true)), emptyList(), false))
    }

    @Test
    fun `results never depend on display or record order`() {
        val records = listOf(handheld, docked)
        for (displays in listOf(listOf(bottom, top, tv), listOf(tv, top, bottom), listOf(top, tv, bottom))) {
            for (recordOrder in listOf(records, records.reversed())) {
                val result = ArrangementResolver.resolve(observe(*displays.toTypedArray()), recordOrder, false)
                assertTrue(result.toString(), result is Resolution.NeedsIdentification || result is Resolution.Apply)
                assertEquals(ArrangementResolver.resolve(observe(bottom, top, tv), records, false), result)
            }
        }
    }
}
