/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic physics & invariant test suite for GoldenAge Tape portable cassette player (`HOP-TAPE-*`):
 * - Exact magnetic tape cross-sectional area conservation (`HOP-TAPE-MECH-001`, `HOP-TAPE-MECH-002`)
 * - Inverse pack-radius angular speed law (`omega = |v|/r`, smaller pack spins faster — `HOP-TAPE-MECH-003`)
 * - Side A ↔ Side B physical flip preserves canonical `x` and wound tape area (`HOP-TAPE-MECH-004`)
 * - Prefix-sum side-time <-> canonical `x` round-trip (`HOP-TAPE-MECH-005`)
 * - Orderly eject-while-playing head-retraction interlock & exclusive FF/RW (`HOP-TAPE-MECH-007`, `HOP-TAPE-INP-003`)
 * - 3-digit mechanical counter progression & reset (`HOP-TAPE-UI-001`)
 * - Synthesized cassette SFX determinism within native `kSfxSlots = 16` (`HOP-TAPE-SFX-001`)
 * - 1,000-step seeded abuse/fuzz verification
 */
class HopTapePlayerTest {

    @Test
    fun tapeCrossSectionalAreaIsStrictlyConservedAcrossAllPositions() {
        val r0Sq = HopTapePhysics.HUB_RADIUS_MM * HopTapePhysics.HUB_RADIUS_MM
        for (i in 0..100) {
            val x = i / 100f
            val spoolsA = HopTapePhysics.computeSpools(x, HopTapeSide.SIDE_A, HopTapePhysics.PLAY_LINEAR_SPEED_MM_S)
            val areaL = spoolsA.canonicalLeftMm * spoolsA.canonicalLeftMm - r0Sq
            val areaR = spoolsA.canonicalRightMm * spoolsA.canonicalRightMm - r0Sq
            assertEquals("Total tape area must be conserved at x=$x", HopTapePhysics.TOTAL_TAPE_AREA_MM2, areaL + areaR, 0.05f)
            assertTrue(spoolsA.screenLeftMm >= HopTapePhysics.HUB_RADIUS_MM)
            assertTrue(spoolsA.screenRightMm >= HopTapePhysics.HUB_RADIUS_MM)
        }
    }

    @Test
    fun smallerPackSpinsStrictlyFasterThanLargerPack() {
        // Near start of Side A (x = 0.05): left supply pack is full (slow), right take-up pack is small (fast!)
        val start = HopTapePhysics.computeSpools(0.05f, HopTapeSide.SIDE_A, HopTapePhysics.PLAY_LINEAR_SPEED_MM_S)
        assertTrue("Small right take-up (${start.screenRightOmegaRadPerSec}) must spin >2x faster than full left (${start.screenLeftOmegaRadPerSec})",
            start.screenRightOmegaRadPerSec > start.screenLeftOmegaRadPerSec * 2.0f)

        // Near end of Side A (x = 0.95): left supply pack is nearly empty (fast!), right take-up is full (slow)
        val end = HopTapePhysics.computeSpools(0.95f, HopTapeSide.SIDE_A, HopTapePhysics.PLAY_LINEAR_SPEED_MM_S)
        assertTrue("Nearly empty left supply (${end.screenLeftOmegaRadPerSec}) must spin >2x faster than full right (${end.screenRightOmegaRadPerSec})",
            end.screenLeftOmegaRadPerSec > end.screenRightOmegaRadPerSec * 2.0f)
    }

    @Test
    fun physicalSideFlipPreservesCanonicalXAndSwapsScreenPacks() {
        val m = HopTapeMachine()
        m.seatCassette("album-84", HopTapeSide.SIDE_A)
        // Advance to 70% across Side A (canonicalX = 0.70)
        repeat(10) { m.step(1f / 60f, enginePlaying = true, engineSideProgress = 0.70f, sideTotalSeconds = 900.0) }
        val beforeX = m.canonicalX
        val beforeSpools = HopTapePhysics.computeSpools(beforeX, HopTapeSide.SIDE_A, HopTapePhysics.PLAY_LINEAR_SPEED_MM_S)

        val newSide = m.flipCassetteSide()
        assertEquals(HopTapeSide.SIDE_B, newSide)
        assertEquals("Flipping cassette must NOT reset or alter canonical x (HOP-TAPE-MECH-004)", beforeX, m.canonicalX, 0.0001f)
        val afterSpools = HopTapePhysics.computeSpools(m.canonicalX, HopTapeSide.SIDE_B, HopTapePhysics.PLAY_LINEAR_SPEED_MM_S)
        assertEquals(beforeSpools.screenLeftMm, afterSpools.screenRightMm, 0.001f)
        assertEquals(beforeSpools.screenRightMm, afterSpools.screenLeftMm, 0.001f)
    }

