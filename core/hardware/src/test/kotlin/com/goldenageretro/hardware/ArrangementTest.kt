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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** docs/baselines/IMPLEMENTATION-BASELINE-12.md §7. */
class ArrangementTest {
    private val unknown = Observed.Unknown(UnknownReason.NotExposed)

    private fun observation(id: Int, product: String? = null, builtIn: Boolean? = null, size: Pair<Float, Float>? = null,
        modes: List<DisplayMode>? = null, name: String? = null, rotation: Int = 0) = DisplayObservation(
        sessionId = id, isDefault = id == 0, valid = true, name = Observed.text(name, UnknownReason.NotExposed),
        state = Observed.Known(DisplayState.On), private = false, presentation = false, secure = false,
        builtIn = builtIn?.let { Observed.Known(it) } ?: unknown, productName = Observed.text(product, UnknownReason.NotExposed),
        currentMode = Observed.Known(DisplayMode(1920, 1080, 60f)), supportedModes = modes?.let { Observed.Known(it) } ?: unknown,
        densityDpi = Observed.Known(320), physicalSizeMm = size?.let { Observed.Known(it) } ?: unknown,
        rotationDegrees = Observed.Known(rotation))

    private fun sig(product: String? = null, builtIn: Boolean? = null, size: Pair<Int, Int>? = null, name: String? = null) =
        DisplaySignature(product, builtIn, size, null, name)

    private fun candidates(vararg pairs: Pair<Int, DisplaySignature>) = pairs.map { ObservedCandidate(it.first, it.second) }

    // --- Signatures ------------------------------------------------------------------------------

    @Test
    fun `rotation never creates a new display`() {
        val landscape = observation(3, size = 120.4f to 68.6f, modes = listOf(DisplayMode(1920, 1080, 59.94f)))
        val portrait = observation(9, size = 68.6f to 120.4f, modes = listOf(DisplayMode(1080, 1920, 60.02f)), rotation = 90)
        assertEquals(DisplaySignature.of(landscape), DisplaySignature.of(portrait))
        assertEquals(69 to 120, DisplaySignature.of(landscape).sizeMm)
    }

    @Test
    fun `the session id and current mode never reach the signature`() {
        val a = observation(0, product = "Panel", size = 60f to 100f)
        val b = a.copy(sessionId = 42, currentMode = Observed.Known(DisplayMode(640, 480, 30f)))
        assertEquals(DisplaySignature.of(a), DisplaySignature.of(b))
    }

    // --- Matching ---------------------------------------------------------------------------------

    @Test
    fun `strong agreement on a confirmed arrangement is confirmed, otherwise probable`() {
        val saved = mapOf(Label.One to sig(product = "Top Panel", size = 60 to 100))
        val observed = candidates(5 to sig(product = "Top Panel", size = 60 to 100))
        assertEquals(LabelMatch.Assigned(5, MatchConfidence.Confirmed), DisplayMatching.match(saved, true, observed)[Label.One])
        assertEquals(LabelMatch.Assigned(5, MatchConfidence.Probable), DisplayMatching.match(saved, false, observed)[Label.One])
        // Moderate-only agreement is probable even after confirmation.
        val moderate = mapOf(Label.One to sig(size = 60 to 100))
        assertEquals(LabelMatch.Assigned(5, MatchConfidence.Probable), DisplayMatching.match(moderate, true, candidates(5 to sig(size = 60 to 100)))[Label.One])
    }

    @Test
    fun `one contradiction beats any number of agreements`() {
        val saved = mapOf(Label.One to sig(product = "A", builtIn = true, size = 60 to 100, name = "Main"))
        val observed = candidates(1 to sig(product = "B", builtIn = true, size = 60 to 100, name = "Main"))
        assertEquals(LabelMatch.Unknown, DisplayMatching.match(saved, true, observed)[Label.One])
    }

    @Test
    fun `unknown signals never match, even when both are unknown`() {
        val saved = mapOf(Label.One to sig())
        assertEquals(LabelMatch.Unknown, DisplayMatching.match(saved, true, candidates(1 to sig()))[Label.One])
    }

