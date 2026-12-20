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
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic unit & abuse verification for GoldenAge Digital portable CD player invariants (`HOP-CD-*`):
 * - Inside-out CLV optical pickup geometry (`r(p) = sqrt(r_start^2 + p*(r_end^2 - r_start^2))`)
 * - Closed-lid opaque disc occlusion (`HOP-CD-GFX-001`)
 * - Eject-while-playing spin-down interlock (`HOP-CD-MECH-002`, `HOP-CD-AUD-004`)
 * - Single-owner disc custody & HOLD lock safety (`HOP-CD-MECH-003`)
 * - Authoritative LCD formatting with `--:--` on unknown metadata (`HOP-CD-AUD-006`)
 * - Deterministic synthesized CD mechanical SFX (`HOP-CD-SFX-001`)
 * - 1,000-step seeded abuse/cancel/rapid-toggle fuzzing
 */
class HopCdPlayerTest {

    @Test
    fun opticalPickupTracksInsideOutAndClvRpmDecreasesTowardOuterRim() {
        val r0 = HopCdOptics.pickupRadiusMm(0f)
        val rHalf = HopCdOptics.pickupRadiusMm(0.5f)
        val r1 = HopCdOptics.pickupRadiusMm(1f)
        assertEquals(HopCdOptics.R_START_MM, r0, 0.001f)
        assertEquals(HopCdOptics.R_END_MM, r1, 0.001f)
        val expectedMid = sqrt((25f * 25f + 58f * 58f) / 2f)
        assertEquals(expectedMid, rHalf, 0.01f)
        // Constant linear velocity: inner lead-in spins noticeably faster (~477 RPM) than outer rim (~206 RPM)
        val rpmInner = HopCdOptics.clvVisualRpm(0f)
        val rpmOuter = HopCdOptics.clvVisualRpm(1f)
        assertTrue("Inner RPM ($rpmInner) must be > 440", rpmInner > 440f)
        assertTrue("Outer RPM ($rpmOuter) must be < 220", rpmOuter < 220f)
        assertTrue("CLV RPM must decrease monotonically outward", rpmInner > HopCdOptics.clvVisualRpm(0.5f) && HopCdOptics.clvVisualRpm(0.5f) > rpmOuter)
    }

    @Test
    fun closedOpaqueLidStrictlyOccludesSeatedDiscAndInnerFaceAppearsPastGrazingAngle() {
        val closed = HopCdOptics.lidPose(0f)
        assertTrue("Closed opaque lid must completely occlude disc (HOP-CD-GFX-001)", closed.discOccluded)
        assertFalse(closed.showingInner)

        val ajar = HopCdOptics.lidPose(25f)
        assertFalse(ajar.discOccluded)
        assertFalse(ajar.showingInner)

        val open = HopCdOptics.lidPose(95f)
        assertFalse(open.discOccluded)
        assertTrue(open.showingInner)
    }

    @Test
    fun ejectWhilePlayingStopsAndSpinsDownBeforeUnlatchingLid() {
        val m = HopCdMachine()
        m.bindSeatedAlbum("album-1992")
        // Spin up and play at steady CLV
        repeat(120) { m.step(1f / 60f, enginePlaying = true, enginePaused = false, trackProgress = 0.2f) }
        assertTrue("Visual RPM must be spinning while playing", m.visualRpm > 250f)
        assertEquals(HopCdLidState.CLOSED_LATCHED, m.lidState)

        // User taps EJECT while playing -> MUST request audio stop first and NOT open lid immediately!
        val mustStopAudio = m.requestEjectOrToggleLid(audioCurrentlyPlaying = true)
        assertTrue("Eject while playing must demand engine stop first (HOP-CD-AUD-004)", mustStopAudio)
        assertEquals(HopCdLidState.CLOSED_LATCHED, m.lidState)
        assertEquals(HopCdOpticalState.SPIN_DOWN, m.opticalState)

        // Step while decelerating -> lid stays latched until disc is nearly stopped, then opens cleanly to 95 deg!
        var openedWhileSpinningFast = false
        repeat(180) {
            m.step(1f / 60f, enginePlaying = false, enginePaused = false, trackProgress = 0.2f)
            if (m.lidState != HopCdLidState.CLOSED_LATCHED && m.visualRpm > 10f) {
                openedWhileSpinningFast = true
            }
        }
        assertFalse("Lid must never open onto a rapidly spinning disc (HOP-CD-MECH-002)", openedWhileSpinningFast)
        assertEquals(HopCdLidState.OPEN, m.lidState)
        assertEquals(HopCdOptics.LID_OPEN_DEG, m.lidAngleDeg, 0.2f)
        assertTrue(m.drainSfx().contains(HopSound.CD_LID_UNLATCH))
    }

