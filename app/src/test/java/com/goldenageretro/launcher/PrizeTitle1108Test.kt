/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-769 and INV-775: a prize with no cover always has a place for the game's name. A cartridge prints it on its label;
 * a disc is marked by hand like a blank CD-R: a light face from hub to rim, the name in straight rows above and below the
 * hub, never broken inside a word. Found on the Thor, 2026-11-03: Crash Tag Team Racing dropped a blank disc ("If there
 * is no artwork then the name is fine"); a small band and then rim-arc lettering (INV-773) could not be read ("still not
 * readable to me"; "the contrast difference between the CD color and the text color ... how we use to mark CDs with a
 * marker").
 */
class PrizeTitle1108Test {
    private val cartridges = listOf("nes", "super-nintendo", "nintendo-64", "nintendo-ds", "gameboy-advance", "switch",
        "wonderswan", "pokemon-mini")
    private val discs = listOf("playstation", "playstation-2", "psp", "xbox", "gamecube", "dreamcast", "saturn")

    /** A width per letter, as a share of the picture, standing in for the theme font in the fitting rule only. */
    private fun letters(share: Float): (String) -> Float = { it.length * share }

    @Test fun aCartridgePrintsOnItsLabel() {
        for (system in cartridges) {
            val media = PrizeShelf.of(system)
            assertNotNull(system, media.titleArea())
            assertEquals(system, media.label, media.titleArea())
            assertNull("$system is not a disc", media.discFace())
        }
    }

    @Test fun aDiscIsMarkedInStraightRowsRoundTheHub() {
        for (system in discs) {
            val media = PrizeShelf.of(system)
            val disc = checkNotNull(media.disc) { system }
            val face = checkNotNull(media.discFace()) { system }
            val edge = minOf(disc.cx, 1f - disc.cx, disc.cy, 1f - disc.cy)
            assertTrue("$system: the face stays inside the disc", face.edge <= edge)
            assertTrue("$system: the hub stays clear", face.hub >= disc.inner)
            val rows = face.rows(0.1f)
            assertEquals("$system: two rows above the hub and two below", 4, rows.size)
            assertEquals("$system: top to bottom", rows.sortedBy { it.offset }.map { it.offset }, rows.map { it.offset })
            for (row in rows) {
                assertTrue("$system: off the hub", kotlin.math.abs(row.offset) - 0.05f >= face.hub - 1e-4f)
                val far = kotlin.math.abs(row.offset) + 0.05f
                val half = kotlin.math.sqrt(face.edge * face.edge - far * far)
                assertTrue("$system: inside the rim", row.width / 2 <= half)
                assertTrue("$system: wide enough to write in", row.width >= face.edge * 0.4f)
            }
            // Letters a tenth of the picture tall: far larger than the rim arc's (INV-773), which Doug could not read.
            val first = face.choices(0.1f).first()
            assertEquals("$system: a short name sits just above the hub", 1, first.size)
            assertTrue("$system: just above the hub", first.single().offset < 0f && first.single().offset == rows[1].offset)
        }
    }

    @Test fun aNameFillsRowsAtWordBoundariesAboveTheHubFirst() {
        val face = checkNotNull(PrizeShelf.of("playstation").discFace())
        val sets = face.choices(0.1f)
        val fitted = sets.firstNotNullOf { set -> DiscFace.fit("Crash Tag Team Racing", set, letters(0.06f))?.let { it to set } }
        assertEquals(listOf("Crash Tag", "Team Racing"), fitted.first)
        assertTrue("both above the hub", fitted.second.all { it.offset < 0f })
        assertEquals(listOf("Daytona USA"), DiscFace.fit("Daytona USA", sets.first(), letters(0.06f)))
        // A word wider than its row is never broken: the caller writes smaller.
        assertNull(DiscFace.fit("Supercalifragilisticexpialidocious", sets.last(), letters(0.06f)))
        // Words left over are refused, not dropped.
        assertNull(DiscFace.fit("One Two Three Four Five Six Seven Eight Nine Ten Eleven Twelve", sets.last(), letters(0.06f)))
    }

    /** INV-775: written in the theme's reel text on its reel paper, which the theme refuses unless they read together. */
    @Test fun theInkAndFaceAreTheThemesReelColours() {
        val root = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        val text = java.io.File(root, "app/src/main/java/com/goldenageretro/launcher/RandomGamePrizeArt.kt").readText()
        val prize = text.substring(text.indexOf("internal fun Prize("))
        assertTrue("ink", "val ink = theme.ink(ColorRole.REEL_TEXT)" in prize)
        assertTrue("face", "val paper = theme.ink(ColorRole.REEL)" in prize)
        assertTrue("the face is drawn", "drawCircle(paper" in prize)
        assertTrue("no rim arc left", "rotate(degrees" !in prize)
    }

    /** INV-774: a disc is drawn half again larger than the tray fits it (Doug: "about 50% bigger"); cartridges are not. */
    @Test fun aDiscIsDrawnHalfAgainLarger() {
        assertEquals(1.5f, DISC_GROWTH, 0f)
        val root = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }
        org.junit.Assume.assumeTrue("no source tree on this machine", root != null)
        val text = java.io.File(root, "app/src/main/java/com/goldenageretro/launcher/RandomGamePrizeArt.kt").readText()
        assertTrue("only a disc grows", "* (if (disc != null) DISC_GROWTH else 1f)" in text)
        assertTrue("it may rise out of the tray", "wrapContentSize(Alignment.BottomCenter, unbounded = true)" in text)
    }
}
