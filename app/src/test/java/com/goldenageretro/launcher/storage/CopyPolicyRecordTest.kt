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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Behavioral JVM verification of [CopySwap] rollback guarantees and [CopyCodecs] companion/place edge cases. */
class CopyPolicyRecordTest {

    private class MemoryDocs(
        initial: Map<String, String>,
        private val failRenameOnCall: Int? = null,
    ) : CopySwap.Docs<String> {
        val files = LinkedHashMap(initial)
        val deleted = mutableListOf<String>()
        private var renameCalls = 0

        override fun exists(doc: String): String? = files[doc]

        override fun rename(doc: String, name: String): String? {
            renameCalls++
            if (failRenameOnCall != null && renameCalls == failRenameOnCall) return null
            if (doc !in files) return null
            files[doc] = name
            return doc
        }

        override fun delete(doc: String): Boolean {
            deleted += doc
            return files.remove(doc) != null
        }
    }

    @Test fun swapReplacesEarlierFilesAtomicallyAndDeletesAsideAfterDurableRecord() {
        val docs = MemoryDocs(mapOf("old1" to "game.bin", "old2" to "game.cue", "new1" to "part1", "new2" to "part2"))
        var recorded: List<String>? = null
        val placed = CopySwap.swap(
            docs = docs,
            earlier = listOf("old1", "old2"),
            fresh = listOf("new1" to "game.bin", "new2" to "game.cue"),
        ) { items ->
            // Earlier files must still be set aside (not deleted yet) while record writes.
            assertEquals("game.bin.previous", docs.files["old1"])
            assertEquals("game.cue.previous", docs.files["old2"])
            recorded = items
            true
        }
        assertEquals(listOf("new1", "new2"), placed)
        assertEquals(listOf("new1", "new2"), recorded)
        assertEquals(mapOf("new1" to "game.bin", "new2" to "game.cue"), docs.files)
        assertEquals(listOf("old1", "old2"), docs.deleted)
    }

    @Test fun swapRollsBackWhenSettingAsideSecondEarlierFileFails() {
        val docs = MemoryDocs(
            mapOf("old1" to "game.bin", "old2" to "game.cue", "new1" to "part1"),
            failRenameOnCall = 2,
        )
        val placed = CopySwap.swap(docs, listOf("old1", "old2"), listOf("new1" to "game.bin")) { true }
        assertNull(placed)
        assertEquals("game.bin", docs.files["old1"])
        assertEquals("game.cue", docs.files["old2"])
        assertEquals("part1", docs.files["new1"])
        assertTrue(docs.deleted.isEmpty())
    }

    @Test fun swapRollsBackAndDeletesPartiallyPlacedFreshFilesOnRenameFailure() {
        val docs = MemoryDocs(
            mapOf("old1" to "game.bin", "new1" to "part1", "new2" to "part2"),
            failRenameOnCall = 3, // 1=old1 aside, 2=new1 placed, 3=new2 fails
        )
        val placed = CopySwap.swap(docs, listOf("old1"), listOf("new1" to "game.bin", "new2" to "game.cue")) { true }
        assertNull(placed)
        assertEquals("game.bin", docs.files["old1"])
        assertFalse("new1" in docs.files)
        assertEquals(listOf("new1"), docs.deleted)
    }

    @Test fun swapRollsBackWhenRecordPersistenceReturnsFalse() {
        val docs = MemoryDocs(mapOf("old1" to "game.bin", "new1" to "part1"))
        val placed = CopySwap.swap(docs, listOf("old1"), listOf("new1" to "game.bin")) { false }
        assertNull(placed)
        assertEquals("game.bin", docs.files["old1"])
        assertFalse("new1" in docs.files)
        assertEquals(listOf("new1"), docs.deleted)
    }

    @Test fun swapSkipsAlreadyMissingEarlierFiles() {
        val docs = MemoryDocs(mapOf("new1" to "part1"))
        val placed = CopySwap.swap(docs, listOf("already-gone"), listOf("new1" to "game.bin")) { true }
        assertEquals(listOf("new1"), placed)
        assertEquals("game.bin", docs.files["new1"])
    }

    @Test fun settleAndOriginalOfHonorFreeNameAndJournaledName() {
        val restoreDocs = MemoryDocs(mapOf("aside" to "game.bin.previous"))
        assertTrue(CopySwap.settle(restoreDocs, "aside", "game.bin", current = null))
        assertEquals("game.bin", restoreDocs.files["aside"])

        val deleteDocs = MemoryDocs(mapOf("aside" to "game.bin.previous", "curr" to "game.bin"))
        assertTrue(CopySwap.settle(deleteDocs, "aside", "game.bin", current = "curr"))
        assertFalse("aside" in deleteDocs.files)
        assertEquals("game.bin", deleteDocs.files["curr"])

        assertEquals("recorded.bin", CopySwap.originalOf("other.previous", "recorded.bin"))
        assertEquals("track.deadbeef", CopySwap.originalOf("track.deadbeef.previous", null))
    }

    @Test fun companionsEnforces64EntryCapDeduplicationAndRejectsDotAndBlankEntries() {
        val exactly64 = (1..64).joinToString("\n") { "DATAFILE \"track$it.bin\"" }.toByteArray()
        assertEquals(64, CopyCodecs.companions("disc.toc", exactly64)?.size)

        val over64 = (1..65).joinToString("\n") { "DATAFILE \"track$it.bin\"" }.toByteArray()
        assertNull(CopyCodecs.companions("disc.toc", over64))

        val duplicates = "DATAFILE \"t1.bin\"\nAUDIOFILE \"t1.bin\"\nFILE \"t2.bin\"\n".toByteArray()
        assertEquals(listOf("t1.bin" to true, "t2.bin" to true), CopyCodecs.companions("disc.toc", duplicates))

        assertNull(CopyCodecs.companions("disc.toc", "DATAFILE \".\"\n".toByteArray()))
        assertNull(CopyCodecs.companions("disc.toc", "DATAFILE \"..\"\n".toByteArray()))
        assertNull(CopyCodecs.companions("disc.toc", "DATAFILE \"   \"\n".toByteArray()))
        assertNotNull(CopyCodecs.recordedPlace("home:"))
        assertEquals(null to "Documents", CopyCodecs.recordedPlace("home:"))
    }
}