    @Test
    fun sidePrefixSumsAndCanonicalRoundTripAreExact() {
        val durs = listOf(180.0, 240.0, 120.0, 300.0) // total 840s
        val progTrack2Mid = HopTapePhysics.trackTimeToSideProgress(durs, 1, 120.0) // 300 / 840
        assertEquals(300.0 / 840.0, progTrack2Mid.toDouble(), 0.001)
        val (idx, pos) = HopTapePhysics.resolveSideSeek(durs, progTrack2Mid * 840.0)
        assertEquals(1, idx)
        assertEquals(120.0, pos, 0.5)

        val xA = HopTapePhysics.sideProgressToCanonicalX(0.35f, HopTapeSide.SIDE_A)
        assertEquals(0.35f, HopTapePhysics.canonicalXToSideProgress(xA, HopTapeSide.SIDE_A), 0.0001f)
        val xB = HopTapePhysics.sideProgressToCanonicalX(0.35f, HopTapeSide.SIDE_B)
        assertEquals(0.65f, xB, 0.0001f)
        assertEquals(0.35f, HopTapePhysics.canonicalXToSideProgress(xB, HopTapeSide.SIDE_B), 0.0001f)
    }

    @Test
    fun ejectWhilePlayingRetractsHeadBeforeOpeningDoorAndCounterAdvances() {
        val m = HopTapeMachine()
        m.seatCassette("album-1985", HopTapeSide.SIDE_A)
        m.pressTransport(HopTapeButton.PLAY)
        repeat(60) { m.step(1f / 60f, enginePlaying = true, engineSideProgress = 0.25f, sideTotalSeconds = 600.0) }
        assertTrue("Head must be engaged during playback", m.headEngagement > 0.9f)
        assertTrue("Mechanical counter must advance during playback", m.counterDigits != "000")

        m.resetCounter()
        assertEquals("000", m.counterDigits)

        val stopRequired = m.requestEjectOrToggleDoor(audioCurrentlyPlaying = true)
        assertTrue("Eject while playing must demand audio stop first (HOP-TAPE-MECH-007)", stopRequired)
        assertEquals(HopTapeDoorState.CLOSED_LATCHED, m.doorState)

        repeat(120) { m.step(1f / 60f, enginePlaying = false, engineSideProgress = 0.25f, sideTotalSeconds = 600.0) }
        assertEquals(HopTapeDoorState.OPEN, m.doorState)
        assertEquals(0f, m.headEngagement, 0.01f)
    }

    @Test
    fun synthesizedTapeSfxAreDeterministicAndFitWithinNativeSlotBudget() {
        assertTrue("Total HopSound entries (${HopSound.entries.size}) must fit in kSfxSlots=16", HopSound.entries.size <= 16)
        val tapeSounds = listOf(
            HopSound.TAPE_DOOR_LATCH,
            HopSound.TAPE_PLAY_CLUNK,
            HopSound.TAPE_STOP_RELEASE,
            HopSound.TAPE_WIND_CLICK,
        )
        for (s in tapeSounds) {
            val a = HopSounds.render(s)
            val b = HopSounds.render(s)
            assertTrue(a.size > 1000)
            assertTrue(a.contentEquals(b))
            assertTrue(abs(a.last().toInt()) < 400)
        }
    }

    @Test
    fun choreographedCassetteFlipOpensDoorFlips180PreservingTapeAreaAndLatchesShut() {
        val m = HopTapeMachine()
        m.seatCassette("album-flip", HopTapeSide.SIDE_A)
        repeat(20) { m.step(1f / 60f, enginePlaying = true, engineSideProgress = 0.65f, sideTotalSeconds = 600.0) }
        val xBefore = m.canonicalX
        assertTrue(m.startCassetteFlipAnimation(audioCurrentlyPlaying = true))
        assertTrue(m.isFlipping)

        var sawOpenDoorMidFlip = false
        var completed = false
        repeat(150) {
            m.step(1f / 60f, enginePlaying = false, engineSideProgress = 0.65f, sideTotalSeconds = 600.0)
            if (m.doorAngleDeg >= HopTapePhysics.DOOR_OPEN_DEG - 1f) sawOpenDoorMidFlip = true
            if (m.consumeFlipCompleted()) completed = true
        }
        assertTrue("Door must open during 3D cassette flip", sawOpenDoorMidFlip)
        assertTrue("Flip animation must complete cleanly", completed)
        assertFalse(m.isFlipping)
        assertEquals(HopTapeSide.SIDE_B, m.activeSide)
        assertEquals(HopTapeDoorState.CLOSED_LATCHED, m.doorState)
        assertEquals("Flip animation must preserve canonical x strictly", xBefore, m.canonicalX, 0.0001f)
    }

