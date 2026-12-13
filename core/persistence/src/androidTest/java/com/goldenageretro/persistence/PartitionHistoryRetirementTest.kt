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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** One metadata entry published through the production committer. All changes roll back on a disposable writer. */
@RunWith(AndroidJUnit4::class)
class PartitionHistoryRetirementTest {
    private val limit = PartitionHistoryRetirement.MAX_OUTPUT_ROWS
    private val root = PartitionRootSpec("root", Uri.parse("content://fixture/tree/tree"),
        "personal", "fixture", "tree", null, 1L)

    @Test fun requiresRunningOwnerAndSupersededPublicationWithoutCandidates() = withMetadata { meta ->
        val old = publish(meta)
        val second = claim()
        assertStopped(second)
        publish(meta, action = second)
        val owner = UUID.randomUUID().toString()
        assertStopped(owner)
        claim(owner)
        assertStopped(second)
        for ((table, phase) in listOf(
            "library_projection_build" to "counts",
            "library_browse_build" to "building",
            "unified_library_build" to "building",
        )) {
            execSQL("SAVEPOINT candidate")
            execSQL("UPDATE $table SET phase='$phase',activeSlot=1 WHERE rowid=(SELECT MIN(rowid) FROM $table)")
            assertStopped(owner)
            execSQL("ROLLBACK TO candidate")
            execSQL("RELEASE candidate")
        }
        assertCopies(old, 1)
        assertTrue(PartitionHistoryRetirement.step(this, owner) in 1..limit)
    }

    @Test fun missingOrDisconnectedHeadsProtectClearAndUndoHistory() = withMetadata { meta ->
        val old = publish(meta)
        val current = publish(meta)
        val owner = claim()
        for (sql in listOf(
            "DELETE FROM library_projection_head",
            "DELETE FROM library_browse_head",
            "DELETE FROM unified_library_head",
            "UPDATE library_browse_head SET browseId='${old.browse}'",
            "UPDATE unified_library_head SET indexId='${old.index}'",
            "UPDATE library_projection_build SET projectionVersion=1 WHERE buildId='${old.build}'",
            "INSERT INTO library_clear(clearId,projectionBuildId,projectionRevision,browseId,browseRevision," +
                "actionWatermark,forgot,undone) SELECT '${UUID.randomUUID()}','${old.build}',1," +
                "'${old.browse}',1,MAX(rowid),0,0 FROM scan_action",
        )) {
            execSQL("SAVEPOINT missing")
            execSQL(sql)
            assertStopped(owner)
            execSQL("ROLLBACK TO missing")
            execSQL("RELEASE missing")
        }
        assertEquals(current, live())
        assertCopies(old, 1)
        assertTrue(PartitionHistoryRetirement.step(this, owner) in 1..limit)
    }

    @Test fun interruptedRetirementResumesUnderNewOwnerWithoutChangingCurrentBinding() = withMetadata { meta ->
        val old = publish(meta)
        // Cross the batch limit with empty aggregate scopes, without creating a library of files.
        execSQL(
            "WITH RECURSIVE scopes(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM scopes WHERE n<=$limit) " +
                "INSERT INTO library_projection_count(buildId,scopeKind,scopeId,entryCount,unavailableCount," +
                "unclassifiedCount,reviewObservationCount) SELECT '${old.build}','platform','key-'||n,0,0,0,0 " +
                "FROM scopes"
        )
        val current = publish(meta)
        assertNotEquals(old.build, current.build)
        assertNotEquals(old.generation, current.generation)
        assertEquals(old.binding, current.binding)
        assertCopies(old, 1)
        val owner = claim()
        val first = PartitionHistoryRetirement.step(this, owner)
        assertEquals(limit, first)
        assertEquals(current, live())
        assertFalse(availableToScanRetirement(old.generation))
        checkForeignKeys()
        execSQL("SAVEPOINT interrupted")
        val interrupted = PartitionHistoryRetirement.step(this, owner)
        assertTrue(interrupted in 1..limit)
        execSQL("ROLLBACK TO interrupted")
        execSQL("RELEASE interrupted")
        execSQL("UPDATE scan_action SET phase='abandoned',activeSlot=NULL,actionRevision=actionRevision+1 " +
            "WHERE activeSlot=1")
        val replacement = claim()
        assertStopped(owner)
        assertEquals(interrupted, drain(replacement))
        assertCopies(old, 0)
        assertEquals(0L, count("library_projection_count", "buildId", old.build))
        assertEquals(0L, count("library_browse_choice_count", "browseId", old.browse))
        assertCopies(current, 1)
        assertEquals(current, live())
        assertEquals(2L, count("library_projection_build"))
        assertEquals(2L, count("library_browse_build"))
        assertEquals(2L, count("unified_library_build"))
        assertEquals(2L, count("scan_generation"))
        assertEquals(1L, count("local_library_source_identity"))
        assertTrue(availableToScanRetirement(old.generation))
        assertFalse(availableToScanRetirement(current.generation))
        assertStopped(replacement)
    }

