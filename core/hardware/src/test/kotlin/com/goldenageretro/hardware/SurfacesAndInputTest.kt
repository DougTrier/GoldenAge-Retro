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

// T-case coverage (baseline 649): T70 (INV-70), IA-21.
/** docs/baselines/IMPLEMENTATION-BASELINE-15.md §4: scripted synthetic topology and input fixtures. */
class SurfacesAndInputTest {

    /** Runs [events] from [start], returning every step, so fixtures read as the sequence they describe. */
    private fun script(start: LauncherState, vararg events: SurfaceEvent): List<SurfaceStep> {
        var state = start
        return events.map { LauncherSurfaces.apply(state, it).also { step -> state = step.state } }
    }

    private val twoScreens = LauncherSurfaces.apply(LauncherState.start(0), SurfaceEvent.SurfaceAppeared(SurfaceRole.Companion, 1)).state

    // --- Shared state and ownership ----------------------------------------------------------------

    @Test
    fun `a second screen appearing takes neither focus nor any action`() {
        assertEquals(SurfaceRole.Main, twoScreens.owner)
        assertEquals(LaunchGate.Idle, twoScreens.gate)
        assertEquals(1L, twoScreens.revision)
    }

    @Test
    fun `the controller moves selection only on the owner screen, and a touch transfers ownership`() {
        val steps = script(twoScreens,
            SurfaceEvent.Navigate(SurfaceRole.Companion, "zelda"),
            SurfaceEvent.Navigate(SurfaceRole.Main, "mario"),
            SurfaceEvent.Touch(SurfaceRole.Companion, "metroid"),
            SurfaceEvent.Navigate(SurfaceRole.Main, "kirby"))
        assertEquals(SurfaceOutcome.Ignored, steps[0].outcome)
        assertEquals("mario", steps[1].state.selected)
        assertEquals(SurfaceRole.Companion, steps[2].state.owner); assertEquals("metroid", steps[2].state.selected)
        assertEquals(SurfaceOutcome.Ignored, steps[3].outcome)
    }

    @Test
    fun `a companion resuming or loading an image never steals focus`() {
        val step = LauncherSurfaces.apply(twoScreens, SurfaceEvent.CompanionActivity(SurfaceRole.Companion))
        assertEquals(SurfaceOutcome.Ignored, step.outcome); assertEquals(SurfaceRole.Main, step.state.owner)
    }

    @Test
    fun `only one activation at a time across both screens and every input`() {
        val steps = script(twoScreens,
            SurfaceEvent.Activate(SurfaceRole.Main, "mario", "a1"),
            SurfaceEvent.Activate(SurfaceRole.Companion, "zelda", "a2"),
            SurfaceEvent.Activate(SurfaceRole.Main, "mario", "a3"),
            SurfaceEvent.GateFinished("a2"),
            SurfaceEvent.GateFinished("a1"),
            SurfaceEvent.Activate(SurfaceRole.Companion, "zelda", "a4"))
        assertEquals(SurfaceOutcome.Started("mario"), steps[0].outcome)
        assertEquals(SurfaceOutcome.Duplicate("mario"), steps[1].outcome)
        assertEquals(SurfaceOutcome.Duplicate("mario"), steps[2].outcome)
        // A stale completion for another activation never frees the gate.
        assertEquals(SurfaceOutcome.Ignored, steps[3].outcome)
        assertEquals(LaunchGate.Idle, steps[4].state.gate)
        assertEquals(SurfaceOutcome.Started("zelda"), steps[5].outcome)
    }