    @Test
    fun `identical panels tie and nothing is assigned`() {
        val panel = sig(size = 60 to 100, name = "Panel")
        val saved = mapOf(Label.One to panel, Label.Two to sig(size = 60 to 100, name = "Other"))
        val result = DisplayMatching.match(saved, true, candidates(1 to panel, 2 to panel))
        assertEquals(LabelMatch.Ambiguous(setOf(1, 2)), result[Label.One])
    }

    @Test
    fun `one display that best fits two labels is assigned to neither`() {
        val saved = mapOf(Label.One to sig(size = 60 to 100), Label.Two to sig(size = 60 to 100, name = "Two"))
        val result = DisplayMatching.match(saved, true, candidates(7 to sig(size = 60 to 100, name = "Two")))
        assertEquals(LabelMatch.Ambiguous(setOf(7)), result[Label.One]); assertEquals(LabelMatch.Ambiguous(setOf(7)), result[Label.Two])
    }

    @Test
    fun `matching never depends on input order`() {
        val saved = mapOf(Label.One to sig(product = "Top", size = 60 to 100), Label.Two to sig(product = "Bottom", size = 60 to 100))
        val observed = candidates(4 to sig(product = "Bottom", size = 60 to 100), 9 to sig(product = "Top", size = 60 to 100),
            2 to sig(product = "Dock", size = 300 to 500))
        val expected = mapOf(Label.One to LabelMatch.Assigned(9, MatchConfidence.Confirmed), Label.Two to LabelMatch.Assigned(4, MatchConfidence.Confirmed))
        for (order in listOf(observed, observed.reversed(), listOf(observed[1], observed[2], observed[0]))) {
            assertEquals(expected, DisplayMatching.match(saved, true, order))
        }
        // Reassigned session IDs change nothing but the addresses returned.
        val renumbered = candidates(40 to sig(product = "Bottom", size = 60 to 100), 90 to sig(product = "Top", size = 60 to 100))
        assertEquals(mapOf(Label.One to LabelMatch.Assigned(90, MatchConfidence.Confirmed), Label.Two to LabelMatch.Assigned(40, MatchConfidence.Confirmed)),
            DisplayMatching.match(saved, true, renumbered))
    }

    // --- Arrangement model ----------------------------------------------------------------------------

    private val top = sig(product = "Top", size = 60 to 100)
    private val bottom = sig(product = "Bottom", size = 55 to 90)
    private val dock = sig(product = "TV", builtIn = false, size = 600 to 1000)
    private val handheld = Arrangement(mapOf(Label.One to bottom, Label.Two to top), PhysicalLayout.Vertical(Label.Two, Label.One),
        ContentRoles(gamesOn = Label.Two, libraryOn = Label.One))

    @Test
    fun `layout and content roles change independently`() {
        val swappedRoles = handheld.withRoles(ContentRoles(Label.One, Label.Two))
        assertEquals(handheld.layout, swappedRoles.layout)
        val flipped = handheld.withLayout(PhysicalLayout.Vertical(Label.One, Label.Two))
        assertEquals(handheld.roles, flipped.roles)
    }