    @Test
    fun holdSwitchBlocksTransportAndLidActionsAndShowsHoldOnLcd() {
        val m = HopCdMachine()
        m.bindSeatedAlbum("album-hold")
        m.toggleHold()
        assertTrue(m.holdLocked)
        assertFalse(m.onTransportButton(HopCdButton.PLAY))
        assertFalse(m.onTransportButton(HopCdButton.NEXT))
        assertFalse(m.requestEjectOrToggleLid(audioCurrentlyPlaying = false))
        assertEquals(HopCdLidState.CLOSED_LATCHED, m.lidState)

        val lcd = HopCdOptics.formatLcd(
            lidState = m.lidState,
            discOwner = m.discOwner,
            opticalState = m.opticalState,
            holdLocked = m.holdLocked,
            trackIndexZeroBased = 0,
            trackCount = 10,
            positionSeconds = 42.0,
            durationSeconds = 240.0,
            playing = true,
            paused = false,
            nonCanonicalVinylState = false,
        )
        assertEquals("HOLD", lcd.statusText)
        assertTrue(lcd.holdActive)
    }

    @Test
    fun lcdNeverFabricatesUnknownDurationOrMissingDiscMetadata() {
        val unknownDur = HopCdOptics.formatLcd(
            lidState = HopCdLidState.CLOSED_LATCHED,
            discOwner = HopCdDiscOwner.SEATED_IN_PLAYER,
            opticalState = HopCdOpticalState.READY,
            holdLocked = false,
            trackIndexZeroBased = 2,
            trackCount = 11,
            positionSeconds = 0.0,
            durationSeconds = 0.0,
            playing = false,
            paused = false,
            nonCanonicalVinylState = false,
        )
        assertEquals("TR 03", unknownDur.trackText)
        assertEquals("--:--", unknownDur.timeText)

        val noDisc = HopCdOptics.formatLcd(
            lidState = HopCdLidState.CLOSED_LATCHED,
            discOwner = HopCdDiscOwner.IN_CASE,
            opticalState = HopCdOpticalState.IDLE,
            holdLocked = false,
            trackIndexZeroBased = 0,
            trackCount = 11,
            positionSeconds = 12.0,
            durationSeconds = 180.0,
            playing = false,
            paused = false,
            nonCanonicalVinylState = false,
        )
        assertEquals("TR --", noDisc.trackText)
        assertEquals("NO DISC", noDisc.statusText)
        assertEquals("--:--", noDisc.timeText)
    }

    @Test
    fun synthesizedCdMechanicalSfxAreDeterministicFiniteAndWithinSlotBudget() {
        assertTrue("All HopSound ordinals must fit inside native kSfxSlots=16", HopSound.entries.size <= 16)
        val cdSounds = listOf(
            HopSound.CD_LID_UNLATCH,
            HopSound.CD_LID_CLOSE,
            HopSound.CD_DISC_SEAT,
            HopSound.CD_OPTICAL_SEEK,
            HopSound.CD_SPIN_UP,
        )
        for (sound in cdSounds) {
            val a = HopSounds.render(sound)
            val b = HopSounds.render(sound)
            assertTrue("${sound.name} must produce non-empty PCM", a.size > 1000)
            assertTrue("${sound.name} must be deterministic", a.contentEquals(b))
            // Tail must taper cleanly to near-zero (zero click artifact)
            assertTrue("${sound.name} tail must taper", abs(a.last().toInt()) < 400)
        }
    }

