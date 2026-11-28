/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * INV-804 on Doug's own PC Engine CD (read only, from his zip, where this machine has it): a Redump set whose data
 * track 2 is its own file with a 3-second pregap before INDEX 01. The zip, its sheet and its track are named only in
 * the owner's private file ([PrivateDiscs]).
 */
class DougsPcEngineCd1126Test {
    @Test fun dougsPcEngineCdIsReadAsOne1126() {
        val zip = PrivateDiscs.file("pceZip")
        val sheetName = PrivateDiscs.value("pceSheet")
        val trackName = PrivateDiscs.value("pceTrack")
        ZipFile(zip).use { z ->
            val sheet = z.getInputStream(z.getEntry(sheetName)).use { it.readBytes() }
            val syntax = (DescriptorSyntaxReader.read(sheetName, sheet) as DescriptorSyntaxReadResult.Parsed).syntax
            val (track, offset) = DiscImageReader.dataTrack(syntax)!!
            assertEquals(trackName, syntax.locators[track.memberOrdinal])
            assertEquals("INDEX 01 at 00:03:00 of its own file", 225L * 2352, offset)
            val bytes = z.getInputStream(z.getEntry(trackName)).use { input ->
                var skipped = 0L
                while (skipped < offset) skipped += input.skip(offset - skipped)
                input.readNBytes(DiscImageReader.REQUIRED_PREFIX_BYTES)
            }
            assertEquals(listOf("pc-engine-cd"), DiscImageReader.readTrack(bytes, track.mode).platformIds)
        }
    }
}
