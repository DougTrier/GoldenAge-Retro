/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-06.06 T05 end to end on real files (baseline 513): a multi-file, multi-track CUE, a canonical three-track GDI and
 * an M3U whose two discs (each a CUE with its track) live in subfolders are scanned through the production descriptor
 * reader. Each set is one game; every track, raw track and nested disc sheet is suppressed, so no track becomes a card;
 * a rescan keeps the same three identities; no source file changes.
 */
@RunWith(AndroidJUnit4::class)
class DiscSetDiskScanTest {
    private fun track(seed: Int) = ByteArray(2352 * 2) { ((it + seed) % 253).toByte() }

    /** INV-05, INV-128, INV-01 (T05, T128, T01): three disc sets publish three games and no track spam. */
    @Test fun cueGdiAndMultiDiscPlaylistEachPublishOneGameAndNoTrackCards() = runBlocking {
        withOwnedFolderScanFixture { f ->
            f.write("psx/Multi Track/game.cue", ("FILE \"track01.bin\" BINARY\nTRACK 01 MODE1/2352\nINDEX 01 00:00:00\n" +
                "TRACK 02 AUDIO\nINDEX 01 02:00:00\nFILE \"track02.bin\" BINARY\nTRACK 03 AUDIO\nINDEX 01 00:00:00\n").toByteArray())
            f.write("psx/Multi Track/track01.bin", track(1)); f.write("psx/Multi Track/track02.bin", track(2))
            f.write("dreamcast/GDI Game/disc.gdi", "3\n1 0 4 2352 track01.bin 0\n2 756 0 2352 track02.raw 0\n3 45000 4 2048 track03.bin 0\n".toByteArray())
            f.write("dreamcast/GDI Game/track01.bin", track(3)); f.write("dreamcast/GDI Game/track02.raw", track(4))
            f.write("dreamcast/GDI Game/track03.bin", track(5))
            f.write("psx/Two Discs/Two Discs.m3u", "Disc 1/disc1.cue\nDisc 2/disc2.cue\n".toByteArray())
            for (disc in 1..2) {
                f.write("psx/Two Discs/Disc $disc/disc$disc.cue", "FILE \"disc$disc.bin\" BINARY\nTRACK 01 MODE2/2352\nINDEX 01 00:00:00\n".toByteArray())
                f.write("psx/Two Discs/Disc $disc/disc$disc.bin", track(10 + disc))
            }
            f.register()
            val before = f.snapshot()

            val status = f.scan()
            assertTrue("$status", OwnedFolderScanFixture.claimsComplete(status))
            val id = { relative: String -> "${f.treeDocumentId}/$relative" }
            val games = listOf("psx/Multi Track/game.cue", "dreamcast/GDI Game/disc.gdi", "psx/Two Discs/Two Discs.m3u").map(id)
            val members = listOf("psx/Multi Track/track01.bin", "psx/Multi Track/track02.bin", "dreamcast/GDI Game/track01.bin",
                "dreamcast/GDI Game/track02.raw", "dreamcast/GDI Game/track03.bin", "psx/Two Discs/Disc 1/disc1.cue",
                "psx/Two Discs/Disc 1/disc1.bin", "psx/Two Discs/Disc 2/disc2.cue", "psx/Two Discs/Disc 2/disc2.bin").map(id)
            val dispositions = f.dispositions()
            for (game in games) assertEquals("$game is the set's one card", "visible", dispositions[game])
            for (member in members) assertEquals("$member never becomes its own card", "suppressed", dispositions[member])
            assertEquals("three sets, three games", 3L, (status as LibraryScanStatus.Published).gameCount)
            val ids = f.projectedGameIds()
            assertEquals(3, ids.size); assertEquals(3, ids.distinct().size)
            val cards = f.browseCards()
            assertEquals(games.toSet(), cards.map { it.sourceDocumentId }.toSet())
            assertTrue(f.countsAgree())
            assertEquals("no source file changed", before, f.snapshot())

            val again = f.scan(fresh = true)
            assertTrue("$again", again is LibraryScanStatus.Published)
            assertEquals("a rescan keeps the three identities", ids, f.projectedGameIds())
            assertEquals(before, f.snapshot())
        }
    }
}
