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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Permanent regression test suite for The Hop performance invariants (`INV-HOP-PERF-001` .. `INV-HOP-PERF-007`):
 * - `INV-HOP-PERF-001` / `INV-HOP-PERF-006`: Safe 3D rotation across 90°/270° without singularity stalls or discontinuities.
 * - `INV-HOP-PERF-002`: Static lighting/equipment cache lifecycle & bounded eviction.
 * - `INV-HOP-PERF-003` / `INV-HOP-PERF-007`: Playlist & CUE files strictly excluded from playable audio tracks.
 * - `INV-HOP-PERF-005`: Adaptive quality governor profiles, hysteresis hold times (`3.0s` down / `8.0s` up), and zero oscillation.
 */
class HopPerformanceGovernorTest {

    @Test
    fun manualModesPinExactQualityProfiles() {
        val gov = HopPerformanceGovernor(HopQualityMode.ULTRA_120)
        assertEquals(120, gov.activeProfile.targetFps)
        assertEquals(60, gov.activeProfile.vuRefreshHz)
        assertEquals(HopReflectionTier.FULL, gov.activeProfile.reflectionTier)
        assertEquals(HopShowcaseTier.FULL_SPOTLIGHT, gov.activeProfile.showcaseTier)

        gov.mode = HopQualityMode.HIGH_60
        assertEquals(60, gov.activeProfile.targetFps)
        assertEquals(HopReflectionTier.FULL, gov.activeProfile.reflectionTier)

        gov.mode = HopQualityMode.BALANCED_60
        assertEquals(60, gov.activeProfile.targetFps)
        assertEquals(30, gov.activeProfile.vuRefreshHz)
        assertEquals(HopReflectionTier.MEDIUM, gov.activeProfile.reflectionTier)
        assertEquals(HopShowcaseTier.CLEAN_3D, gov.activeProfile.showcaseTier)

        gov.mode = HopQualityMode.BATTERY_30
        assertEquals(30, gov.activeProfile.targetFps)
        assertEquals(20, gov.activeProfile.vuRefreshHz)
        assertEquals(HopReflectionTier.LOW, gov.activeProfile.reflectionTier)

        // Manual modes must NEVER change tier even under sustained 50ms frame spikes.
        repeat(600) { gov.recordFrameSample(frameMs = 50f, dtSec = 0.05f) }
        assertEquals(30, gov.activeProfile.targetFps)

        gov.mode = HopQualityMode.HIGH_60
        repeat(600) { gov.recordFrameSample(frameMs = 50f, dtSec = 0.05f) }
        assertEquals(60, gov.activeProfile.targetFps)
        assertEquals(HopReflectionTier.FULL, gov.activeProfile.reflectionTier)
    }

    @Test
    fun autoModeRespectsStepDownAndStepUpHysteresis() {
        val gov = HopPerformanceGovernor(HopQualityMode.AUTO)
        assertEquals(1, gov.activeProfile.tierIndex)
        assertEquals(60, gov.activeProfile.targetFps)

        // Brief 1.5s overload spike must NOT prematurely downgrade tier (requires >= 3.0s hold).
        repeat(90) { gov.recordFrameSample(frameMs = 28f, dtSec = 1f / 60f) }
        assertEquals(1, gov.activeProfile.tierIndex)

        // Sustained overload for another 3.0s steps cleanly down to Tier 2 (BALANCED_60).
        repeat(200) { gov.recordFrameSample(frameMs = 28f, dtSec = 1f / 60f) }
        assertEquals(2, gov.activeProfile.tierIndex)
        assertEquals(HopReflectionTier.MEDIUM, gov.activeProfile.reflectionTier)

        // Sustained overload at Tier 2 steps down to Tier 3 (BATTERY_30 / 30 FPS).
        repeat(250) { gov.recordFrameSample(frameMs = 30f, dtSec = 1f / 60f) }
        assertEquals(3, gov.activeProfile.tierIndex)
        assertEquals(30, gov.activeProfile.targetFps)

        // Brief 4.0s recovery must NOT prematurely upgrade (requires >= 8.0s comfortable headroom).
        repeat(120) { gov.recordFrameSample(frameMs = 5f, dtSec = 1f / 30f) }
        assertEquals(3, gov.activeProfile.tierIndex)

        // Sustained 10s recovery steps cleanly back up to Tier 2, and another 10s back to Tier 1.
        repeat(300) { gov.recordFrameSample(frameMs = 5f, dtSec = 1f / 30f) }
        assertEquals(2, gov.activeProfile.tierIndex)
        repeat(600) { gov.recordFrameSample(frameMs = 5f, dtSec = 1f / 60f) }
        assertEquals(1, gov.activeProfile.tierIndex)
    }