    @Test fun retainedSelectionKeepsItsOriginalEntryInputAndReceipt() = withMetadata { meta ->
        val old = publish(meta)
        val current = publish(meta, unavailable = true)
        assertNotEquals(old.build, current.build)
        assertEquals(old.build, current.origin)
        assertEquals(old.generation, current.generation)
        assertEquals("retained", current.mode)
        assertEquals(old.binding, current.binding)
        val owner = claim()
        assertStopped(owner)
        assertEquals(current, live())
        assertCopies(old, 1)
        assertFalse(availableToScanRetirement(old.generation))
        val recovered = publish(meta, action = owner)
        val next = claim()
        assertTrue(drain(next) > 0)
        assertCopies(old, 0)
        assertCopies(current, 0)
        assertCopies(recovered, 1)
        assertEquals(recovered, live())
        assertTrue(availableToScanRetirement(old.generation))
        assertStopped(next)
    }

    private suspend fun PooledConnection.availableToScanRetirement(generation: String): Boolean =
        usePrepared("SELECT 1 FROM scan_generation g WHERE g.generationId=? AND ${ScanRetirement.UNUSED}") {
            it.bindText(1, generation)
            it.step()
        }

    private suspend fun PooledConnection.assertStopped(owner: String) {
        val before = LibraryProjectionQueries.totalChanges(this)
        assertEquals(0, PartitionHistoryRetirement.step(this, owner))
        assertEquals(before, LibraryProjectionQueries.totalChanges(this))
    }

    private suspend fun PooledConnection.drain(owner: String): Int {
        var total = 0
        repeat(16) {
            val retired = PartitionHistoryRetirement.step(this, owner)
            if (retired == 0) return total
            assertTrue(retired in 1..limit)
            checkForeignKeys()
            total += retired
        }
        error("Retirement did not converge")
    }

    private suspend fun PooledConnection.assertCopies(heads: Heads, expected: Long) {
        assertEquals(expected, count("unified_library_entry", "indexId", heads.index))
        assertEquals(expected, count("library_browse_entry", "browseId", heads.browse))
        for (table in listOf("selection", "entry", "input", "root")) {
            assertEquals(table, expected, count("library_projection_$table", "buildId", heads.build))
        }
    }

    private suspend fun PooledConnection.count(table: String, key: String? = null, value: String? = null): Long =
        usePrepared("SELECT COUNT(*) FROM $table" + if (key == null) "" else " WHERE $key=?") {
            if (value != null) it.bindText(1, value)
            check(it.step())
            it.getLong(0)
        }

    private data class Heads(val build: String, val browse: String, val index: String, val origin: String,
        val generation: String, val mode: String, val binding: String)