    @Test
    fun solid3DCassetteFlipRetainsSubstantialPhysicalThicknessEdgeOn() {
        val body = HopCdBodyRect(left = 100f, top = 200f, width = 1040f, height = 690f)
        val edgePx = HopTapeCassette3D.projectedEdgeThicknessPx(body, 0.50f)
        assertTrue(
            "Edge-on 3D cassette must retain authentic Philips Compact Cassette thickness (>60px on Thor, got $edgePx)",
            edgePx > 60f,
        )
        val midPose = HopTapeCassette3D.computeFlipPose(body, 0.50f)
        assertEquals(90f, midPose.yawDeg, 0.5f)
        assertTrue("Cassette must lift substantially out of well during flip", midPose.lift > 0.95f)
    }

    @Test
    fun choreographed3DCassetteLoadOpensDoorDescendsOntoSpindlesAndLatchesShut() {
        val m = HopTapeMachine()
        m.startCassetteLoadAnimation("tape-1986", HopTapeSide.SIDE_A)
        assertTrue(m.isLoadingCassette)
        var sawOpen = false
        var sawDropClick = false
        repeat(150) {
            m.step(1f / 60f, enginePlaying = false, engineSideProgress = 0f, sideTotalSeconds = 600.0)
            if (m.doorAngleDeg >= HopTapePhysics.DOOR_OPEN_DEG - 1f) sawOpen = true
            if (HopSound.TAPE_WIND_CLICK in m.drainSfx()) sawDropClick = true
        }
        assertTrue(sawOpen)
        assertTrue(sawDropClick)
        assertFalse(m.isLoadingCassette)
        assertEquals(HopTapeDoorState.CLOSED_LATCHED, m.doorState)
        assertEquals(HopTapeOwner.SEATED, m.tapeOwner)
    }

    @Test
    fun thousandStepSeededFuzzMaintainsValidConservationAndBounds() {
        val m = HopTapeMachine()
        m.seatCassette("fuzz-tape", HopTapeSide.SIDE_A)
        val rng = Random(19850703)
        var playing = false
        for (i in 0 until 1000) {
            when (rng.nextInt(10)) {
                0 -> if (m.pressTransport(HopTapeButton.PLAY)) playing = true
                1 -> if (m.pressTransport(HopTapeButton.STOP)) playing = false
                2 -> if (m.pressTransport(HopTapeButton.FAST_FORWARD)) playing = false
                3 -> if (m.pressTransport(HopTapeButton.REWIND)) playing = false
                4 -> if (m.requestEjectOrToggleDoor(playing)) playing = false
                5 -> m.flipCassetteSide()
                6 -> m.cycleShellStyle()
                7 -> m.resetCounter()
                else -> Unit
            }
            m.step(rng.nextFloat() * 0.07f, enginePlaying = playing, engineSideProgress = rng.nextFloat(), sideTotalSeconds = 900.0)
            assertFalse(m.canonicalX.isNaN())
            assertTrue(m.canonicalX in 0f..1f)
            assertTrue(m.doorAngleDeg in 0f..HopTapePhysics.DOOR_OPEN_DEG)
            assertTrue(m.headEngagement in 0f..1f)
            assertEquals(3, m.counterDigits.length)
            m.drainSfx()
        }
    }

