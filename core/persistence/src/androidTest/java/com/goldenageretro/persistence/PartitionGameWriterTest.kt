/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import androidx.room.execSQL
import androidx.sqlite.SQLiteStatement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** Partition metadata only. Every exercise uses the production schema and rolls back on the same writer. */
@RunWith(AndroidJUnit4::class)
class PartitionGameWriterTest {
    @Test fun fullBatchesAndTailRoundTripAndIdenticalRowsCostNoWrites() = withMetadata {
        val rows = List(407) { i ->
            val row = entry("doc-$i")
            "id-$i" to if (i % 3 == 0) row.copy(
                file = row.file.copy(parentDocumentId = "folder-$i", mimeType = "text/plain"),
                mappingId = "map-$i", mappingRevision = i.toLong() + 1, headerTitle = "Title $i",
            ) else row
        }
        replaceAndCheck(rows)
        val before = LibraryProjectionQueries.totalChanges(this)
        replaceAndCheck(rows)
        replaceAndCheck(rows.reversed())
        assertEquals(before, LibraryProjectionQueries.totalChanges(this))
    }

    @Test fun eachFieldAloneCanChangeIncludingNullsHeaderEnrichmentAndRelink() = withMetadata {
        val original = entry("doc")
        val file = original.file
        val baseline = listOf("id" to original)
        replaceAndCheck(baseline)
        for (changed in listOf(
            original.copy(file = file.copy(parentDocumentId = "folder")),
            original.copy(file = file.copy(displayName = "Renamed")),
            original.copy(file = file.copy(mimeType = "text/plain")),
            original.copy(file = file.copy(sizeBytes = 5_000_000_000L)),
            original.copy(file = file.copy(lastModifiedMillis = 1_770_000_000_000L)),
            original.copy(file = file.copy(flags = 8L)),
            original.copy(platformId = "snes"),
            original.copy(classification = "FolderMismatch"),
            original.copy(disposition = "ignored"),
            original.copy(reason = "NonGameFile"),
            original.copy(mappingId = "manual"),
            original.copy(mappingRevision = 7L),
            original.copy(suppressedByDocumentId = "descriptor"),
            original.copy(headerState = "Unreadable"),
            original.copy(headerPlatformId = "snes"),
            original.copy(headerTitle = ""),
        )) {
            replaceAndCheck(listOf("id" to changed))
            replaceAndCheck(baseline)
        }
        // A background read may enrich the row between scans without changing its document ID or timestamps.
        execSQL("UPDATE scan_partition_game SET headerState='Verified',headerPlatformId='snes',headerTitle='Title'")
        val enriched = original.copy(headerState = "Verified", headerPlatformId = "snes", headerTitle = "Title")
        val before = LibraryProjectionQueries.totalChanges(this)
        replaceAndCheck(listOf("id" to enriched))
        assertEquals(before, LibraryProjectionQueries.totalChanges(this))
        replaceAndCheck(listOf("relinked" to enriched))
        replaceAndCheck(listOf("relinked" to original))
    }

    @Test fun sameCountReplacementAddsAndRemovesOnlyWithinTheExactPartition() = withMetadata {
        val other = listOf("other-id" to entry("a"))
        PartitionGameWriter.replace(this, "root", "other", other)
        PartitionGameWriter.replace(this, "second", "part", other)
        val a = "one" to entry("a")
        val b = "two" to entry("b")
        val c = "three" to entry("c")
        replaceAndCheck(listOf(a, b))
        replaceAndCheck(listOf(b, c))
        replaceAndCheck(listOf(a, b, c))
        replaceAndCheck(listOf(a, c))
        replaceAndCheck(emptyList())
        val before = LibraryProjectionQueries.totalChanges(this)
        replaceAndCheck(emptyList())
        assertEquals(before, LibraryProjectionQueries.totalChanges(this))
        assertEquals(other, read("root", "other"))
        assertEquals(other, read("second", "part"))
    }

    @Test fun duplicateDocumentEvenInTheTailRejectsBeforeAnyWrite() = withMetadata {
        val retained = listOf("old" to entry("doc-0"))
        replaceAndCheck(retained)
        val rows = List(407) { "new-$it" to entry("doc-$it") } + ("duplicate" to entry("doc-0"))
        val before = LibraryProjectionQueries.totalChanges(this)
        try {
            PartitionGameWriter.replace(this, "root", "part", rows)
            fail("duplicate document accepted")
        } catch (_: IllegalArgumentException) {
            assertEquals(before, LibraryProjectionQueries.totalChanges(this))
            assertEquals(retained, read("root", "part"))
        }
    }