    @Test
    fun discQueueStaysStrictlyInsideLoadedCdAndMatchesTracklistOneHundredPercent() {
        val a1Keys = (1..11).map { "content://music/AlbumOne/$it" }
        val a2Keys = (1..10).map { "content://music/AlbumTwo/$it" }
        val a3Keys = (1..17).map { "content://music/AlbumThree/$it" }
        val allKeys = a1Keys + a2Keys + a3Keys

        // Track 1 of AlbumTwo sits at global index 11, yet LCD formats strictly from album-relative index 0 -> TR 01!
        val lcdFirst = HopCdOptics.formatLcd(
            lidState = HopCdLidState.CLOSED_LATCHED,
            discOwner = HopCdDiscOwner.SEATED_IN_PLAYER,
            opticalState = HopCdOpticalState.PLAY_VISUAL,
            holdLocked = false,
            trackIndexZeroBased = a2Keys.indexOf(a2Keys.first()),
            trackCount = a2Keys.size,
            positionSeconds = 12.0,
            durationSeconds = 210.0,
            playing = true,
            paused = false,
            nonCanonicalVinylState = false,
        )
        assertEquals("TR 01", lcdFirst.trackText)

        // PREV on Track 1 of AlbumTwo MUST stay on Track 1 (global 11), NEVER jump back into AlbumOne!
        assertEquals(11, HopDiscQueue.stepGlobalIndexByKeys(a2Keys, allKeys, a2Keys.first(), -1))

        // NEXT from Track 1 -> Track 2 (global 12)
        assertEquals(12, HopDiscQueue.stepGlobalIndexByKeys(a2Keys, allKeys, a2Keys.first(), +1))

        // Track 10 of AlbumTwo sits at global index 20 -> NEXT past final track MUST return -1 (NEVER roll into AlbumThree)!
        assertEquals(-1, HopDiscQueue.stepGlobalIndexByKeys(a2Keys, allKeys, a2Keys.last(), +1))
    }

    @Test
    fun choreographed3DDiscLoadOpensLidProjectsThickPolycarbonateRimAndLatchesShut() {
        val m = HopCdMachine()
        assertTrue(m.startDiscLoadAnimation("cd-1992"))
        assertTrue(m.isLoadingDisc)
        val body = HopCdBodyRect(left = 100f, top = 160f, width = 1040f, height = 727f)
        val rimPx = HopCdDisc3D.extrudedRimThicknessPx(body, 0.35f)
        assertTrue("3D loading CD must retain visible polycarbonate edge thickness (>6px, got $rimPx)", rimPx > 6f)

        var sawOpenLid = false
        val eventTimesSec = LinkedHashMap<HopSound, Float>()
        var elapsed = 0f
        for (sfx in m.drainSfx()) eventTimesSec.putIfAbsent(sfx, 0f)
        repeat(220) {
            val dt = 1f / 60f
            m.step(dt, enginePlaying = false, enginePaused = false, trackProgress = 0f)
            elapsed += dt
            if (m.lidAngleDeg >= HopCdOptics.LID_OPEN_DEG - 1f) sawOpenLid = true
            for (sfx in m.drainSfx()) eventTimesSec.putIfAbsent(sfx, elapsed)
        }
        assertTrue(sawOpenLid)
        assertTrue(HopSound.CD_LID_UNLATCH in eventTimesSec)
        assertTrue(HopSound.CD_DISC_SEAT in eventTimesSec)
        assertTrue(HopSound.CD_LID_CLOSE in eventTimesSec)
        assertTrue(HopSound.CD_SPIN_UP in eventTimesSec)
        val tSeat = eventTimesSec.getValue(HopSound.CD_DISC_SEAT)
        val tClose = eventTimesSec.getValue(HopSound.CD_LID_CLOSE)
        val tSpin = eventTimesSec.getValue(HopSound.CD_SPIN_UP)
        assertTrue("INV-HOP-CD-007: spindle seat ($tSeat) must precede lid close ($tClose) with breathing room", tClose - tSeat >= 0.45f)
        assertTrue("INV-HOP-CD-007: lid close ($tClose) must breathe >=140ms before spin-up ($tSpin)", tSpin - tClose >= 0.14f)
        assertFalse(m.isLoadingDisc)
        assertEquals(HopCdLidState.CLOSED_LATCHED, m.lidState)
        assertEquals(HopCdDiscOwner.SEATED_IN_PLAYER, m.discOwner)
    }

