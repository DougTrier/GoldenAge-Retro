/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.hop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for The Hop's geometry, meter law, synthesised sounds, crate filter and D-pad map. */
class HopTest {
    private val lp = RecordShape("record-lp.webp", 158f, 53f, 152f, 62f, 3.2f)
    private val arm = TonearmGeometry(
        pivot = DeckPoint(471f, 134f),
        spindle = DeckPoint(218.8f, 242f),
        spritePivot = DeckPoint(83.2f, 85.8f),
        spriteStylus = DeckPoint(23.4f, 364f),
        restRadius = 199f,
    )
    private val manifest = HopManifest(
        pixelsPerUnit = 2f,
        deckWidth = 586f,
        deckHeight = 506f,
        spindle = arm.spindle,
        platterRadius = 185f,
        powerLamp = DeckRect(328f, 443.5f, 398f, 469.5f),
        buttons = mapOf(
            "speed33" to DeckDisc(DeckPoint(474f, 334f), 17f),
            "speed45" to DeckDisc(DeckPoint(520.5f, 334f), 17f),
            "cue" to DeckDisc(DeckPoint(436f, 422.5f), 17f),
            "start" to DeckDisc(DeckPoint(479.5f, 422.5f), 17f),
            "stop" to DeckDisc(DeckPoint(523.5f, 422.5f), 17f),
        ),
        arm = arm,
        armSpritePivot = DeckPoint(83.2f, 85.8f),
        lp = lp,
        single = RecordShape("record-single.webp", 92f, 46.5f, 88f, 54f, 20f),
        labelColours = listOf(0x2F6DB5L),
        vuFaces = listOf(DeckRect(21f, 21f, 163f, 90f), DeckRect(190f, 21f, 331f, 90f)),
        vuPivots = listOf(DeckPoint(92f, 99f), DeckPoint(260.5f, 99f)),
        vuNeedleLength = 66f,
        vuSweepDegrees = 46f,
        speedKnob = DeckDisc(DeckPoint(64.3f, 65.3f), 19f),
        speedMarks = listOf(DeckPoint(42f, 22f), DeckPoint(88f, 22f)),
        liftSlot = DeckRect(47.5f, 46f, 55.5f, 130f),
    )

    @Test fun tonearmBearingAndRadiusAreInverses() {
        var radius = arm.innerLimit + 1f
        while (radius <= arm.outerLimit) {
            assertEquals(radius, arm.radiusAt(arm.bearingAt(radius)), 0.01f)
            assertEquals(radius, arm.stylusAt(radius).distanceTo(arm.spindle), 0.01f)
            assertEquals(arm.length, arm.stylusAt(radius).distanceTo(arm.pivot), 0.01f)
            radius += 3.5f
        }
    }

    @Test fun tonearmSwingsOneWayAcrossTheRecord() {
        // Coming in from the rest toward the label, the arm only ever turns one way.
        var last = arm.bearingAt(arm.restRadius)
        var radius = arm.restRadius - 2f
        while (radius >= lp.leadOut) {
            val bearing = arm.bearingAt(radius)
            assertTrue(bearing > last)
            last = bearing
            radius -= 2f
        }
        assertTrue(arm.restRadius > lp.radius)
        assertTrue(arm.innerLimit < lp.leadOut)
    }

    @Test fun firstTrackDropsInsideTheLipAndGlidesToTheGrooveOnlyAtSideStart() {
        for (shape in listOf(lp, RecordShape("single", 92f, 34f, 87f, 54.5f, 4f))) {
            val first = GrooveBand.compute(shape, shape !== lp, 180.0, 0, 3)
            val second = GrooveBand.compute(shape, shape !== lp, 180.0, 1, 3)
            val drop = first.cueRadius(shape, 0)
            assertTrue(drop > shape.leadIn && drop < shape.radius)
            assertEquals(drop, first.enteringRadius(shape, 0.0, 0.0), 0.001f)
            assertEquals(second.outerRadius, second.cueRadius(shape, 1), 0.001f)
            var previous = drop
            for (tick in 1..60) {
                val seconds = tick / 60.0
                val radius = first.enteringRadius(shape, seconds / 180, seconds)
                assertTrue(previous - radius in 0f..0.2f)
                previous = radius
            }
            assertEquals(first.radiusAt(1.0 / 180), previous, 0.001f)
        }
    }

