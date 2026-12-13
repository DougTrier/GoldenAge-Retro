/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.net.Uri
import androidx.room.PooledConnection
import androidx.room.execSQL
import androidx.sqlite.SQLiteStatement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Only metadata inside one rolled-back transaction. No document provider, media files or directory scan. */
@RunWith(AndroidJUnit4::class)
class PartitionedBrowseReuseTest {
    private val root = PartitionRootSpec("root", Uri.parse("content://fixture/tree/tree"),
        "personal", "fixture", "tree", null, 1L)

    @Test fun fullBatchesRebindAllFieldsAcrossResetAndUseOnePartialTail() = withMetadata {
        val titles = LibraryBrowseTitles("en-US")
        val rows = List(301) { index ->
            val missing = (index + index / 150) % 2 == 1
            PendingBrowseRow("id-$index", "origin-$index", "generation-$index", "document-$index",
                if (missing) null else "platform-$index", "class-$index", if (missing) 1L else 0L,
                if (missing) null else "Label $index")
        }
        val prepared = PartitionTitlePreparation.prepare(titles, sequenceOf("Label 0", "Label 151")) { false }
        val widths = mutableListOf<Int>()
        var resets = 0
        var offset = 0
        val writer = object : PooledConnection {
            override suspend fun <R> usePrepared(sql: String, block: (SQLiteStatement) -> R): R {
                // Evaluate the exact VALUES list on the bundled driver without creating any Library entries.
                assertTrue(sql.startsWith("INSERT INTO library_browse_entry("))
                val values = sql.substring(sql.indexOf("VALUES "))
                widths += values.count { it == '?' }
                return this@withMetadata.usePrepared(values) { st ->
                    block(object : SQLiteStatement by st {
                        override fun step(): Boolean {
                            while (st.step()) checkBindings(st, rows[offset++], titles)
                            return false
                        }

                        override fun reset() {
                            resets++
                            st.reset()
                        }
                    })
                }
            }
        }
        PartitionedBrowseSqlPublisher.insertPendingRows(writer, "browse", rows, titles, prepared)
        assertEquals(listOf(150 * 14, 14), widths)
        assertEquals(3, resets)
        assertEquals(rows.size, offset)
    }

    private fun checkBindings(st: SQLiteStatement, row: PendingBrowseRow, titles: LibraryBrowseTitles) {
        val title = titles.source(row.displayName)
        fun text(column: Int) = if (st.isNull(column)) null else st.getText(column)
        assertEquals("browse", text(0))
        assertEquals(row.gameId, text(1))
        assertEquals(row.originBuildId, text(2))
        assertEquals(row.sourceGenerationId, text(3))
        assertEquals(row.sourceDocumentId, text(4))
        assertEquals(row.platformId, text(5))
        assertEquals(row.classification, text(6))
        assertEquals(row.unavailable, st.getLong(7))
        assertEquals(title.display, text(8))
        assertEquals(title.origin, text(9))
        assertEquals(title.normalized, text(10))
        assertEquals(title.alphaGroup, text(11))
        assertEquals(title.unknownOrder, st.getLong(12))
        assertArrayEquals(title.sortKey, if (st.isNull(13)) null else st.getBlob(13))
    }

    @Test fun completeReuseSkipsGapQueryAndBindsCurrentSourceAndAvailability() = withMetadata { meta ->
        val first = publish(meta, visible = 1, copy = false, gaps = true).single()
        execSQL("UPDATE scan_partition_game SET lastModifiedMillis=222,classification='FolderMismatch'")
        val current = publish(meta, visible = 1, copy = true, gaps = false).single()
        assertEquals(first.title, current.title)
        assertEquals(first.sortKey, current.sortKey)
        assertNotEquals(first.generation, current.generation)
        assertNotEquals(first.origin, current.origin)
        assertEquals(222L, current.modified)
        assertEquals("FolderMismatch", current.classification)
        assertEquals(0L, current.unavailable)

        val retained = publish(meta, visible = 1, copy = true, gaps = false, unavailable = true).single()
        assertEquals(current.copy(unavailable = 1L), retained)
    }

    @Test fun partialReuseFillsNewAndRenamedTitlesAndDropsRemovedRows() = withMetadata { meta ->
        publish(meta, visible = 1, copy = false, gaps = true)
        execSQL("UPDATE scan_partition_game SET disposition='visible' WHERE gameId='two'")
        val added = publish(meta, visible = 2, copy = true, gaps = true)
        assertEquals(listOf("INDIGO", "Blue"), added.map { it.title })
        execSQL("UPDATE scan_partition_game SET displayName='Green',lastModifiedMillis=333 WHERE gameId='one'")
        val renamed = publish(meta, visible = 2, copy = true, gaps = true)
        assertEquals(listOf("Green", "Blue"), renamed.map { it.title })
        assertEquals(333L, renamed.first().modified)
        assertNotEquals(added.first().sortKey, renamed.first().sortKey)
        assertEquals(added.last().sortKey, renamed.last().sortKey)
        execSQL("DELETE FROM scan_partition_game WHERE gameId='one'")
        assertEquals("Blue", publish(meta, 1, copy = true, gaps = false).single().title)
    }