    @Test
    fun invHopCd006_true3DPerspectiveEnlargesNearFrontRimAndProducesCleanSfx() {
        val body = HopCdBodyRect(left = 100f, top = 160f, width = 1040f, height = 727f)
        val pose = HopCdDisc3D.computeLoadPose(body, 0.40f)
        val nearFront = HopCdDisc3D.projectPoint3D(0f, pose.radiusPx, 0f, pose.pitchDeg, 0f, 0f, pose.cx, pose.cy)
        val farRear = HopCdDisc3D.projectPoint3D(0f, -pose.radiusPx, 0f, pose.pitchDeg, 0f, 0f, pose.cx, pose.cy)
        val frontLeft = HopCdDisc3D.projectPoint3D(-pose.radiusPx, pose.radiusPx * 0.5f, 0f, pose.pitchDeg, 0f, 0f, pose.cx, pose.cy)
        val frontRight = HopCdDisc3D.projectPoint3D(pose.radiusPx, pose.radiusPx * 0.5f, 0f, pose.pitchDeg, 0f, 0f, pose.cx, pose.cy)
        val rearLeft = HopCdDisc3D.projectPoint3D(-pose.radiusPx, -pose.radiusPx * 0.5f, 0f, pose.pitchDeg, 0f, 0f, pose.cx, pose.cy)
        val rearRight = HopCdDisc3D.projectPoint3D(pose.radiusPx, -pose.radiusPx * 0.5f, 0f, pose.pitchDeg, 0f, 0f, pose.cx, pose.cy)

        assertTrue("INV-HOP-CD-006: front rim must be closer (+Z) than rear rim", nearFront.z > farRear.z)
        assertTrue(
            "INV-HOP-CD-006: near front chord must project wider than far rear chord (no inverted camera!)",
            (frontRight.x - frontLeft.x) > (rearRight.x - rearLeft.x),
        )
        val spinPcm = HopSounds.render(HopSound.CD_SPIN_UP)
        val maxBodyAmp = spinPcm.maxOf { abs(it.toInt()) }
        assertTrue("INV-HOP-CD-006: CD_SPIN_UP must produce audible motor spin-up & optical seek", maxBodyAmp > 1500)

        // Spin continuity: starting a new 3D load resets discAngleDeg to 0f so flight end (spinDeg=0) -> seated has ZERO pop!
        val mSpin = HopCdMachine()
        mSpin.bindSeatedAlbum("prev")
        repeat(60) { mSpin.step(1f / 60f, enginePlaying = true, enginePaused = false, trackProgress = 0.2f) }
        assertTrue(mSpin.discAngleDeg > 10f)
        assertTrue(mSpin.startDiscLoadAnimation("next"))
        assertEquals("INV-HOP-CD-006: loading must start seated angle at 0f for seamless handoff", 0f, mSpin.discAngleDeg, 0.001f)
    }

    @Test
    fun invHopCd007_openingLidDuringInitCancelsSpinUpNoOverlapsAndSyncsAcrossRefreshRates() {
        // 1. Opening lid during post-latch initialization breathing pause MUST cancel pending spin-up!
        val m = HopCdMachine()
        m.startDiscLoadAnimation("cd-cancel")
        m.drainSfx()
        var closedFrame = false
        repeat(200) {
            m.step(1f / 60f, enginePlaying = false, enginePaused = false, trackProgress = 0f)
            if (HopSound.CD_LID_CLOSE in m.drainSfx()) {
                closedFrame = true
                // Open lid 60ms into the 180ms post-latch breathing silence!
                repeat(3) { m.step(1f / 60f, enginePlaying = false, enginePaused = false, trackProgress = 0f) }
                m.requestEjectOrToggleLid(audioCurrentlyPlaying = false)
            }
        }
        assertTrue(closedFrame)
        val allPostCancelSfx = mutableListOf<HopSound>()
        allPostCancelSfx.addAll(m.drainSfx())
        repeat(60) {
            m.step(1f / 60f, enginePlaying = false, enginePaused = false, trackProgress = 0f)
            allPostCancelSfx.addAll(m.drainSfx())
        }
        assertFalse("INV-HOP-CD-007: Opening lid during init must cancel CD_SPIN_UP", HopSound.CD_SPIN_UP in allPostCancelSfx)

        // 2. Rapid repeated input cannot create overlapping mechanical sequences!
        val mRapid = HopCdMachine()
        assertTrue(mRapid.startDiscLoadAnimation("cd-dup"))
        assertFalse("Duplicate load for same disc must be ignored", mRapid.startDiscLoadAnimation("cd-dup"))
        assertFalse("Duplicate load for same disc must be ignored", mRapid.startDiscLoadAnimation("cd-dup"))
        assertEquals(1, mRapid.drainSfx().count { it == HopSound.CD_LID_UNLATCH })

        // 3. Refresh-rate invariance across 30 FPS, 60 FPS, and 120 FPS (`±25 ms`)!
        fun measureTimings(fps: Int): Map<HopSound, Float> {
            val sim = HopCdMachine()
            sim.startDiscLoadAnimation("cd-fps")
            val times = LinkedHashMap<HopSound, Float>()
            for (s in sim.drainSfx()) times.putIfAbsent(s, 0f)
            val dt = 1f / fps
            var t = 0f
            repeat(fps * 4) {
                sim.step(dt, enginePlaying = false, enginePaused = false, trackProgress = 0f)
                t += dt
                for (s in sim.drainSfx()) times.putIfAbsent(s, t)
            }
            return times
        }
        val t30 = measureTimings(30)
        val t60 = measureTimings(60)
        val t120 = measureTimings(120)
        for (sound in listOf(HopSound.CD_DISC_SEAT, HopSound.CD_LID_CLOSE, HopSound.CD_SPIN_UP)) {
            assertEquals("30 vs 60 FPS drift on $sound", t60.getValue(sound), t30.getValue(sound), 0.04f)
            assertEquals("120 vs 60 FPS drift on $sound", t60.getValue(sound), t120.getValue(sound), 0.02f)
        }
    }

