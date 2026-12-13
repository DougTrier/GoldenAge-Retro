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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Directory and ignored text-file metadata only, rolled back on one production writer. */
@RunWith(AndroidJUnit4::class)
class PartitionDirectoryObservationTest {
    private val root = PartitionRootSpec("root", Uri.parse("content://fixture/tree/tree"),
        "personal", "fixture", "tree", null, 1L)
    private val directory = "vnd.android.document/directory"

    @Test fun completeWalkDropsDeletedFoldersAndReusesAPathAsAFile() = withMetadata { meta ->
        val old = publish(meta, listOf(branch("a", listOf("deleted", "path")), branch("b")))
        val next = publish(meta, listOf(branch("a", listOf("empty"), "path")), removed = setOf("b"))
        assertNotEquals(old, next)
        assertNull(observation(next, "deleted"))
        assertNull(observation(next, "b"))
        assertEquals(directory, observation(next, "empty")?.mime)
        assertEquals(FileRow("a", "text/plain", "note.txt", 37, 222, 7), observation(next, "path"))
        assertEquals(directory, observation(old, "path")?.mime)
        assertEquals(directory, observation(old, "deleted")?.mime)
    }

    @Test fun targetedReplacementKeepsOtherPartitionsAndPriorGenerationIntact() = withMetadata { meta ->
        val old = publish(meta, listOf(branch("a", listOf("path")), branch("b", listOf("nested"))))
        val next = publish(meta, listOf(branch("a", file = "path")), unchanged = setOf("b"), targeted = true)
        assertEquals(FileRow("a", "text/plain", "note.txt", 37, 222, 7), observation(next, "path"))
        assertEquals(directory, observation(old, "path")?.mime)
        assertEquals(FileRow("b", directory, "nested", 0, 111, 5), observation(next, "nested"))
        assertEquals(observation(old, "b"), observation(next, "b"))
    }

    @Test fun incrementalWalkCannotReplaceAnUnvisitedDirectoryUnderAnotherParent() = withMetadata { meta ->
        val old = publish(meta, listOf(branch("a"), branch("b", listOf("path"))))
        val next = publish(meta, listOf(branch("a", file = "path")), unchanged = setOf("b"))
        assertEquals(FileRow("b", directory, "path", 0, 111, 5), observation(next, "path"))
        assertEquals(observation(old, "path"), observation(next, "path"))
    }

    @Test fun liveBindingWinsOverPreparationAndOnlyNewDocumentsConsumeCandidates() = withMetadata { meta ->
        val keys = sequenceOf("root" to "path", "root" to "next")
        val prepared = PartitionIdentityPreparation.prepare(keys) { false }
        val existing = branch("a", file = "path")
        publish(meta, listOf(existing))
        val prior = binding("path")
        publish(meta, listOf(existing, branch("b", file = "next"), branch("c", file = "miss")),
            identities = prepared)
        assertEquals(prior, binding("path"))
        assertNotNull(prepared.take("root", "path"))
        assertNull(prepared.take("root", "next"))
        binding("next")
        binding("miss")
        usePrepared("SELECT COUNT(*) FROM local_library_source_identity") {
            assertTrue(it.step())
            assertEquals(3L, it.getLong(0))
        }
    }

    @Test fun bindingChunksKeepTheEpochAndExactOriginAcrossBothBoundaries() = withMetadata { meta ->
        val base = branch("a", file = "sample")
        val sample = base.games.single()
        val ignored = (0..802).map { index ->
            sample.copy(file = sample.file.copy(documentId = "note/界$index", displayName = "note$index.txt"))
        }
        val dirty = base.copy(walked = base.walked.copy(files = ignored.map { it.file }), games = ignored)
        val epoch = maxOf(1L, ProjectionEvidenceEpoch.current(this) ?: 1L)
        publish(meta, listOf(dirty))
        usePrepared("SELECT COUNT(*), MIN(firstArrivalEpoch), MAX(firstArrivalEpoch) FROM game_library_arrival") {
            assertTrue(it.step())
            assertEquals(803L, it.getLong(0))
            assertEquals(epoch, it.getLong(1))
            assertEquals(epoch, it.getLong(2))
        }
        val checked = listOf(0, 1, 398, 399, 400, 401, 799, 800, 802)
        assertEquals(checked.size, checked.map { binding("note/界$it") }.distinct().size)
    }