    @Test fun recordProgressRunsFromRimToLabel() {
        assertEquals(lp.leadIn, lp.radiusAt(0.0), 0f)
        assertEquals(lp.leadOut, lp.radiusAt(1.0), 0f)
        assertEquals(lp.leadOut, lp.radiusAt(7.0), 0f)
        for (step in 0..20) {
            val progress = step / 20.0
            assertEquals(progress, lp.progressAt(lp.radiusAt(progress)), 1e-5)
        }
        assertEquals(0.0, lp.progressAt(lp.radius + 30f), 0.0)
        assertTrue(lp.covers(lp.radius))
        assertFalse(lp.covers(lp.radius + 0.5f))
    }

    @Test fun meterIsStillInSilenceAndRisesWithLevel() {
        assertEquals(0f, VuScale.deflection(0.0), 0f)
        assertEquals(0f, VuScale.deflection(-1.0), 0f)
        assertEquals(0.8f, VuScale.deflection(VuScale.REFERENCE), 1e-4f)
        assertEquals(1f, VuScale.deflection(4.0), 0f)
        var last = 0f
        var level = 0.001
        while (level < 1.0) {
            val now = VuScale.deflection(level)
            assertTrue(now >= last)
            last = now
            level *= 1.2
        }
        assertEquals(VuScale.MARKS.map { it.second }.sorted(), VuScale.MARKS.map { it.second })
    }

    @Test fun soundsAreAudibleBoundedAndTheSameEveryTime() {
        for (sound in HopSound.entries) {
            val first = HopSounds.render(sound)
            assertArrayEquals(sound.name, first, HopSounds.render(sound))
            assertTrue(sound.name, first.size in 1..HopSounds.SAMPLE_RATE * 2)
            val peak = first.maxOf { abs(it.toInt()) }
            assertTrue("${sound.name} peak $peak", peak in 2_000..32_767)
            // Each one ends in silence, so a voice never stops with a click of its own.
            assertTrue(sound.name, abs(first.last().toInt()) < 400)
        }
        assertNotEquals(HopSounds.render(HopSound.NEEDLE_DROP).toList(), HopSounds.render(HopSound.NEEDLE_LIFT).toList())
        assertTrue(HopSound.entries.size <= 16)
    }

    @Test fun crateTakesAudioByTypeOrByName() {
        assertTrue(HopCrate.isAudio("side one.MP3", null))
        assertTrue(HopCrate.isAudio("track.flac", "application/octet-stream"))
        assertTrue(HopCrate.isAudio("untitled", "audio/ogg"))
        assertFalse(HopCrate.isAudio("cover.jpg", "image/jpeg"))
        assertFalse(HopCrate.isAudio("notes", null))
    }