    private suspend fun PooledConnection.live(): Heads = usePrepared(
        "SELECT h.buildId,b.browseId,u.indexId,s.originBuildId,r.generationId,s.mode," +
            "d.gameId || ':' || d.originDigest || ':' || d.bindingRevision || ':' || a.firstArrivalEpoch " +
            "FROM library_projection_head h JOIN library_projection_selection s ON s.buildId=h.buildId " +
            "JOIN library_projection_entry e ON e.buildId=s.originBuildId AND e.gameId=s.gameId " +
            "JOIN library_projection_input i ON i.buildId=e.buildId AND i.rootId=e.rootId AND i.gameId=e.gameId " +
            "JOIN scan_publication_receipt r ON r.generationId=e.generationId AND r.rootId=e.rootId " +
            "JOIN library_browse_head b JOIN library_browse_entry be ON be.browseId=b.browseId " +
            "AND be.gameId=e.gameId AND be.originBuildId=e.buildId AND be.sourceGenerationId=r.generationId " +
            "JOIN unified_library_head u JOIN unified_library_entry ue ON ue.indexId=u.indexId " +
            "AND ue.gameId=e.gameId AND ue.originBuildId=e.buildId AND ue.sourceGenerationId=r.generationId " +
            "JOIN local_library_source_identity d ON d.gameId=e.gameId AND d.entryDocumentId=e.documentId " +
            "JOIN game_library_arrival a ON a.gameId=e.gameId"
    ) {
        check(it.step())
        val heads = Heads(it.getText(0), it.getText(1), it.getText(2), it.getText(3),
            it.getText(4), it.getText(5), it.getText(6))
        assertFalse(it.step())
        heads
    }

    private suspend fun PooledConnection.claim(id: String = UUID.randomUUID().toString()): String {
        usePrepared(
            "INSERT INTO scan_action(actionId,registryRevision,phase,afterRootId,actionRevision,activeSlot) " +
                "VALUES (?,COALESCE((SELECT revision FROM library_root_registry WHERE id=1),0),'running',NULL,1,1)"
        ) {
            it.bindText(1, id)
            it.step()
        }
        return id
    }

    private suspend fun PooledConnection.publish(
        meta: StoreMeta,
        action: String? = null,
        unavailable: Boolean = false,
    ): Heads {
        val prior = usePrepared("SELECT rootId,generationId FROM scan_publication_receipt") { st ->
            buildMap { while (st.step()) put(st.getText(0), st.getText(1)) }
        }
        val file = PartitionObservedFile("doc", "folder", "Label", null, 10, 20, 0, listOf("folder"))
        val entry = ClassifiedPartitionFile(file, null, "Unknown", "visible", null, null, null,
            null, "Deferred", null, null)
        val partition = WalkedPartition(root.rootId, "folder", "folder", "Folder", null, 10,
            listOf(file), emptyList(), "digest", 0)
        val walked = PartitionRootWalkOutcome.Complete(root, null, listOf(partition),
            emptySet(), emptySet(), 0, false)
        val input = RootPublishInput(walked, listOf(ClassifiedPartition(partition, listOf(entry), emptyList(), 0)))
        val result = PartitionedLibraryCommitter.commitAndPublish(
            this, meta, action ?: claim(), listOf(root), prior,
            if (unavailable) emptyList() else listOf(input),
            if (unavailable) setOf(root.rootId) else emptySet(), LibraryBrowseTitles("en-US"),
        )
        assertEquals(1L, result.published.gameCount)
        return live()
    }

    private suspend fun PooledConnection.checkForeignKeys() {
        usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
    }

    private class Rollback : RuntimeException()

    private fun withMetadata(test: suspend PooledConnection.(StoreMeta) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-partition-history-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            try {
                store.bulkScanTransaction<Unit> { meta ->
                    execSQL(
                        "INSERT INTO library_root(rootId,grantUri,availability,availabilityRevision,androidProfile," +
                            "providerAuthority,treeDocumentId) VALUES ('root','content://fixture/tree/tree'," +
                            "'available',1,'personal','fixture','tree')"
                    )
                    test(meta)
                    checkForeignKeys()
                    throw Rollback()
                }
            } catch (_: Rollback) {
                store.assetTransaction {
                    usePrepared("SELECT 1 FROM scan_generation LIMIT 1") { assertFalse(it.step()) }
                }
            }
        } finally {
            store.close()
            deleteTestDatabase(context, name)
        }
    }
}