    @Test
    fun invHopTape010_doubleTapFlipFromOpenDoorExecutesExactlyOnceAndNeverLoops() {
        val m = HopTapeMachine()
        m.seatCassette("album-asia", HopTapeSide.SIDE_A)
        // 1. Double-tap lid to open door cleanly
        m.requestEjectOrToggleDoor(audioCurrentlyPlaying = false)
        repeat(60) { m.step(0.02f, enginePlaying = false, engineSideProgress = 0f, sideTotalSeconds = 1200.0) }
        assertEquals(HopTapeDoorState.OPEN, m.doorState)

        // 2. Double-tap exposed cassette -> single 180° flip animation starts
        m.startCassetteFlipAnimation(audioCurrentlyPlaying = false)
        assertTrue(m.isFlipping)
        var completions = 0
        repeat(200) {
            m.step(0.02f, enginePlaying = false, engineSideProgress = 0f, sideTotalSeconds = 1200.0)
            if (m.consumeFlipCompleted()) {
                completions++
                // Mirror HopScreen.loadCrateTrackIntoDeck guard: target side already matches activeSide!
                val targetIsSideB = m.activeSide == HopTapeSide.SIDE_B
                val tapeAlreadyOnTargetSide = (m.activeSide == HopTapeSide.SIDE_B) == targetIsSideB
                if (!m.isFlipping && !tapeAlreadyOnTargetSide) {
                    m.startCassetteFlipAnimation(audioCurrentlyPlaying = false)
                }
            }
        }
        assertEquals("INV-HOP-TAPE-010: flip must complete exactly once without re-triggering", 1, completions)
        assertFalse("INV-HOP-TAPE-010: flipActive must settle to false", m.isFlipping)
        assertEquals(HopTapeSide.SIDE_B, m.activeSide)
        assertEquals(HopTapeDoorState.CLOSED_LATCHED, m.doorState)
    }

    @Test
    fun invHopTape011_doorInterlockWindSeekAndDeckReconciliation() {
        val m = HopTapeMachine()
        m.seatCassette("album-arcade", HopTapeSide.SIDE_A)

        // 1. Open door, then switch into Tape while playing -> door latches closed & transport aligns to PLAYING
        assertFalse(m.requestEjectOrToggleDoor(audioCurrentlyPlaying = false))
        repeat(60) { m.step(0.02f, enginePlaying = false, engineSideProgress = 0f, sideTotalSeconds = 600.0) }
        assertEquals(HopTapeDoorState.OPEN, m.doorState)
        assertFalse(m.reconcileDeckEntry(audioPlaying = true, audioPaused = false, hasRecord = true))
        assertEquals(
            "INV-HOP-TAPE-011: live deck entry must close open door",
            HopTapeDoorState.CLOSED_LATCHED, m.doorState,
        )
        assertEquals(HopTapeTransport.PLAYING, m.transport)

        // 2. Fast-forward -> STOP preserves pending wind seek until Play commits
        assertTrue(m.pressTransport(HopTapeButton.STOP))
        assertTrue(m.pressTransport(HopTapeButton.FAST_FORWARD))
        assertTrue(m.hasPendingWindSeek)
        repeat(30) { m.step(0.02f, enginePlaying = false, engineSideProgress = 0f, sideTotalSeconds = 600.0) }
        assertTrue(m.pressTransport(HopTapeButton.STOP))
        assertTrue("INV-HOP-TAPE-011: pending wind seek must survive STOP until Play commits", m.hasPendingWindSeek)
        m.clearPendingWindSeek()
        assertFalse(m.hasPendingWindSeek)

        // 3. STOP retires pending autoplay during load while respecting mechanical door-closed interlock (`INV-GB-04`)
        m.startCassetteLoadAnimation("album-arcade", HopTapeSide.SIDE_A, autoPlayAfterLoad = true)
        assertTrue(m.isLoadingCassette)
        assertFalse("INV-HOP-TAPE-011: STOP during load returns false mechanically while retiring autoplay",
            m.pressTransport(HopTapeButton.STOP))
        assertFalse(m.wantsPlayback)
        // EJECT cancels the in-flight load cleanly and requests audio stop
        assertTrue("INV-HOP-TAPE-011: EJECT during load must cancel load and stop audio",
            m.requestEjectOrToggleDoor(audioCurrentlyPlaying = false))
        assertFalse(m.isLoadingCassette)

        // 4. Shell style bump advances observable stateRevision for dual-screen redraw
        val revBefore = m.stateRevision
        m.cycleShellStyle()
        assertTrue("INV-HOP-TAPE-011: cycleShellStyle must advance stateRevision", m.stateRevision > revBefore)

        // 5. Leaving Tape deck mid-wind/load retires active wind & autoplay cleanly
        m.startCassetteLoadAnimation("album-arcade", HopTapeSide.SIDE_A, autoPlayAfterLoad = true)
        m.onDeckExit()
        assertFalse(m.isLoadingCassette)
        assertFalse(m.wantsPlayback)
    }
}