    @Test fun utf16BindingCannotMergeTwoDistinctProviderIdsIntoOneRetainedRow() = withMetadata {
        // A valid supplementary character round-trips. A leading BOM is consumed by sqlite3_bind_text16.
        val retained = listOf("old" to entry("doc"), "other" to entry("doc-\uD83D\uDCC4"))
        replaceAndCheck(retained)
        val before = LibraryProjectionQueries.totalChanges(this)
        try {
            val aliases = listOf("first" to entry("doc"), "second" to entry("\uFEFFdoc"))
            PartitionGameWriter.replace(this, "root", "part", aliases)
            fail("two provider IDs collapsed into one SQLite key")
        } catch (_: IllegalArgumentException) {
            assertEquals(before, LibraryProjectionQueries.totalChanges(this))
            assertEquals(retained, read("root", "part"))
        }
    }

    @Test fun ninetyNineStaleRowsKeepTheSurvivorAndOneHundredReplaceThePartition() = withMetadata {
        val retained = "keep" to entry("a")
        val replacement = listOf(retained, "new" to entry("new"))
        val stale = List(100) { "old-$it" to entry("doc-$it") }
        for (count in listOf(99, 100)) {
            replaceAndCheck(listOf(retained) + stale.take(count))
            val before = LibraryProjectionQueries.totalChanges(this)
            replaceAndCheck(replacement)
            // The short path deletes only stale IDs and inserts one. A full clear also replaces the survivor.
            val expectedChanges = count + 1L + if (count == 100) 2L else 0L
            assertEquals(expectedChanges, LibraryProjectionQueries.totalChanges(this) - before)
        }
    }

    private fun entry(id: String) = ClassifiedPartitionFile(
        file = PartitionObservedFile(id, null, "Label $id", null, 10L, 20L, 0L, emptyList()),
        platformId = null, classification = "Unknown", disposition = "visible", reason = null,
        mappingId = null, mappingRevision = null, suppressedByDocumentId = null,
        headerState = "Deferred", headerPlatformId = null, headerTitle = null,
    )

    private suspend fun PooledConnection.replaceAndCheck(rows: List<Pair<String, ClassifiedPartitionFile>>) {
        PartitionGameWriter.replace(this, "root", "part", rows)
        assertEquals(rows.sortedBy { it.second.file.documentId }, read("root", "part"))
    }

    private fun SQLiteStatement.text(index: Int): String? = if (isNull(index)) null else getText(index)

    private suspend fun PooledConnection.read(root: String, partition: String) = usePrepared(
        "SELECT gameId,documentId,parentDocumentId,displayName,mimeType,sizeBytes,lastModifiedMillis,flags," +
            "platformId,classification,disposition,reason,mappingId,mappingRevision,suppressedByDocumentId," +
            "headerState,headerPlatformId,headerTitle FROM scan_partition_game " +
            "WHERE rootId=? AND partitionKey=? ORDER BY documentId"
    ) { row ->
        row.bindText(1, root)
        row.bindText(2, partition)
        buildList {
            while (row.step()) {
                val file = PartitionObservedFile(
                    row.getText(1), row.text(2), row.getText(3), row.text(4),
                    row.getLong(5), row.getLong(6), row.getLong(7), emptyList(),
                )
                add(row.getText(0) to ClassifiedPartitionFile(
                    file, row.text(8), row.getText(9), row.getText(10), row.text(11), row.text(12),
                    if (row.isNull(13)) null else row.getLong(13), row.text(14),
                    row.getText(15), row.text(16), row.text(17),
                ))
            }
        }
    }

    private class Rollback : RuntimeException()

    private fun withMetadata(test: suspend PooledConnection.() -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-partition-writer-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            try {
                store.bulkScanTransaction<Unit> {
                    execSQL(
                        "INSERT INTO library_root(rootId,grantUri,availability,availabilityRevision,androidProfile," +
                            "providerAuthority,treeDocumentId) VALUES " +
                            "('root','content://fixture/tree/tree','available',1,'personal','fixture','tree')," +
                            "('second','content://fixture/tree/second','available',1,'personal','fixture','second')"
                    )
                    execSQL(
                        "INSERT INTO scan_platform_partition(rootId,partitionKey,folderDocumentId,folderDisplayName," +
                            "folderMtimeMillis,fileCount,fingerprint,descriptorCount,rulesVersion,status," +
                            "lastScannedMillis) VALUES ('root','part','folder','Part',1,0,'a',0,1,'ready',1)," +
                            "('root','other','other','Other',1,0,'b',0,1,'ready',1)," +
                            "('second','part','second','Second',1,0,'c',0,1,'ready',1)"
                    )
                    test()
                    usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
                    throw Rollback()
                }
            } catch (_: Rollback) {
                store.assetTransaction {
                    usePrepared("SELECT 1 FROM scan_platform_partition LIMIT 1") { assertFalse(it.step()) }
                }
            }
        } finally {
            store.close()
            deleteTestDatabase(context, name)
        }
    }
}
