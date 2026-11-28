/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Positive and negative regression tests for GA-IND-004:
 * - Search index writes atomically through a temp file and cleans stale sidecars.
 * - Corrupt or oversized existing cache files are evicted/replaced cleanly rather than permanently poisoning the cache.
 */
class LibrarySearchIndexRecoveryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun atomicReplacementReplacesCorruptAndOversizedFileAndCleansSidecars() {
        val dir = temp.newFolder("cache")
        val target = File(dir, "library-search-index-v1.sqlite")
        val wal = File(dir, "library-search-index-v1.sqlite-wal")
        val shm = File(dir, "library-search-index-v1.sqlite-shm")
        val journal = File(dir, "library-search-index-v1.sqlite-journal")

        // Seed oversized corrupt file + stale sidecars.
        target.writeBytes(ByteArray(4096) { 0x55 })
        wal.writeBytes(byteArrayOf(1, 2, 3))
        shm.writeBytes(byteArrayOf(4, 5, 6))
        journal.writeBytes(byteArrayOf(7, 8, 9))

        assertTrue(SearchIndexCacheFiles.isOversizedOrEmpty(target, maxFileBytes = 1024L))

        val freshBytes = "valid-index-bytes".toByteArray()
        SearchIndexCacheFiles.replaceAtomically(target, maxFileBytes = 1024L) { tmp ->
            tmp.writeBytes(freshBytes)
        }

        assertTrue(target.isFile)
        assertArrayEquals(freshBytes, target.readBytes())
        assertFalse("stale -wal sidecar must be removed", wal.exists())
        assertFalse("stale -shm sidecar must be removed", shm.exists())
        assertFalse("stale -journal sidecar must be removed", journal.exists())
        assertTrue("no leftover temp files", dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test fun failedTempBuildPreservesExistingTargetAndCleansUpTempFile() {
        val dir = temp.newFolder("cache-fail")
        val target = File(dir, "library-search-index-v1.sqlite")
        val original = "original-valid".toByteArray()
        target.writeBytes(original)

        val failed = runCatching {
            SearchIndexCacheFiles.replaceAtomically(target, maxFileBytes = 1024L) { tmp ->
                tmp.writeBytes(ByteArray(2048) { 0x11 }) // exceeds maxFileBytes
            }
        }
        assertTrue(failed.isFailure)
        assertArrayEquals(original, target.readBytes())
        assertTrue("failed temp file must be cleaned up", dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    @Test fun unlinkWithSidecarsEvictsCorruptCacheAndSidecarsCleanly() {
        val dir = temp.newFolder("cache-evict")
        val target = File(dir, "library-search-index-v1.sqlite")
        val wal = File(dir, "library-search-index-v1.sqlite-wal")
        target.writeText("corrupt garbage")
        wal.writeText("stale wal")

        SearchIndexCacheFiles.unlinkWithSidecars(target)
        assertFalse(target.exists())
        assertFalse(wal.exists())
    }
}