    @Test
    fun invHopCd008_pauseAmberLatchStaysLitUntilResumedOrAnotherButtonPressed() {
        val m = HopCdMachine()
        m.bindSeatedAlbum("cd-pause-test")
        assertTrue(m.onTransportButton(HopCdButton.PLAY))
        assertFalse(m.pausedLatched)

        // Pressing PAUSE latches pausedLatched=true and stays lit well past the 140ms button-press flash!
        assertTrue(m.onTransportButton(HopCdButton.PAUSE))
        assertTrue("INV-HOP-CD-008: PAUSE must latch amber indicator ON", m.pausedLatched)
        repeat(60) {
            m.step(1f / 60f, enginePlaying = false, enginePaused = false, trackProgress = 0.25f)
        }
        assertTrue("INV-HOP-CD-008: PAUSE amber latch must stay ON after 1s", m.pausedLatched)
        assertEquals(HopCdOpticalState.PAUSE_VISUAL, m.opticalState)

        // Pressing STOP immediately clears PAUSE latch.
        assertTrue(m.onTransportButton(HopCdButton.STOP))
        assertFalse("INV-HOP-CD-008: STOP must turn PAUSE amber latch OFF", m.pausedLatched)

        // Pressing PAUSE while stopped at 00:00 MUST NOT latch amber indicator ON!
        repeat(120) {
            m.step(1f / 60f, enginePlaying = false, enginePaused = false, trackProgress = 0f)
        }
        assertFalse("PAUSE while stopped at 00:00 must be ignored", m.onTransportButton(HopCdButton.PAUSE))
        assertFalse("INV-HOP-CD-008: PAUSE must not latch when stopped", m.pausedLatched)

        // Re-start playback, re-latch PAUSE -> PLAY / NEXT / PREV / EJECT must each turn it OFF immediately.
        for (clearingBtn in listOf(HopCdButton.PLAY, HopCdButton.NEXT, HopCdButton.PREV)) {
            assertTrue(m.onTransportButton(HopCdButton.PLAY))
            assertTrue(m.onTransportButton(HopCdButton.PAUSE))
            assertTrue(m.pausedLatched)
            assertTrue(m.onTransportButton(clearingBtn))
            assertFalse("INV-HOP-CD-008: $clearingBtn must clear PAUSE latch", m.pausedLatched)
        }
        assertTrue(m.onTransportButton(HopCdButton.PLAY))
        assertTrue(m.onTransportButton(HopCdButton.PAUSE))
        assertTrue(m.pausedLatched)
        m.requestEjectOrToggleLid(audioCurrentlyPlaying = false)
        assertFalse("INV-HOP-CD-008: EJECT must clear PAUSE latch", m.pausedLatched)
    }

