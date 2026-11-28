/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-531 (baseline 613): what a copy may delete, and which copies make room. */
class GameCopiesTest {
    private val root = "primary:Goldenage Copies"

    /** Baseline 623: what a CloneCD, Alcohol or cdrdao image needs beside it. */
    @Test fun ccdMdsAndTocImagesNameTheFilesTheyNeed() {
        assertEquals(listOf("Game.img" to true, "Game.sub" to false), GameCopies.companions("Game.ccd", null))
        assertEquals(listOf("Game.mdf" to true), GameCopies.companions("Game.MDS", null))
        val toc = "CD_ROM\nTRACK MODE1_RAW\nDATAFILE \"Game (Track 1).bin\"\nTRACK AUDIO\nFILE \"Game (Track 2).bin\" 0\n"
        assertEquals(listOf("Game (Track 1).bin" to true, "Game (Track 2).bin" to true),
            GameCopies.companions("Game.toc", toc.toByteArray()))
    }

    @Test fun aTocNamingAnotherFolderOrNothingIsRefused() {
        assertNull(GameCopies.companions("Game.toc", "DATAFILE \"../other/Game.bin\"\n".toByteArray()))
        assertNull(GameCopies.companions("Game.toc", "DATAFILE \"disc\\Game.bin\"\n".toByteArray()))
        assertNull(GameCopies.companions("Game.toc", "CD_ROM\n".toByteArray()))
        assertNull(GameCopies.companions("Game.toc", null))
        assertNull(GameCopies.companions("Game.iso", null))
    }

    @Test fun onlyAFileDirectlyInAGamesOwnFolderMayBeDeleted() {
        assertTrue(GameCopies.deletable(root, "$root/game-1/Sonic.zip"))
        assertTrue(GameCopies.deletable(root, "$root/game-1/Sonic.zip.part"))
        // The copies folder itself, a game's folder, deeper files, other folders and the originals are refused.
        assertFalse(GameCopies.deletable(root, root))
        assertFalse(GameCopies.deletable(root, "$root/game-1"))
        assertFalse(GameCopies.deletable(root, "$root/game-1/saves/Sonic.srm"))
        assertFalse(GameCopies.deletable(root, "primary:Goldenage Copies Old/game-1/Sonic.zip"))
        assertFalse(GameCopies.deletable(root, "primary:ROMs/Genesis/Sonic.zip"))
        assertFalse(GameCopies.deletable(root, "$root/../ROMs/Sonic.zip"))
        assertFalse(GameCopies.deletable(root, "$root//Sonic.zip"))
    }

    private fun copy(id: String, size: Long, used: Long, pinned: Boolean = false) =
        GameCopy(id, id, "tree", "doc-$id", size, 0, "hash", "copies", "copy-$id", used, pinned)

    @Test fun theLeastRecentlyPlayedUnpinnedCopiesGoFirstAndOnlyAsManyAsNeeded() {
        val copies = listOf(copy("a", 10, used = 300), copy("b", 10, used = 100), copy("c", 10, used = 200, pinned = true),
            copy("d", 10, used = 50))
        // 40 used of 45: 15 more needs 10 freed, which is the oldest unpinned copy alone.
        assertEquals(listOf("d"), GameCopies.evictions(copies, "new", 15, 45)!!.map { it.gameId })
        // 25 more needs 20: the two oldest unpinned, never the pinned one.
        assertEquals(listOf("d", "b"), GameCopies.evictions(copies, "new", 25, 45)!!.map { it.gameId })
        assertEquals(emptyList<GameCopy>(), GameCopies.evictions(copies, "new", 5, 45))
    }

    @Test fun noRoomEvenAfterRemovingEveryUnpinnedCopyRemovesNothing() {
        val copies = listOf(copy("a", 10, used = 1), copy("p", 30, used = 2, pinned = true))
        assertNull(GameCopies.evictions(copies, "new", 25, 45))
    }

    /** INV-882 (baseline 1175): a copy that cannot start is refused before any working copy is removed for it. */
    @Test fun noRoomOnTheDeviceEvenAfterTheRemovalsRemovesNothing() {
        val copies = listOf(copy("a", 10, used = 1), copy("b", 10, used = 2))
        val floor = StorageCare.LOW_SPACE
        // 35 more within 45 needs "a" removed; it gives back 10, so 25 free beyond the floor is just enough.
        assertEquals(GameCopies.Admission.Admit(listOf(copies[0])),
            GameCopies.admission(copies, "new", 35, 45, "copies", floor + 25))
        assertEquals(GameCopies.Admission.NoRoom, GameCopies.admission(copies, "new", 35, 45, "copies", floor + 24))
        assertEquals("free space unknown is never room", GameCopies.Admission.NoRoom,
            GameCopies.admission(copies, "new", 35, 45, "copies", null))
    }

    @Test fun aPlanThatCannotBeCarriedOutHereIsOverTheLimitBeforeAnythingIsRemoved() {
        val elsewhere = listOf(copy("a", 10, used = 1).copy(copyTree = "older-folder"), copy("b", 10, used = 2))
        assertEquals(GameCopies.Admission.OverLimit,
            GameCopies.admission(elsewhere, "new", 35, 45, "copies", Long.MAX_VALUE / 2))
        val pinned = listOf(copy("p", 30, used = 1, pinned = true))
        assertEquals(GameCopies.Admission.OverLimit,
            GameCopies.admission(pinned, "new", 25, 45, "copies", Long.MAX_VALUE / 2))
    }

    /**
     * Codex release re-audit 12: a recorded place keeps its card's own volume name and its path exactly as recorded, so
     * two cards with the same path, or a folder whose own name holds "›" and two nested folders, never read the same.
     */
    @Test fun aRecordedPlaceKeepsItsVolumeAndItsPathAsRecorded() {
        val places = listOf("1111-AAAA:Copies/g/Title.gbc", "2222-BBBB:Copies/g/Title.gbc",
            "primary:Games › Backups/g/Title.gbc", "primary:Games/Backups/g/Title.gbc")
            .map { GameCopies.recordedPlace(it) }
        assertEquals(listOf("1111-AAAA" to "Copies/g/Title.gbc", "2222-BBBB" to "Copies/g/Title.gbc",
            null to "Games › Backups/g/Title.gbc", null to "Games/Backups/g/Title.gbc"), places)
        assertEquals(4, places.toSet().size)
        assertEquals(null to "", GameCopies.recordedPlace("primary:"))
        assertEquals(null to "Documents/Copies/Title.gbc", GameCopies.recordedPlace("home:Copies/Title.gbc"))
        assertNull("not a document on this device's storage", GameCopies.recordedPlace("no volume"))
        assertNull(GameCopies.recordedPlace("odd volume!:Copies/Title.gbc"))
    }

    @Test fun aGamesOwnEarlierCopyIsNeverCountedOrRemovedToMakeRoomForItself() {
        val copies = listOf(copy("same", 40, used = 1), copy("other", 10, used = 2))
        assertEquals(emptyList<GameCopy>(), GameCopies.evictions(copies, "same", 30, 45))
    }
}
