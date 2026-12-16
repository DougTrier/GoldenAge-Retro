/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic verification suite for The Hop Phase 5:
 * - Physical 3D Crate & Rigid Sleeve invariants (`HOP-PHY-001..006`)
 * - World-Anchored Dielectric Lighting & Roughness (`HOP-GFX-001..004`)
 * - Input State Machine, Audio Isolation & Seeded Fuzzing (`HOP-INP-001..003`, `HOP-AUD-001`)
 * - Duration-Proportional Groove Bands & Manual Lift-and-Drop Track Seeking
 * - Vinyl vs. Compact Disc Medium Classification & Default-ON Online Art
 */
class HopPhysicalSceneTest {

    @Test
    fun hopPhy001BottomHingeRemainsStationaryAcrossAllBrowseTipAngles() {
        val base = HopPhysicalGeometry.bottomHinge(centerX = 500f, floorY = 800f, sleeveWidth = 360f, sleeveHeight = 360f, tipAngleDeg = 0f)
        for (deg in listOf(-8f, 0f, 8f, 15f, 24f, 32f)) {
            val h = HopPhysicalGeometry.bottomHinge(centerX = 500f, floorY = 800f, sleeveWidth = 360f, sleeveHeight = 360f, tipAngleDeg = deg)
            assertEquals("leftX invariant at $deg deg", base.leftX, h.leftX, 1e-4f)
            assertEquals("rightX invariant at $deg deg", base.rightX, h.rightX, 1e-4f)
            assertEquals("floorY invariant at $deg deg", base.floorY, h.floorY, 1e-4f)
            assertTrue("topCenterY finite", h.topCenterY.isFinite())
            assertTrue("topDepthZ finite", h.topDepthZ.isFinite())
        }
    }

    @Test
    fun hopPhy002And003SleeveOrientationFiniteNear90And180AndNeverMirrorsBack() {
        for (yaw in listOf(0f, 45f, 89.99f, 90f, 90.01f, 135f, 180f, 269.99f, 270f, 360f, -90f)) {
            val o = HopPhysicalGeometry.sleeveOrientation(yaw)
            assertTrue("faceCos finite at $yaw", o.faceCos.isFinite() && o.faceCos in 0f..1f)
            assertTrue("spine finite at $yaw", o.spineVisibility.isFinite() && o.spineVisibility in 0f..1f)
        }
        assertFalse(HopPhysicalGeometry.sleeveOrientation(0f).showingBack)
        assertTrue(HopPhysicalGeometry.sleeveOrientation(180f).showingBack)
        assertTrue("Spine peaks cleanly at 90 deg", HopPhysicalGeometry.sleeveOrientation(90f).spineVisibility > 0.99f)
        assertTrue("Spine hidden flat at 0 deg", HopPhysicalGeometry.sleeveOrientation(0f).spineVisibility < 0.01f)
    }

    @Test
    fun hopPhy004NeighborDepthStrictlyMonotonicWithZeroInterpenetration() {
        for (tip in listOf(0f, 10f, 25f, 32f)) {
            var prevZ = -1f
            for (d in 0 until HopPhysicalGeometry.MAX_VISIBLE_SLEEVES) {
                val (lean, z) = HopPhysicalGeometry.neighborPose(d, tip)
                assertTrue("Depth must increase strictly: d=$d z=$z prev=$prevZ", z > prevZ)
                if (d > 0) assertTrue("Neighbor lean must stay behind front tip", lean < tip)
                prevZ = z
            }
        }
    }

    @Test
    fun hopPhy006DeterministicConvergenceAcross30Hz60Hz120HzAndDroppedFrames() {
        fun runAtHz(dts: List<Float>): HopCratePhysicsController {
            val c = HopCratePhysicsController(listOf("a1", "a2", "a3", "a4"))
            c.stepBrowse(1)
            c.beginInspect()
            c.toggleFlipBack()
            c.toggleExtractDisc()
            for (dt in dts) c.step(dt)
            return c
        }
        val at30 = runAtHz(List(60) { 1f / 30f }) // 2.0s @ 30 Hz
        val at60 = runAtHz(List(120) { 1f / 60f }) // 2.0s @ 60 Hz
        val at120 = runAtHz(List(240) { 1f / 120f }) // 2.0s @ 120 Hz
        val dropped = runAtHz(List(40) { 0.05f }) // 2.0s with heavy dropped frames
        for (other in listOf(at30, at120, dropped)) {
            assertEquals(at60.selectedIndex, other.selectedIndex)
            assertEquals(at60.mode, other.mode)
            assertEquals(at60.inspectYawDeg, other.inspectYawDeg, 0.25f)
            assertEquals(at60.extractProgress, other.extractProgress, 0.01f)
        }
    }

    @Test
    fun hopGfx001And002WorldLightMovesCoherentlyAndRoughnessDifferentiatesSheen() {
        val left = HopPhysicalGeometry.evaluateJacketLighting(0f, -25f, HopMaterialProfile.GLOSS_LAMINATE)
        val right = HopPhysicalGeometry.evaluateJacketLighting(0f, 25f, HopMaterialProfile.GLOSS_LAMINATE)
        assertTrue("Turning sleeve must shift highlight X in world space", left.highlightCenterX != right.highlightCenterX)

        val matte = HopPhysicalGeometry.evaluateJacketLighting(-12f, -14f, HopMaterialProfile.UNCOATED_CARDBOARD)
        val gloss = HopPhysicalGeometry.evaluateJacketLighting(-12f, -14f, HopMaterialProfile.GLOSS_LAMINATE)
        val poly = HopPhysicalGeometry.evaluateJacketLighting(-12f, -14f, HopMaterialProfile.CLEAR_PROTECTOR)
        assertTrue("Gloss laminate specular (${gloss.specular}) must exceed matte cardboard (${matte.specular})", gloss.specular > matte.specular)
        assertTrue("Clear protector (${poly.specular}) must have stronger specular peak than matte (${matte.specular})", poly.specular > matte.specular * 2f)
    }

