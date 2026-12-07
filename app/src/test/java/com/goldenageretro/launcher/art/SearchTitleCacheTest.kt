/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Hygiene and eviction tests for [SearchTitleCache]:
 * - Blank or oversized stamps are rejected without touching disk.
 * - Clear removes the cache file and WAL/SHM/journal sidecars cleanly.
 * - Missing or corrupt cache files return null without crashing search.
 */
class SearchTitleCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun rejectsBlankAndOversizedStampsAndMissingFile() {
        val target = File(temp.newFolder("title-cache"), "search-titles-v1.sqlite")
        val cache = SearchTitleCache(target)

        assertNull(cache.readAll(""))
        assertNull(cache.readAll("x".repeat(600)))
        assertNull(cache.readAll("head-1|e:0:0"))
        assertFalse(target.exists())
    }

    @Test fun clearRemovesCacheFileAndAllSidecars() {
        val dir = temp.newFolder("title-cache-clear")
        val target = File(dir, "search-titles-v1.sqlite")
        val wal = File(dir, "search-titles-v1.sqlite-wal")
        val shm = File(dir, "search-titles-v1.sqlite-shm")
        val journal = File(dir, "search-titles-v1.sqlite-journal")
        target.writeBytes(byteArrayOf(1, 2, 3))
        wal.writeBytes(byteArrayOf(4, 5))
        shm.writeBytes(byteArrayOf(6, 7))
        journal.writeBytes(byteArrayOf(8, 9))

        SearchTitleCache(target).clear()

        assertFalse(target.exists())
        assertFalse(wal.exists())
        assertFalse(shm.exists())
        assertFalse(journal.exists())
    }
}