    @Test
    fun invHopDiscover001_mediumInferenceAndAutoPlayHandoffForCdAndCassette() {
        // 1. Physical medium resolution: explicit preference, Cassette tags, CD tags/multi-disc, Vinyl tags; never year-only guess!
        assertEquals(
            HopDeckMode.TAPE,
            HopCrate.resolveDeckModeFromMetadata("content://music/1985_Mixtape_Cassette/01.mp3", "Summer Tape", "01.mp3"),
        )
        assertEquals(
            HopDeckMode.CD,
            HopCrate.resolveDeckModeFromMetadata("content://music/Don_Henley-CD-1995/01.mp3", "Actual Miles", "01.mp3"),
        )
        assertEquals(
            HopDeckMode.VINYL,
            HopCrate.resolveDeckModeFromMetadata("content://music/1995_Album/01.mp3", "Greatest Hits (1995)", "01.mp3", year = "1995"),
        )
        assertEquals(
            HopDeckMode.CD,
            HopCrate.resolveDeckModeFromMetadata(
                "content://music/1995_Album/01.mp3",
                "Greatest Hits (1995)",
                "01.mp3",
                year = "1995",
                explicitPreference = HopDeckMode.CD,
            ),
        )
        assertEquals(
            HopDeckMode.VINYL,
            HopCrate.resolveDeckModeFromMetadata("content://music/1982_Asia/01.mp3", "1982 Asia", "01.mp3", year = "1982"),
        )
        assertEquals(
            HopDeckMode.TAPE,
            HopCrate.resolveDeckModeFromMetadata("content://music/Album/01.mp3", "Album", "01.mp3", hasCassetteArt = true),
        )
        assertEquals(
            HopDeckMode.CD,
            HopCrate.resolveDeckModeFromMetadata("content://music/Album/01.mp3", "Album", "01.mp3", hasCdArt = true),
        )

        // 2. CD autoPlayAfterLoad transitions naturally into playback once lid latches & spin-up/TOC finish!
        val cd = HopCdMachine()
        assertTrue(cd.startDiscLoadAnimation("discover-cd", autoPlayAfterLoad = true))
        var cdAutoPlayed = false
        repeat(240) {
            cd.step(1f / 60f, enginePlaying = false, enginePaused = false, trackProgress = 0f)
            if (cd.consumeAutoPlayReady()) cdAutoPlayed = true
        }
        assertTrue("INV-HOP-DISCOVER-001: CD auto-play must fire once load + spin-up completes", cdAutoPlayed)

        // Opening lid mid-load cancels pending CD auto-play cleanly!
        val cdCancel = HopCdMachine()
        assertTrue(cdCancel.startDiscLoadAnimation("discover-cd-cancel", autoPlayAfterLoad = true))
        repeat(40) { cdCancel.step(1f / 60f, enginePlaying = false, enginePaused = false, trackProgress = 0f) }
        cdCancel.requestEjectOrToggleLid(audioCurrentlyPlaying = false)
        var cancelledAutoPlayed = false
        repeat(200) {
            cdCancel.step(1f / 60f, enginePlaying = false, enginePaused = false, trackProgress = 0f)
            if (cdCancel.consumeAutoPlayReady()) cancelledAutoPlayed = true
        }
        assertFalse("INV-HOP-DISCOVER-001: Opening lid must cancel pending CD auto-play", cancelledAutoPlayed)

        // 3. Cassette autoPlayAfterLoad transitions naturally into PLAY once cassette door latches closed!
        val tape = HopTapeMachine()
        tape.startCassetteLoadAnimation("discover-tape", HopTapeSide.SIDE_A, autoPlayAfterLoad = true)
        var tapeAutoPlayed = false
        repeat(180) {
            tape.step(1f / 60f, enginePlaying = false, engineSideProgress = 0f, sideTotalSeconds = 180.0)
            if (tape.consumeAutoPlayReady()) tapeAutoPlayed = true
        }
        assertTrue("INV-HOP-DISCOVER-001: Tape auto-play must fire once cassette load finishes", tapeAutoPlayed)
    }