    private suspend fun PooledConnection.binding(document: String): String = usePrepared(
        "SELECT s.gameId,s.origin,s.originDigest,s.bindingRevision,a.firstArrivalEpoch " +
            "FROM local_library_source_identity s JOIN game_library_arrival a ON a.gameId=s.gameId " +
            "JOIN scan_partition_game g ON g.gameId=s.gameId AND g.documentId=s.entryDocumentId " +
            "WHERE s.androidProfile='personal' AND s.providerAuthority='fixture' AND s.entryDocumentId=?"
    ) { st ->
        st.bindText(1, document)
        assertTrue(st.step())
        val id = st.getText(0)
        val expected = "warp-v1\nroot\n$document".toByteArray(Charsets.UTF_8)
        assertArrayEquals(expected, st.getBlob(1))
        assertEquals(PartitionedBrowseSqlPublisher.sha256Hex(expected), st.getText(2))
        assertEquals(1L, st.getLong(3))
        assertTrue(st.getLong(4) > 0L)
        assertFalse(st.step())
        id
    }

    private fun branch(key: String, children: List<String> = emptyList(), file: String? = null): ClassifiedPartition {
        val directories = listOf(PartitionObservedDir(key, "tree", key, 101, 3)) +
            children.map { PartitionObservedDir(it, key, it, 111, 5) }
        val files = listOfNotNull(file?.let {
            PartitionObservedFile(it, key, "note.txt", "text/plain", 37, 222, 7, listOf(key))
        })
        val walked = WalkedPartition("root", key, key, key, null, 101, files, directories, "digest", 0)
        val ignored = files.map {
            ClassifiedPartitionFile(it, null, "Unknown", "ignored", "NonGameFile", null, null,
                null, "none", null, null)
        }
        return ClassifiedPartition(walked, ignored, emptyList(), 0)
    }

    private suspend fun PooledConnection.publish(
        meta: StoreMeta,
        dirty: List<ClassifiedPartition>,
        unchanged: Set<String> = emptySet(),
        removed: Set<String> = emptySet(),
        targeted: Boolean = false,
        identities: PartitionIdentityPreparation? = null,
    ): String {
        val prior = usePrepared("SELECT rootId,generationId FROM scan_publication_receipt") { st ->
            buildMap { while (st.step()) put(st.getText(0), st.getText(1)) }
        }
        val walked = PartitionRootWalkOutcome.Complete(root, null, dirty.map { it.walked },
            unchanged, removed, 0, targeted)
        val result = PartitionedLibraryCommitter.commitAndPublish(
            this, meta, UUID.randomUUID().toString(), listOf(root), prior,
            listOf(RootPublishInput(walked, dirty)), emptySet(), LibraryBrowseTitles("en-US"),
            identities = identities,
        )
        assertEquals(0L, result.published.gameCount)
        return usePrepared("SELECT generationId FROM scan_publication_receipt WHERE rootId='root'") {
            check(it.step())
            it.getText(0)
        }
    }

    private data class FileRow(val parent: String, val mime: String, val name: String,
        val bytes: Long, val modified: Long, val flags: Long)

    private suspend fun PooledConnection.observation(generation: String, document: String): FileRow? =
        usePrepared("SELECT parentDocumentId,mimeType,displayName,sizeBytes,lastModifiedMillis,flags " +
            "FROM scan_observation WHERE generationId=? AND documentId=?") {
            it.bindText(1, generation)
            it.bindText(2, document)
            if (!it.step()) null else FileRow(it.getText(0), it.getText(1), it.getText(2),
                it.getLong(3), it.getLong(4), it.getLong(5))
        }

    private class Rollback : RuntimeException()

    private fun withMetadata(test: suspend PooledConnection.(StoreMeta) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-partition-dirs-${UUID.randomUUID()}.db"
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
                    usePrepared("PRAGMA foreign_key_check") { assertFalse(it.step()) }
                    throw Rollback()
                }
            } catch (_: Rollback) {
                store.assetTransaction {
                    usePrepared("SELECT COUNT(*) FROM scan_observation") {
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