    @Test
    fun `handheld and docked are separate configurations`() {
        val docked = Arrangement(mapOf(Label.One to bottom, Label.Two to dock), PhysicalLayout.SideBySide(Label.One, Label.Two),
            ContentRoles(Label.Two, Label.One))
        assertNotEquals(handheld.configurationKey, docked.configurationKey)
        // The key is a function of the display set, not of label order or layout.
        val relabelled = Arrangement(mapOf(Label.One to top, Label.Two to bottom), PhysicalLayout.Vertical(Label.One, Label.Two), ContentRoles(Label.One, Label.Two))
        assertEquals(handheld.configurationKey, relabelled.configurationKey)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a layout cannot name an unlabelled display`() {
        Arrangement(mapOf(Label.One to top), PhysicalLayout.Vertical(Label.One, Label.Two), ContentRoles(Label.One, Label.One))
    }

    // --- Preview state machine ------------------------------------------------------------------------

    private val start = ArrangementState.Settled(handheld, null)
    private val flipped = handheld.withLayout(PhysicalLayout.Vertical(Label.One, Label.Two))

    @Test
    fun `confirm inside the window is the only thing that persists`() {
        val previewing = ArrangementPreview.propose(start, flipped, 1_000, false)
        assertEquals(PreviewOutcome.Previewing, previewing.outcome)
        val confirmed = ArrangementPreview.confirm(previewing.state, 15_999)
        assertEquals(PreviewOutcome.Confirmed(flipped, handheld), confirmed.outcome)
        assertEquals(ArrangementState.Settled(flipped, handheld), confirmed.state)
    }

    @Test
    fun `a repeated confirm or undo after settling changes nothing (AV-02)`() {
        val settled = ArrangementPreview.confirm(ArrangementPreview.propose(start, flipped, 1_000, false).state, 2_000).state
        assertEquals(PreviewStep(settled, PreviewOutcome.Ignored), ArrangementPreview.confirm(settled, 2_010))
        assertEquals(PreviewStep(settled, PreviewOutcome.Ignored), ArrangementPreview.cancel(settled))
    }

    @Test
    fun `elapsing is not consent, and a late confirm is refused`() {
        val previewing = ArrangementPreview.propose(start, flipped, 1_000, false).state
        assertEquals(PreviewOutcome.Previewing, ArrangementPreview.tick(previewing, 15_999).outcome)
        assertEquals(PreviewStep(start, PreviewOutcome.Reverted), ArrangementPreview.tick(previewing, 16_000))
        assertEquals(PreviewStep(start, PreviewOutcome.Reverted), ArrangementPreview.confirm(previewing, 16_000))
    }

    @Test
    fun `cancel restores at once`() {
        val previewing = ArrangementPreview.propose(start, flipped, 1_000, false).state
        assertEquals(PreviewStep(start, PreviewOutcome.Reverted), ArrangementPreview.cancel(previewing))
    }

    @Test
    fun `interaction extends the window a bounded number of times`() {
        var state = ArrangementPreview.propose(start, flipped, 0, false).state
        var now = 0L
        repeat(ArrangementPreview.MAX_EXTENSIONS) { now += 10_000; state = ArrangementPreview.interact(state, now).state }
        val deadline = (state as ArrangementState.Previewing).deadlineMs
        assertEquals(now + ArrangementPreview.WINDOW_MS, deadline)
        state = ArrangementPreview.interact(state, now + 1_000).state
        assertEquals(deadline, (state as ArrangementState.Previewing).deadlineMs)
        assertEquals(PreviewOutcome.Reverted, ArrangementPreview.tick(state, deadline).outcome)
    }

    @Test
    fun `undo is itself a preview, and undoing an undo works`() {
        val settled = ArrangementPreview.confirm(ArrangementPreview.propose(start, flipped, 0, false).state, 1).state
        val undoing = ArrangementPreview.undo(settled, 10, false)
        assertEquals(PreviewOutcome.Previewing, undoing.outcome)
        assertEquals(handheld, (undoing.state as ArrangementState.Previewing).candidate)
        // Left alone, the undo preview reverts to the arrangement the user had confirmed.
        assertEquals(settled, ArrangementPreview.tick(undoing.state, 10 + ArrangementPreview.WINDOW_MS).state)
        val undone = ArrangementPreview.confirm(undoing.state, 20)
        assertEquals(ArrangementState.Settled(handheld, flipped), undone.state)
        assertEquals(PreviewOutcome.Ignored, ArrangementPreview.undo(start, 0, false).outcome)
    }

    @Test
    fun `nothing moves under a running game`() {
        assertEquals(PreviewStep(start, PreviewOutcome.Deferred), ArrangementPreview.propose(start, flipped, 0, true))
        val settled = ArrangementState.Settled(flipped, handheld)
        assertEquals(PreviewStep(settled, PreviewOutcome.Deferred), ArrangementPreview.undo(settled, 0, true))
    }

    @Test
    fun `a new proposal during a preview keeps the original restore point`() {
        val first = ArrangementPreview.propose(start, flipped, 0, false).state
        val sideBySide = handheld.withLayout(PhysicalLayout.SideBySide(Label.One, Label.Two))
        val second = ArrangementPreview.propose(first, sideBySide, 5_000, false).state as ArrangementState.Previewing
        assertEquals(sideBySide, second.candidate); assertEquals(start, second.previous)
        assertTrue(second.deadlineMs == 5_000 + ArrangementPreview.WINDOW_MS)
    }
}