    @Test fun everyControlIsReachableAndNoDirectionIsADeadEnd() {
        for (canvas in listOf(Size(1920f, 1080f), Size(1240f, 1080f), Size(640f, 480f))) {
            val layout = HopLayout(manifest, canvas)
            val steps = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)
            for (control in HopControl.entries) {
                for ((dx, dy) in steps) assertNotEquals("$control $dx,$dy", control, layout.neighbour(control, dx, dy))
            }
            val reached = mutableSetOf(HopControl.START)
            val queue = ArrayDeque(listOf(HopControl.START))
            while (queue.isNotEmpty()) {
                val from = queue.removeFirst()
                for ((dx, dy) in steps) if (reached.add(layout.neighbour(from, dx, dy))) queue.add(layout.neighbour(from, dx, dy))
            }
            assertEquals(HopControl.entries.toSet(), reached)
        }
    }

    @Test fun aTouchFindsTheControlDrawnThere() {
        val layout = HopLayout(manifest, Size(1920f, 1080f))
        for (control in HopControl.entries) {
            val centre = layout.bounds(control).centre
            assertEquals(control, layout.controlAt(layout.deck(layout.px(centre))))
        }
        assertEquals(null, layout.controlAt(manifest.spindle))
    }

    @Test fun deckPitchStaysOnTheClearStripAndReceivesTouchesAcrossTheTrack() {
        for (canvas in listOf(Size(1920f, 1080f), Size(1240f, 1080f), Size(640f, 480f))) {
            val layout = HopLayout(manifest, canvas, deckOnly = true)
            val slider = layout.bounds(HopControl.PITCH)
            // In deck.webp the transport lettering begins at y=392. Allow room for the focus outline.
            assertTrue(slider.top > layout.bounds(HopControl.SPEED_33).bottom)
            assertTrue(slider.top > layout.bounds(HopControl.SPEED_45).bottom)
            assertTrue(slider.bottom + 4f < 392f)
            assertTrue(slider.left >= 440f && slider.right <= 552f)
            assertEquals(102f, slider.width, 0.01f)
            assertEquals(28f, slider.height, 0.01f)
            for (x in listOf(slider.left + 1f, slider.centre.x, slider.right - 1f)) {
                for (y in listOf(slider.top + 1f, slider.centre.y, slider.bottom - 1f)) {
                    assertEquals(HopControl.PITCH, layout.controlAt(layout.deck(layout.px(x, y))))
                }
            }
            assertEquals(null, layout.controlAt(DeckPoint(452f, 280f)))
        }
    }

    @Test fun vinylInspectionClampsTheViewAndFitsBothLabelLines() {
        for (r in listOf(36f, 72f, 256f, 720f)) {
            for ((y, height) in listOf(-.48f to .21f, -.25f to .21f, .41f to .42f)) {
                val width = labelChord(r, y * r, height * r)
                assertTrue(width > r)
                assertTrue(kotlin.math.hypot(width * .5f, r * (abs(y) + height * .5f)) <= r * .901f)
            }
        }
        val tilted = VinylPose().adjust(Offset(5f, -5f), 1f, 0f, false)
        assertEquals(52f, tilted.pitch, .001f)
        assertEquals(60f, tilted.yaw, .001f)
        val zoom = tilted.adjust(Offset(-8f, 8f), 7f, 380f, true)
        assertEquals(3f, zoom.zoom, .001f)
        assertEquals(20f, zoom.twist, .001f)
        assertEquals(Offset(-.9f, .9f), zoom.pan)
        assertEquals(Offset.Zero, zoom.adjust(Offset.Zero, .1f, 0f, true).pan)
        assertEquals(zoom, zoom.adjust(Offset.Zero, Float.NaN, 0f, true))
    }

    @Test fun strobePhysicsFreezesAtNominalSpeedAndDriftsOffSync() {
        assertEquals(.064, StrobePhysics.TARGET_PLUS_6, 1e-9)
        for (target in listOf(.064, .033, 0.0, -.033)) {
            assertEquals(0.0, StrobePhysics.bandDriftRatio(1.0 + target, 1.0, target), 1e-9)
        }
        assertEquals(.4, StrobePhysics.advancePhase(0.0, .01, 1.0, 100.0 / 3), 1e-9)
        assertEquals(.54, StrobePhysics.advancePhase(0.0, .01, 1.0, 45.0), 1e-9)
        assertEquals(0.0, StrobePhysics.driftRatio(1.0, 1.0), 1e-9)
        assertTrue(StrobePhysics.isLocked(motorOn = true, actualRate = 1.0, nominalRate = 1.0))
        assertFalse(StrobePhysics.isLocked(motorOn = false, actualRate = 1.0, nominalRate = 1.0))
        assertFalse(StrobePhysics.isLocked(motorOn = true, actualRate = 1.04, nominalRate = 1.0))
        val lockedPhase = StrobePhysics.advancePhase(0.25, drift = 0.0, elapsedSeconds = 0.5)
        assertEquals(0.25, lockedPhase, 1e-9)
        val fastPhase = StrobePhysics.advancePhase(0.25, drift = 0.05, elapsedSeconds = 0.1)
        assertTrue(fastPhase > 0.25)
        val slowPhase = StrobePhysics.advancePhase(0.01, drift = -0.05, elapsedSeconds = 0.1)
        assertTrue(slowPhase in 0.0..1.0)
        assertEquals(8.0f, StrobePhysics.clampPitch(12.0f), 0f)
        assertEquals(-8.0f, StrobePhysics.clampPitch(-12.0f), 0f)
    }

    @Test fun crateParsesFilenamesAndTrackNumbers() {
        val numbered = HopCrate.parseFileName("03 - The Beatles - I Want To Hold Your Hand.mp3", "1964 Hits")
        assertEquals(3, numbered.trackNumber)
        assertEquals("The Beatles", numbered.artist)
        assertEquals("I Want To Hold Your Hand", numbered.title)
        assertEquals("1964 Hits", numbered.album)
        val simple = HopCrate.parseFileName("Billie Jean.flac", "")
        assertEquals(0, simple.trackNumber)
        assertEquals("", simple.artist)
        assertEquals("Billie Jean", simple.title)
    }
}
