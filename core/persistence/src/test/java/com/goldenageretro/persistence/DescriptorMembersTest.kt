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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-533 (baseline 614): a copied set takes exactly the files its sheet or playlist names, through the scanner's grammar. */
class DescriptorMembersTest {
    private fun cue(vararg files: String) = files.joinToString("\n") { "FILE \"$it\" BINARY\n  TRACK 01 MODE2/2352\n    INDEX 01 00:00:00" }

    @Test fun aSheetNamesItsTracksInOrder() {
        val text = cue("Game (Track 1).bin").replace("TRACK 01", "TRACK 01") + "\n" +
            "FILE \"Game (Track 2).bin\" BINARY\n  TRACK 02 AUDIO\n    INDEX 01 00:00:00"
        assertEquals(listOf(listOf("Game (Track 1).bin"), listOf("Game (Track 2).bin")),
            DescriptorMembers.of("Game.cue", text.toByteArray()))
    }

    @Test fun aPlaylistNamesItsDiscs() {
        assertEquals(listOf(listOf("Game (Disc 1).cue"), listOf("discs", "Game (Disc 2).cue")),
            DescriptorMembers.of("Game.m3u", "#EXTM3U\nGame (Disc 1).cue\ndiscs/Game (Disc 2).cue\n".toByteArray()))
    }

    @Test fun traversalDrivesSchemesAndUnknownLinesAreRefused() {
        assertNull(DescriptorMembers.of("Game.cue", cue("../other/Game.bin").toByteArray()))
        assertNull(DescriptorMembers.of("Game.m3u", "C:/Games/Game.cue\n".toByteArray()))
        assertNull(DescriptorMembers.of("Game.m3u", "content://x/Game.cue\n".toByteArray()))
        // An unknown directive is refused; CATALOG and the other standard commands are syntax only (INV-790).
        assertNull(DescriptorMembers.of("Game.cue", ("SESSION 2\n" + cue("Game.bin")).toByteArray()))
        assertNull(DescriptorMembers.of("Game.cue", cue("Game.bin", "Game.bin").toByteArray()))
    }

    @Test fun onlySheetsAndPlaylistsAreRead() {
        assertTrue(DescriptorMembers.handles("Game.CUE"))
        assertTrue(DescriptorMembers.handles("Game.gdi"))
        assertTrue(DescriptorMembers.handles("Game.m3u8"))
        assertFalse(DescriptorMembers.handles("Game.ccd"))
        assertFalse(DescriptorMembers.handles("Game.chd"))
        assertNull(DescriptorMembers.of("Game.chd", "anything".toByteArray()))
    }
}