    @Test fun localeChangeRegeneratesPresentationEvenWithTheSameVisibleCount() = withMetadata { meta ->
        assertEquals("indigo", publish(meta, 1, copy = false, gaps = true).single().normalized)
        val localized = publish(meta, 1, copy = false, gaps = true, locale = "tr-TR").single()
        assertEquals("ındıgo", localized.normalized)
        assertEquals("INDIGO", localized.title)
    }

    @Test fun fullScanAndSelectedOriginsAgreeOnTitlesAndPlatformCounts() = withMetadata { meta ->
        execSQL("INSERT OR IGNORE INTO platform VALUES ('gameboy',1)")
        execSQL("UPDATE scan_partition_game SET disposition='visible',platformId='gameboy' WHERE gameId='two'")
        val full = publish(meta, 2, copy = false, gaps = true)
        val expected = counts()
        assertEquals(listOf("all::2:0:1", "platform:gameboy:1:0:0", "review::0:0:0"), expected)
        val targeted = publish(meta, 2, copy = true, gaps = false, targeted = true)
        assertEquals(expected, counts())
        val incremental = publish(meta, 2, copy = true, gaps = false, fullScan = false)
        assertEquals(expected, counts())
        for (rows in listOf(targeted, incremental)) {
            for ((before, after) in full.zip(rows)) {
                assertEquals(before.copy(origin = after.origin, generation = after.generation), after)
            }
        }
        publish(meta, 2, copy = true, gaps = false, unavailable = true)
        assertEquals(listOf("all::2:2:1", "platform:gameboy:1:1:0", "review::0:0:0"), counts())
    }

    @Test fun fullScanRefusesAMissingSelectionEvenForAnIgnoredEntry() = withMetadata { meta ->
        execSQL("CREATE TEMP TRIGGER skip_selection BEFORE INSERT ON library_projection_selection " +
            "WHEN NEW.gameId='two' BEGIN SELECT RAISE(IGNORE); END")
        assertSelectionRefused(meta)
    }

    @Test fun fullScanRefusesChangedAvailabilityEvenWhenTheCountsMatch() = withMetadata { meta ->
        execSQL("CREATE TEMP TRIGGER change_selection AFTER INSERT ON library_projection_selection " +
            "BEGIN UPDATE library_projection_selection SET unavailable=1 WHERE buildId=NEW.buildId; END")
        assertSelectionRefused(meta)
    }

    private suspend fun PooledConnection.assertSelectionRefused(meta: StoreMeta) {
        val failure = try {
            publish(meta, 1, copy = false, gaps = true)
            null
        } catch (refused: IllegalStateException) {
            refused.message
        }
        assertEquals("Full scan selection does not match its projection", failure)
        usePrepared("SELECT 1 FROM library_projection_head") { assertFalse(it.step()) }
        usePrepared("SELECT 1 FROM library_browse_head") { assertFalse(it.step()) }
    }

    private suspend fun PooledConnection.counts(): List<String> = usePrepared(
        "SELECT c.scopeKind||':'||c.scopeId||':'||c.entryCount||':'||c.unavailableCount||':'||c.unclassifiedCount " +
            "FROM library_projection_count c JOIN library_projection_head h ON h.buildId=c.buildId " +
            "ORDER BY c.scopeKind,c.scopeId"
    ) { st -> buildList { while (st.step()) add(st.getText(0)) } }

    private data class Row(
        val origin: String, val generation: String, val modified: Long, val title: String,
        val normalized: String, val sortKey: String, val classification: String, val unavailable: Long,
    )

