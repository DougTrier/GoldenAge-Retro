/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Doug's PC Engine CD sets on the Thor, 2026-11-04 (CloneCD: `.cue`, `.ccd`, `.img`, `.sub`): INV-806, a sheet's track
 * and index numbers may be one or two digits; INV-807, a CloneCD file beside its own disc's sheet is not a game.
 */
class CloneCdSets1127Test {
    private fun parse(text: String) = DescriptorSyntaxReader.read("game.cue", text.toByteArray())

    @Test fun singleDigitNumbersReadAsTwoDigitOnesAndTheBoundsStay1127() {
        val one = parse("FILE \"g.img\" BINARY\r\n   TRACK 1 AUDIO\r\n   INDEX 1 00:00:00\r\n   TRACK 2 MODE1/2352\r\n   INDEX 0 00:41:09\r\n   INDEX 1 00:43:09\r\n")
        val two = parse("FILE \"g.img\" BINARY\r\n  TRACK 01 AUDIO\r\n    INDEX 01 00:00:00\r\n  TRACK 02 MODE1/2352\r\n    INDEX 00 00:41:09\r\n    INDEX 01 00:43:09\r\n")
        assertTrue(one is DescriptorSyntaxReadResult.Parsed)
        assertEquals("the same tracks either way", (two as DescriptorSyntaxReadResult.Parsed).syntax.tracks,
            (one as DescriptorSyntaxReadResult.Parsed).syntax.tracks)
        for (bad in listOf("TRACK 0 AUDIO", "TRACK 100 AUDIO", "TRACK 001 AUDIO")) {
            assertEquals(bad, DescriptorSyntaxReadResult.InvalidStructure, parse("FILE \"g.img\" BINARY\r\n $bad\r\n INDEX 1 00:00:00\r\n"))
        }
        assertEquals("index numbers still rise", DescriptorSyntaxReadResult.InvalidStructure,
            parse("FILE \"g.img\" BINARY\r\n TRACK 1 AUDIO\r\n INDEX 1 00:00:00\r\n INDEX 1 00:01:00\r\n"))
    }

    @Test fun dougsCloneCdSheetReads1127() {
        val sheet = PrivateDiscs.file("cloneCdSheet")
        val parsed = DescriptorSyntaxReader.read(sheet.name, sheet.readBytes())
        assertTrue("$parsed", parsed is DescriptorSyntaxReadResult.Parsed)
        val (track, offset) = DiscImageReader.dataTrack((parsed as DescriptorSyntaxReadResult.Parsed).syntax)!!
        assertEquals(2, track.number)
        assertEquals("INDEX 1 00:43:09", (43L * 75 + 9) * 2352, offset)
    }

    @Test fun aCloneCdFileBesideItsOwnSheetIsACompanion1127() {
        assertEquals(listOf("Game.cue"), NonGameFiles.companionSiblings("Game.ccd"))
        assertTrue(NonGameFiles.discCompanion("Game.ccd", setOf("game.CUE")))
        assertFalse("no sheet of its own name: still a game", NonGameFiles.discCompanion("Game.ccd", setOf("Other.cue")))
        assertTrue("an .img beside its .ccd and no sheet", NonGameFiles.discCompanion("Game.img", setOf("Game.ccd")))
        assertFalse("an .img with a sheet is the sheet's member instead", NonGameFiles.discCompanion("Game.img", setOf("Game.ccd", "Game.cue")))
        assertFalse(NonGameFiles.discCompanion("Game.img", emptySet()))
        assertFalse("other files are never companions", NonGameFiles.discCompanion("Game.cue", setOf("Game.ccd")))
        assertTrue(NonGameFiles.companionSiblings("Game.bin").isEmpty())
    }
}
