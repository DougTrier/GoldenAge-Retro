/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.storage

import com.goldenageretro.launcher.SourceRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Games stored twice delete no game file in 1.33.0.0 (Doug, 2026-11-25, after Codex's release re-audit: "Turn deleting
 * off"; INV-828): the drive cleanup is not offered, and Show once hides a copy without touching it. A game folder reads
 * as a person would say it.
 */
class DuplicateCleanupTest {
    @Test fun foldersReadAsAPersonWouldSayThem() {
        fun name(folder: String) = DuplicateCleanup.folderName(folder, "Internal storage", "SD card")
        assertEquals("Internal storage › Games", name("primary:Games"))
        assertEquals("SD card › Games › n64", name("ABCD-1234:Games/n64"))
        assertEquals("SD card", name("ABCD-1234:"))
        // Goldenage's own direct device folders (Codex release re-audit 8).
        assertEquals("Internal storage › Games", name("shared-primary:Games"))
        assertEquals("SD card › Games", name("shared-ABCD-1234:Games"))
        assertEquals("Internal storage › Games", name("internal:Games"))
        assertEquals("an unknown share keeps its ID rather than inventing a name", "smb-0000abcd:Games", name("smb-0000abcd:Games"))
    }

    @Test fun gamesStoredTwiceDeleteNoFile() {
        val delete = Regex("""\.delete\(|deleteDocument|deleteIfExists|deleteRecursively|\.clean\(""")
        for (path in listOf("src/main/java/com/goldenageretro/launcher/storage/DuplicateCleanup.kt",
            "src/main/java/com/goldenageretro/launcher/storage/StoredTwiceSection.kt")) {
            val text = SourceRule.structural(path, "1.33.0.0 offers no duplicate delete (Doug, 2026-11-25)")
            assertEquals("$path deletes nothing", emptyList<String>(), delete.findAll(text).map { it.value }.toList())
        }
        val strings = SourceRule.structural("src/main/res/values/resources-cleanup1139.xml",
            "the delete action's words are gone with it")
        assertFalse("no Free up space or Delete action", "cleanup_delete" in strings || "cleanup_from" in strings)
        // What the screen tells the person matches it (Codex release re-audit 3): no word of a delete it cannot do.
        val screen = SourceRule.structural("src/main/res/values/resources-twice621.xml",
            "Games stored twice describes only Show once and Show both")
        for (word in listOf("Free up space", "delete", "Delete")) assertFalse("\"$word\" on the screen", word in screen)
    }

    /**
     * Baseline 622 is off in 1.33.0.0 (Doug, 2026-11-25, after Codex's seventh release re-audit: "Turn it off"): Play
     * never reads the copies shown once to send one in a game's place, and the Library's copy rule is constant false,
     * so no card reads as playable through a copy.
     */
    @Test fun playNeverSendsACopyShownOnceInAGamesPlace() {
        val play = SourceRule.structural("src/main/java/com/goldenageretro/launcher/launch/GameLauncher.kt",
            "Play does not substitute a copy shown once in 1.33.0.0")
        for (word in listOf("GameAliases", "copiesOf", "shownOnceCopies", "provenCopiesOf")) {
            assertFalse("Play reads $word", word in play)
        }
        val rule = SourceRule.structural(
            "../core/persistence/src/main/java/com/goldenageretro/persistence/LibraryAliasAvailability.kt",
            "the Library shows no game as playable through a copy in 1.33.0.0")
        assertTrue("the copy rule is off", Regex("""val availableCopy = "0"""").containsMatchIn(rule))
    }

    /**
     * Games stored twice is off in 1.33.0.0 (Doug, 2026-11-25, after Codex's eighth release re-audit: "Turn the
     * machinery off"): the Storage page offers no Games stored twice, and the pass after a scan gathers no proofs,
     * merges no renamed file and hides no network copy.
     */
    @Test fun gamesStoredTwiceIsNotOffered() {
        val layout = SourceRule.structural("src/main/java/com/goldenageretro/launcher/storage/StorageLayout873.kt",
            "the Storage page has no Games stored twice area in 1.33.0.0")
        assertFalse("no Twice area", Regex("""Twice\(R\.string""").containsMatchIn(layout))
        val pass = SourceRule.structural("src/main/java/com/goldenageretro/launcher/storage/ContentHashWork.kt",
            "the pass after a scan does no stored-twice work in 1.33.0.0")
        val start = pass.substringAfter("fun start(context: Context)").substringBefore("fun stop()")
        for (call in listOf("run(", "PreferDevice", "reconcileRelocations")) {
            assertFalse("the pass calls $call", call in start)
        }
    }
}