    @Test
    fun hopInpAndAud001SeededFuzzSequenceNeverWedgesOrImplicitlyLoads() {
        val rng = Random(20261215L)
        val albums = (1..12).map { "album-$it" }
        val ctrl = HopCratePhysicsController(albums)
        // Browsing cannot commit playback directly without explicit inspection/load!
        assertNull(ctrl.commitLoadToTurntable())
        repeat(500) {
            when (rng.nextInt(10)) {
                0 -> ctrl.dragBrowse((rng.nextFloat() - 0.5f) * 35f)
                1 -> ctrl.releaseBrowse((rng.nextFloat() - 0.5f) * 300f)
                2 -> ctrl.stepBrowse(if (rng.nextBoolean()) 1 else -1)
                3 -> ctrl.beginInspect()
                4 -> ctrl.dragInspectYaw((rng.nextFloat() - 0.5f) * 90f)
                5 -> ctrl.releaseInspectYaw((rng.nextFloat() - 0.5f) * 200f)
                6 -> ctrl.toggleFlipBack()
                7 -> ctrl.toggleExtractDisc()
                8 -> ctrl.handleBack()
                9 -> ctrl.cancelActiveGesture()
            }
            ctrl.step(0.016f)
            assertTrue("selectedIndex in bounds", ctrl.selectedIndex in albums.indices)
            assertTrue("tipAngleDeg finite", ctrl.tipAngleDeg.isFinite())
            assertTrue("inspectYawDeg finite", ctrl.inspectYawDeg.isFinite())
            assertTrue("extractProgress bounded", ctrl.extractProgress in 0f..1f)
            assertTrue("liftProgress bounded", ctrl.liftProgress in 0f..1f)
        }
        // Explicit inspect -> extract -> commitLoadToTurntable succeeds with exact album key!
        while (ctrl.handleBack()) {
            repeat(40) { ctrl.step(0.02f) }
        }
        assertEquals(HopCrateMode.BROWSING, ctrl.mode)
        assertTrue(ctrl.beginInspect())
        repeat(30) { ctrl.step(0.02f) }
        val loadedKey = ctrl.commitLoadToTurntable()
        assertNotNull(loadedKey)
        assertEquals(ctrl.selectedAlbumKey, loadedKey)
    }

    @Test
    fun proportionalGrooveBandsScaleByTrackDurationAndSupportManualNeedleDrop() {
        val lp = RecordShape("record-lp.webp", 158f, 53f, 152f, 63f, 2.6f)
        // 4 tracks: 2 min, 7 min, 3 min, 4 min (Track 2 is 3.5x longer than Track 1!)
        val durations = listOf(120.0, 420.0, 180.0, 240.0)
        val band = GrooveBand.compute(
            shape = lp,
            isSingle = false,
            trackDurationSeconds = 120.0,
            sideTrackIndex = 0,
            sideTrackCount = 4,
            sideDurationsSeconds = durations,
        )
        assertTrue(band.hasProportionalBands)
        assertEquals(3, band.dividers.size)
        assertEquals(4, band.allTrackBands.size)
        val spanTrack1 = band.allTrackBands[0].outerRadius - band.allTrackBands[0].innerRadius
        val spanTrack2 = band.allTrackBands[1].outerRadius - band.allTrackBands[1].innerRadius
        assertTrue("7-min Track 2 ($spanTrack2) must occupy >2.5x the vinyl surface of 2-min Track 1 ($spanTrack1)",
            spanTrack2 > spanTrack1 * 2.5f)

        // Dropping the lifted needle halfway into Track 3's groove band maps straight to Track 3 (~0.50 progress)!
        val track3Mid = (band.allTrackBands[2].outerRadius + band.allTrackBands[2].innerRadius) * 0.5f
        val dropHit = band.trackAtRadius(track3Mid)
        assertNotNull(dropHit)
        assertEquals(2, dropHit?.first)
        assertEquals(0.5, dropHit?.second ?: -1.0, 0.05)
    }

    @Test
    fun onlineArtDefaultsOnAndMediumClassifierDistinguishesVinylFromCd() {
        assertTrue("Online album art should be enabled by default per Phase 5 exception", HopSettings().onlineArtEnabled)
        val vinylProv = HopAlbumProvenance(
            albumKey = "k1", provider = "musicbrainz+caa", releaseMbid = "r1", releaseGroupMbid = "rg1",
            matchKind = "EXACT_EDITION", confidence = 96, matchedTitle = "Asia", matchedArtist = "Asia",
            originalDate = "1982-03-08", editionDate = "1982", format = "12\" Vinyl", country = "US",
            catalogNumber = "GHS 2008", status = "MATCHED", generation = 1L, fetchedAt = 0L, expiresAt = 0L,
        )
        val cdProv = vinylProv.copy(albumKey = "k2", originalDate = "1994-05-10", format = "CD")
        val singleProv = vinylProv.copy(albumKey = "k3", format = "7\" Vinyl")
        assertEquals(HopPhysicalMedium.VINYL_LP, HopCrate.classifyMedium(vinylProv, null))
        assertEquals(HopPhysicalMedium.CD, HopCrate.classifyMedium(cdProv, null))
        assertEquals(HopPhysicalMedium.VINYL_SINGLE, HopCrate.classifyMedium(singleProv, null))
        assertEquals("12\" Vinyl · 1982", HopCrate.formatBadgeText(vinylProv, null))
        assertEquals("Compact Disc · 1994", HopCrate.formatBadgeText(cdProv, null))
    }
}