    @Test
    fun thousandStepSeededFuzzMaintainsValidBoundsAndSingleDiscOwnership() {
        val m = HopCdMachine()
        m.bindSeatedAlbum("album-0")
        val rng = Random(19920901)
        var playing = false
        for (step in 0 until 1000) {
            when (rng.nextInt(12)) {
                0 -> {
                    val stopReq = m.requestEjectOrToggleLid(playing)
                    if (stopReq) playing = false
                }
                1 -> m.toggleHold()
                2 -> m.toggleJewelCase()
                3 -> m.liftDiscFromCase()
                4 -> m.seatDiscInPlayer("album-${rng.nextInt(5)}")
                5 -> m.removeDiscToCase()
                6 -> if (m.onTransportButton(HopCdButton.PLAY)) playing = true
                7 -> if (m.onTransportButton(HopCdButton.STOP)) playing = false
                8 -> m.onTransportButton(HopCdButton.NEXT)
                9 -> m.toggleDiscInspectSide()
                else -> Unit
            }
            val dt = rng.nextFloat() * 0.08f
            val prog = rng.nextFloat()
            m.step(dt, enginePlaying = playing, enginePaused = !playing && step % 3 == 0, trackProgress = prog)
            assertFalse(m.lidAngleDeg.isNaN())
            assertFalse(m.caseAngleDeg.isNaN())
            assertFalse(m.discAngleDeg.isNaN())
            assertFalse(m.visualRpm.isNaN())
            assertTrue(m.lidAngleDeg in 0f..HopCdOptics.LID_OPEN_DEG)
            assertTrue(m.caseAngleDeg in 0f..HopCdOptics.CASE_OPEN_DEG)
            assertTrue(m.pickupRailNorm in 0f..1f)
            assertNotNull(m.discOwner)
            m.drainSfx()
        }
    }

    @Test
    fun invHopCd009_lidInterlockNeverAllowsPlaybackWithOpenLidOrStationaryDisc() {
        val m = HopCdMachine()
        m.bindSeatedAlbum("album-arcade")
        // Open lid cleanly while stopped
        val revBefore = m.stateRevision
        assertFalse(m.requestEjectOrToggleLid(audioCurrentlyPlaying = false))
        repeat(60) { m.step(1f / 60f, enginePlaying = false, enginePaused = false, trackProgress = 0f) }
        assertEquals(HopCdLidState.OPEN, m.lidState)
        assertTrue("INV-HOP-CD-009: stateRevision must advance when lid opens", m.stateRevision > revBefore)

        // LCD LED must NEVER light while lid is open even if caller passes playing=true!
        val openLcd = HopCdOptics.formatLcd(
            lidState = m.lidState,
            discOwner = m.discOwner,
            opticalState = m.opticalState,
            holdLocked = false,
            trackIndexZeroBased = 0,
            trackCount = 4,
            positionSeconds = 12.0,
            durationSeconds = 180.0,
            playing = true,
            paused = false,
            nonCanonicalVinylState = false,
        )
        assertFalse("INV-HOP-CD-009: chassis LED must stay OFF while CD lid is open", openLcd.ledOn)
        assertEquals("OPEN", openLcd.statusText)

        // Switching into CD deck while audio is already playing must latch lid closed and spin at CLV RPM!
        assertFalse(m.reconcileDeckEntry(audioPlaying = true, audioPaused = false, hasRecord = true))
        assertEquals("INV-HOP-CD-009: live deck entry must close open lid", HopCdLidState.CLOSED_LATCHED, m.lidState)
        assertEquals(0f, m.lidAngleDeg, 0.01f)
        repeat(60) { m.step(1f / 60f, enginePlaying = true, enginePaused = false, trackProgress = 0.25f) }
        assertTrue("INV-HOP-CD-009: disc must spin at realistic CLV RPM (>200)", m.visualRpm in 200f..510f)

        // Ejecting while PAUSED must request caller to stop & reset audio cursor cleanly!
        assertTrue(m.onTransportButton(HopCdButton.PAUSE))
        assertTrue(m.pausedLatched)
        assertTrue("INV-HOP-CD-009: ejecting a paused CD must stop & reset cursor", m.requestEjectOrToggleLid(false))

        // Switching into CD deck while HOLD-locked + playing must instruct caller to stop audio!
        m.toggleHold()
        assertTrue("INV-HOP-CD-009: HOLD-locked CD entry with playing audio must request stop",
            m.reconcileDeckEntry(audioPlaying = true, audioPaused = false, hasRecord = true))

        // Leaving CD deck mid-load must retire wantsPlayback cleanly!
        m.toggleHold()
        m.startDiscLoadAnimation("album-arcade", autoPlayAfterLoad = true)
        assertTrue(m.wantsPlayback)
        m.onDeckExit()
        assertFalse("INV-HOP-CD-009: leaving CD deck must clear pending autoplay", m.wantsPlayback)
        assertFalse(m.isLoadingDisc)
    }
}