    private suspend fun PooledConnection.publish(
        meta: StoreMeta, visible: Long, copy: Boolean, gaps: Boolean,
        locale: String = "en-US", unavailable: Boolean = false, targeted: Boolean = false, fullScan: Boolean = true,
    ): List<Row> {
        val prior = usePrepared("SELECT rootId,generationId FROM scan_publication_receipt") {
            buildMap { while (it.step()) put(it.getText(0), it.getText(1)) }
        }
        // Observe the production SQL order, forwarding every statement and result unmodified.
        val statements = mutableListOf<String>()
        val writer = object : PooledConnection {
            override suspend fun <R> usePrepared(sql: String, block: (SQLiteStatement) -> R): R {
                statements.add(sql)
                return this@publish.usePrepared(sql, block)
            }
        }
        val walk = PartitionRootWalkOutcome.Complete(root, null, emptyList(), emptySet(), emptySet(), 0, targeted)
        val completed = if (unavailable) emptyList() else listOf(RootPublishInput(walk, emptyList()))
        val outcome = PartitionedLibraryCommitter.commitAndPublish(
            writer, meta, UUID.randomUUID().toString(), listOf(root), prior, completed,
            if (unavailable) setOf(root.rootId) else emptySet(), LibraryBrowseTitles(locale),
            fullScan = fullScan,
        )
        val reads = statements.filter { "e.disposition NOT IN ('suppressed', 'ignored')" in it }
        assertEquals(2 + listOf(copy, gaps).count { it }, reads.size)
        reads.forEach { sql ->
            assertEquals(!fullScan || targeted || unavailable, "FROM library_projection_selection s " in sql)
        }
        // Only an incomplete scan needs the join to earlier origins for the separate review count.
        val review = statements.single { "e.disposition IN ('visible','review')" in it }
        assertEquals(unavailable, "FROM library_projection_selection s " in review)
        val copied = statements.indexOfFirst { "JOIN library_browse_entry prev" in it }
        assertEquals(copy, copied >= 0)
        if (copy) assertEquals("SELECT changes()", statements[copied + 1])
        assertEquals(gaps, statements.any { "LEFT JOIN library_browse_entry existing" in it })
        assertEquals(visible, outcome.published.gameCount)
        assertEquals(if (unavailable) visible else 0L, outcome.published.unavailableCount)
        assertFalse(outcome.needsProviderUnifiedRebuild)
        val result = usePrepared(
            "SELECT e.originBuildId,e.sourceGenerationId,o.lastModifiedMillis,e.displayTitle," +
                "e.normalizedTitle,hex(e.sortKey),e.classification,e.unavailable " +
                "FROM library_browse_head h JOIN library_browse_entry e ON e.browseId=h.browseId " +
                "JOIN scan_observation o ON o.generationId=e.sourceGenerationId AND o.documentId=e.sourceDocumentId " +
                "JOIN unified_library_head u ON u.scopeKind='unified_library' " +
                "JOIN unified_library_entry a ON a.indexId=u.indexId AND a.gameId=e.gameId " +
                "AND a.originBuildId=e.originBuildId AND a.sourceGenerationId=e.sourceGenerationId " +
                "AND a.sourceDocumentId=e.sourceDocumentId AND a.displayTitle=e.displayTitle " +
                "AND a.unavailable=e.unavailable AND a.sortKey=e.sortKey " +
                "WHERE h.scopeKind='local_library' AND e.titleOrigin='source-label' ORDER BY e.gameId"
        ) { st ->
            buildList {
                while (st.step()) add(Row(st.getText(0), st.getText(1), st.getLong(2), st.getText(3),
                    st.getText(4), st.getText(5), st.getText(6), st.getLong(7)))
            }
        }
        assertEquals(visible, result.size.toLong())
        return result
    }

    private class Rollback : RuntimeException()

    private fun withMetadata(test: suspend PooledConnection.(StoreMeta) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-browse-reuse-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            try {
                store.bulkScanTransaction<Unit> { meta ->
                    execSQL(
                        "INSERT INTO library_root(rootId,grantUri,availability,availabilityRevision,androidProfile," +
                            "providerAuthority,treeDocumentId) VALUES ('root','content://fixture/tree/tree'," +
                            "'available',1,'personal','fixture','tree')"
                    )
                    execSQL(
                        "INSERT INTO scan_platform_partition(rootId,partitionKey,folderDocumentId,folderDisplayName," +
                            "folderMtimeMillis,fileCount,fingerprint,descriptorCount,rulesVersion,status," +
                            "lastScannedMillis) VALUES ('root','__root__','tree','Root',1,2,'key',0,1,'ready',1)"
                    )
                    execSQL(
                        "INSERT INTO game_identity(gameId,kind,canonicalGameId,linkRevision,tombstoned) VALUES " +
                            "('one','local_library',NULL,1,0),('two','local_library',NULL,1,0)"
                    )
                    execSQL(
                        "INSERT INTO scan_partition_game(rootId,partitionKey,documentId,parentDocumentId,gameId," +
                            "displayName,sizeBytes,lastModifiedMillis,flags,classification,disposition,headerState) " +
                            "VALUES ('root','__root__','a','tree','one','INDIGO',1,111,0,'Unknown','visible','none')," +
                            "('root','__root__','b','tree','two','Blue',1,111,0,'Unknown','ignored','none')"
                    )
                    test(meta)
                    usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
                    throw Rollback()
                }
            } catch (_: Rollback) {
                store.assetTransaction {
                    usePrepared("SELECT COUNT(*) FROM library_browse_head") {
                        assertTrue(it.step())
                        assertEquals(0L, it.getLong(0))
                    }
                }
            }
        } finally {
            store.close()
            deleteTestDatabase(context, name)
        }
    }
}