    @Test
    fun autoModeDoesNotOscillateUnderNoisyFrames() {
        val gov = HopPerformanceGovernor(HopQualityMode.AUTO)
        var transitions = 0
        var prevTier = gov.activeProfile.tierIndex
        for (frame in 0 until 1200) {
            val ms = if (frame % 6 == 0) 26f else 6f
            val tier = gov.recordFrameSample(frameMs = ms, dtSec = 1f / 60f).tierIndex
            if (tier != prevTier) {
                transitions++
                prevTier = tier
            }
        }
        assertEquals("Occasional spikes must not trigger tier flapping", 0, transitions)
        assertTrue(gov.smoothedFrameMs in 5f..15f)
    }

    @Test
    fun cycleModeLoopsThroughAllQualityModesCleanly() {
        val gov = HopPerformanceGovernor(HopQualityMode.AUTO)
        val visited = mutableListOf(gov.mode)
        repeat(HopQualityMode.entries.size) { visited.add(gov.cycleMode()) }
        assertEquals(HopQualityMode.AUTO, visited.last())
        assertEquals(HopQualityMode.entries.size, visited.dropLast(1).distinct().size)
    }

    @Test
    fun hopPerf001And006_continuousRotationThrough90And270AvoidsSingularity() {
        // Sweep 3 full 360° revolutions in 0.5° steps (including exact 90°, 270°, 450°, 630° and negative angles).
        var deg = -360f
        while (deg <= 1080f) {
            val safe = safeShowcaseRotationY(deg)
            assertTrue("Rotation must stay finite at $deg", safe.isFinite())
            val mod180 = ((safe % 180f) + 180f) % 180f
            assertTrue(
                "INV-HOP-PERF-006 violated: angle $deg mapped to near-singular $safe (mod180=$mod180)",
                abs(mod180 - 90f) >= 2.49f,
            )
            deg += 0.5f
        }
        assertEquals(0f, safeShowcaseRotationY(Float.NaN), 0.001f)
        assertEquals(0f, safeShowcaseRotationY(Float.POSITIVE_INFINITY), 0.001f)
    }

    @Test
    fun hopPerf003And007_playlistAndCueFilesNeverAcceptedAsPlayableTracks() {
        val rejected = listOf(
            "Every Breath You Take (The Singles).m3u" to "audio/x-mpegurl",
            "playlist.M3U8" to "audio/mpegurl",
            "radio.pls" to "audio/x-scpls",
            "album.cue" to "application/x-cue",
            "disc.cue" to "audio/x-cue",
            "mix.xspf" to "application/xspf+xml",
            "stream.asx" to "audio/x-ms-asf",
            "list.wpl" to "application/vnd.ms-wpl",
        )
        for ((name, mime) in rejected) {
            assertFalse("INV-HOP-PERF-003/007 violated: $name ($mime) must be rejected", HopCrate.isAudio(name, mime))
        }

        val accepted = listOf(
            "01 - Roxanne.mp3" to "audio/mpeg",
            "02 - Message in a Bottle.flac" to "audio/flac",
            "03 - Sync.m4a" to "audio/mp4",
            "04 - Demo.wav" to "audio/wav",
            "05 - Track.ogg" to "audio/ogg",
            "06 - Opus.opus" to null,
        )
        for ((name, mime) in accepted) {
            assertTrue("Valid audio file $name ($mime) must be accepted", HopCrate.isAudio(name, mime))
        }
    }