    @Test
    fun `losing the owner screen keeps the same target on the survivor, and its return reclaims nothing`() {
        val steps = script(twoScreens,
            SurfaceEvent.Touch(SurfaceRole.Companion, "metroid"),
            SurfaceEvent.SurfaceLost(SurfaceRole.Companion),
            SurfaceEvent.SurfaceAppeared(SurfaceRole.Companion, 4))
        assertEquals(SurfaceRole.Main, steps[1].state.owner); assertEquals("metroid", steps[1].state.selected)
        assertEquals(SurfaceRole.Main, steps[2].state.owner); assertEquals(LaunchGate.Idle, steps[2].state.gate)
        // The last screen can never be removed.
        assertEquals(SurfaceOutcome.LastSurface, LauncherSurfaces.apply(steps[1].state, SurfaceEvent.SurfaceLost(SurfaceRole.Main)).outcome)
    }

    @Test
    fun `recreation or return from a game never launches and keeps the selection`() {
        val busy = LauncherSurfaces.apply(twoScreens, SurfaceEvent.Activate(SurfaceRole.Main, "mario", "a1")).state
        val back = LauncherSurfaces.apply(busy, SurfaceEvent.Recreated).state
        assertEquals(LaunchGate.Idle, back.gate); assertEquals("mario", back.selected)
        assertEquals(SurfaceOutcome.Ignored, LauncherSurfaces.apply(back, SurfaceEvent.Recreated).outcome)
    }

    @Test
    fun `every change raises the revision both screens observe`() {
        val revisions = script(twoScreens, SurfaceEvent.Navigate(SurfaceRole.Main, "a"), SurfaceEvent.Touch(SurfaceRole.Companion, "b"),
            SurfaceEvent.CompanionActivity(SurfaceRole.Companion)).map { it.state.revision }
        assertEquals(listOf(2L, 3L, 3L), revisions)
    }

    // --- Held input and hotplug ------------------------------------------------------------------

    private val confirm = HeldControl(7, "Confirm")

    @Test
    fun `unplugging mid-hold clears the device and replugging starts neutral`() {
        var input = HeldInput().apply(InputEvent.Press(confirm)).state.startRepeat(confirm)
        assertTrue(confirm in input.repeating)
        input = input.apply(InputEvent.Disconnected(7)).state
        assertEquals(HeldInput(), input)
        input = input.apply(InputEvent.Reconnected(7)).state
        assertEquals(InputDecision.Accept, input.apply(InputEvent.Press(confirm)).decision)
    }

    @Test
    fun `a button held across an interruption must be released before it acts`() {
        var input = HeldInput().apply(InputEvent.Press(confirm)).state
        input = input.apply(InputEvent.Interrupted).state
        input = input.apply(InputEvent.Regained(setOf(confirm))).state
        assertEquals(InputDecision.IgnoreUntilReleased, input.apply(InputEvent.Press(confirm)).decision)
        assertEquals(input, input.startRepeat(confirm))
        input = input.apply(InputEvent.Release(confirm)).state
        assertEquals(InputDecision.Accept, input.apply(InputEvent.Press(confirm)).decision)
    }

    @Test
    fun `another device's controls are unaffected by one device unplugging`() {
        val other = HeldControl(9, "Back")
        val input = HeldInput().apply(InputEvent.Press(confirm)).state.apply(InputEvent.Press(other)).state
            .apply(InputEvent.Disconnected(7)).state
        assertEquals(setOf(other), input.held)
    }

    @Test
    fun `changing input mode clears repeat and activates nothing`() {
        val input = HeldInput().apply(InputEvent.Press(confirm)).state.startRepeat(confirm)
        val step = input.apply(InputEvent.InputModeChanged)
        assertEquals(InputDecision.Neutral, step.decision); assertTrue(step.state.repeating.isEmpty())
    }

    @Test
    fun `a touch whose target was recycled or whose touchscreen vanished is cancelled`() {
        val gesture = TouchGesture(place = 3, target = "mario")
        assertEquals(TouchOutcome.Activate, TouchGestures.release(gesture, "mario", true))
        assertEquals(TouchOutcome.Cancel, TouchGestures.release(gesture, "zelda", true))
        assertEquals(TouchOutcome.Cancel, TouchGestures.release(gesture, null, true))
        assertEquals(TouchOutcome.Cancel, TouchGestures.release(gesture, "mario", false))
    }
}