    @Test
    fun hopPerf002_staticCachesClearSafelyWithoutThrowing() {
        HopVuPlateCache.clear()
        HopOverheadDeckCache.clear()
        HopLowAngleStage.clearCaches()
    }

    @Test
    fun invHopVinyl011_perspectivePlatterHomographySeatsFlushedWithCenteredSpindle() {
        val (cx, cy) = HopLowAngleStage.projectPlatterPoint(0f, 0f)
        assertEquals("Spindle center X must stay locked at 0", 0f, cx, 0.01f)
        assertEquals("Spindle center Y must stay locked at 0", 0f, cy, 0.01f)

        val (_, backY) = HopLowAngleStage.projectPlatterPoint(0f, -1f)
        val (_, frontY) = HopLowAngleStage.projectPlatterPoint(0f, 1f)
        val (rightX, _) = HopLowAngleStage.projectPlatterPoint(1f, 0f)
        val (leftX, _) = HopLowAngleStage.projectPlatterPoint(-1f, 0f)
        // Perspective foreshortening: near front rim extends farther from spindle than far back rim (no hovering gap!).
        assertTrue("Front rim ($frontY) must extend farther than back rim (${-backY})", frontY > -backY + 80f)
        assertEquals(427.1f, frontY, 2.0f)
        assertEquals(-314.8f, backY, 2.0f)
        assertEquals(747.0f, rightX, 2.0f)
        assertEquals(-747.0f, leftX, 2.0f)
    }

    @Test
    fun invHopArt008_multiMediumSidecarDiscoveryAndCaaMediumParsing() {
        assertTrue(HopMediaMetadata.hasImageSuffix("police_-_every_breath_you_take-front.jpg", "-front", "_front"))
        assertTrue(HopMediaMetadata.hasImageSuffix("police_-_every_breath_you_take-back.jpg", "-back", "_back"))
        assertTrue(HopMediaMetadata.hasImageSuffix("police_-_every_breath_you_take-cd.jpg", "-cd", "_cd"))
        assertFalse(HopMediaMetadata.hasImageSuffix("track-front.mp3", "-front"))
        assertTrue("label_a.jpg" in HopMediaMetadata.LABEL_A_SIDECARS)
        assertTrue("label_b.jpg" in HopMediaMetadata.LABEL_B_SIDECARS)
        assertTrue("cd_disc.jpg" in HopMediaMetadata.CD_DISC_SIDECARS)
        assertTrue("cassette_case.jpg" in HopMediaMetadata.CASSETTE_CASE_FRONT_SIDECARS)
        assertTrue("cassette_a.jpg" in HopMediaMetadata.CASSETTE_A_SIDECARS)

        val cdJson = """
            {"images":[
              {"approved":true,"front":true,"types":["Front"],"thumbnails":{"250":"https://coverartarchive.org/f250.jpg","500":"https://coverartarchive.org/f500.jpg"}},
              {"approved":true,"back":true,"types":["Back"],"thumbnails":{"500":"https://coverartarchive.org/b500.jpg"}},
              {"approved":true,"types":["Medium"],"comment":"CD disc face","thumbnails":{"500":"https://coverartarchive.org/disc500.jpg"}}
            ]}
        """.trimIndent()
        val parsedCd = HopMusicBrainzMatcher.parseCaaIndex("11111111-1111-1111-1111-111111111111", cdJson, releaseIsVerifiedVinyl = false)
        assertEquals("https://coverartarchive.org/disc500.jpg", parsedCd?.cdDiscUrl)
        assertEquals("https://coverartarchive.org/b500.jpg", parsedCd?.back500Url)
    }
}
