/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Incremental publication (IMPLEMENTATION-BASELINE-48, slice A). A rescan copies entries a small change did not touch
 * from the previous build. Every case compares the reuse build row for row with a Start fresh build of the same
 * library, which derives everything, and each reuse condition has a case where reuse would publish the wrong row. The
 * fixture's folder always holds a playlist and its disc besides the cartridges; those are derived every time.
 */
@RunWith(AndroidJUnit4::class)
class IncrementalPublicationTest {
    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }

    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    private suspend fun scan(f: LibraryScanFixture, fresh: Boolean = false) = f.controller(
        preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
        publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true, fastPath = true).scanGames(fresh)

    private fun reused() = ScanTrace.counters["e.reused"]?.get() ?: 0L

    /** The published build's entries, evidence stamps and counts, without the build and generation that differ by construction. */
    private suspend fun published(f: LibraryScanFixture): List<String> = f.store.assetTransaction {
        suspend fun rows(sql: String) = usePrepared(sql) {
            buildList { while (it.step()) add((0 until it.getColumnCount()).joinToString("|") { i -> if (it.isNull(i)) "-" else it.getText(i) }) }
        }
        val head = "(SELECT buildId FROM library_projection_head WHERE sourceKind='local_library')"
        // A playlist's candidate is issued again by a Start fresh reconciliation, so only its presence is compared.
        rows("SELECT 'entry',gameId,rootId,documentId,candidateGameId IS NOT NULL,disposition,classification,platformId,mappingId,mappingRevision," +
            "unavailable,reason FROM library_projection_entry WHERE buildId=$head ORDER BY gameId") +
            rows("SELECT 'stamp',gameId,stamp FROM library_projection_entry_evidence WHERE buildId=$head ORDER BY gameId") +
            rows("SELECT 'count',scopeKind,scopeId,entryCount,unavailableCount,unclassifiedCount,reviewObservationCount " +
                "FROM library_projection_count WHERE buildId=$head ORDER BY scopeKind,scopeId")
    }

    private suspend fun classification(f: LibraryScanFixture, name: String): String = f.store.assetTransaction {
        usePrepared("SELECT e.classification FROM library_projection_entry e JOIN library_projection_head h ON h.buildId=e.buildId " +
            "JOIN scan_observation o ON o.generationId=e.generationId AND o.documentId=e.documentId WHERE o.displayName=?") {
            it.bindText(1, name); check(it.step()) { "no entry for $name" }; it.getText(0)
        }
    }

    /**
     * Rescans after [change], then checks the result against a Start fresh build; returns how many entries were reused.
     * [compareFresh] is false only where Start fresh would legitimately differ: it reads every header again.
     */
    private suspend fun rescan(f: LibraryScanFixture, compareFresh: Boolean = true, change: suspend () -> Unit): Long {
        change()
        ScanTrace.counters.clear()
        val result = scan(f)
        assertTrue("the rescan publishes: $result", result is LibraryScanStatus.Published)
        val count = reused()
        if (!compareFresh) return count
        val incremental = published(f)
        val fresh = scan(f, fresh = true)
        assertTrue("Start fresh publishes: $fresh", fresh is LibraryScanStatus.Published)
        assertEquals("reuse publishes exactly what a full derivation does", published(f), incremental)
        return count
    }

    @Test fun anAddedFileReusesEveryUnchangedEntry() = runBlocking {
        withLibraryScanFixture { f ->
            val bytes = cartridge()
            f.flatFiles = (0 until 12).associate { "Game $it.gbc" to bytes }
            f.roots(1)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            val count = rescan(f) { f.flatFiles = f.flatFiles + ("New.gbc" to bytes) }
            assertEquals("the 12 unchanged entries are copied", 12L, count)
        }
    }

    @Test fun aRenamedFolderIsDerivedAgain() = runBlocking {
        withLibraryScanFixture { f ->
            // The folder keeps its document and only its name changes: the folder rule must see the new name.
            f.folderDepth = 1
            f.folderNames = listOf("gb")
            f.flatFiles = mapOf("Kart.z64" to ByteArray(64))
            f.roots(1)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            assertEquals("FolderMismatch", classification(f, "Kart.z64"))
            val count = rescan(f) { f.folderNames = listOf("n64"); f.flatFiles = f.flatFiles + ("Other.z64" to ByteArray(64)) }
            assertEquals("SingleSystemExtension", classification(f, "Kart.z64"))
            assertEquals("nothing under a renamed folder is copied", 0L, count)
        }
    }

    @Test fun evidenceThatAppearsWithAnIdenticalListingIsDerivedAgain() = runBlocking {
        withLibraryScanFixture { f ->
            val bytes = cartridge()
            f.flatFiles = mapOf("A.gbc" to bytes, "B.gbc" to bytes)
            f.flatOpenFails = setOf("A.gbc")
            f.roots(1)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            val before = classification(f, "A.gbc")
            val count = rescan(f) { f.flatOpenFails = emptySet(); f.flatFiles = f.flatFiles + ("C.gbc" to bytes) }
            assertEquals("ValidatedReader", classification(f, "A.gbc"))
            assertTrue("the header read changed the entry: $before", before != "ValidatedReader")
            assertEquals("only the file whose evidence did not change is copied", 1L, count)
        }
    }

    @Test fun anIdenticalListingRetriesIncompleteEvidenceBeforeReportingUpToDate() = runBlocking {
        withLibraryScanFixture { f ->
            f.flatFiles = mapOf("A.gbc" to cartridge(), "B.gbc" to cartridge())
            f.flatOpenFails = setOf("A.gbc")
            f.roots(1)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            assertEquals("SingleSystemExtension", classification(f, "A.gbc"))
            assertEquals("ValidatedReader", classification(f, "B.gbc"))

            // Only the provider's ability to open A changes. Its listing and metadata stay identical.
            f.flatOpenFails = emptySet()
            val beforeRetry = f.flatOpens.get()
            val retry = scan(f)
            assertTrue("the refresh must publish newly verified evidence: $retry", retry is LibraryScanStatus.Published)
            assertEquals("retry only the incomplete read", beforeRetry + 1, f.flatOpens.get())
            assertEquals("ValidatedReader", classification(f, "A.gbc"))
            val recovered = published(f)

            val beforeUnchanged = f.flatOpens.get()
            assertTrue("a complete unchanged library can use the fast path", scan(f) is LibraryScanStatus.UpToDate)
            assertEquals("complete evidence is reused", beforeUnchanged, f.flatOpens.get())
            assertTrue(scan(f, fresh = true) is LibraryScanStatus.Published)
            assertEquals("refresh and Start fresh agree on identities, classifications and evidence", recovered, published(f))
        }
    }

    @Test fun terminalChdMapEofDoesNotInvalidateEveryUnchangedRefresh() = runBlocking {
        withLibraryScanFixture { f ->
            val image = ChdTestImage.image(true, "PC Engine CD-ROM SYSTEM")
            f.flatFiles = mapOf("Short.chd" to image.bytes)
            // The provider opens the correct header but its stream ends before the map; metadata is stable.
            f.prefixDocuments = mapOf("root-0-flat-Short.chd" to image.prefix())
            f.roots(1)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            assertEquals("NeedsPlatform", classification(f, "Short.chd"))
            val original = published(f)
            val opens = f.flatOpens.get()
            assertTrue("structurally incomplete CHD does not force a new build", scan(f) is LibraryScanStatus.UpToDate)
            assertEquals("no additional format opens", opens, f.flatOpens.get())
            assertEquals(original, published(f))
        }
    }

    @Test fun anIdenticalCueListingRetriesAnUnavailableDataTrack() = runBlocking {
        withLibraryScanFixture { f ->
            val sheet = "FILE \"game.bin\" BINARY\n TRACK 01 MODE1/2352\n INDEX 01 00:00:00\n".toByteArray()
            val track = ByteArray(4096).also {
                for (index in 1..10) it[index] = 0xFF.toByte()
                "SEGA SEGASATURN ".toByteArray().copyInto(it, 16)
            }
            f.folderDepth = 1
            f.folderNames = listOf("Downloads")
            f.entryDisplayName = "game.cue"
            f.data = sheet
            f.prefixDocuments = mapOf("root-0-entry" to sheet, "root-0-bin" to track)
            f.flatOpenFails = setOf("root-0-bin")
            f.roots(1)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            assertEquals("NeedsPlatform", classification(f, "game.cue"))

            f.flatOpenFails = emptySet()
            val retry = scan(f)
            assertTrue("the unchanged listing retries its data track: $retry", retry is LibraryScanStatus.Published)
            assertEquals("ValidatedReader", classification(f, "game.cue"))
            val restored = published(f)
            assertTrue(scan(f) is LibraryScanStatus.UpToDate)
            assertTrue(scan(f, fresh = true) is LibraryScanStatus.Published)
            assertEquals("the retry and Start fresh publish the same rows", restored, published(f))
        }
    }

    @Test fun changedEvidenceWithAnIdenticalListingIsDerivedAgain() = runBlocking {
        withLibraryScanFixture { f ->
            val bytes = cartridge()
            f.flatFiles = mapOf("A.gbc" to bytes, "B.gbc" to bytes)
            f.roots(1)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            assertEquals("ValidatedReader", classification(f, "A.gbc"))
            val count = rescan(f, compareFresh = false) {
                // Evidence that is still current for the file but now says something else: the stored row decides. Start
                // fresh would read the header again and restore it, so the check is that A was derived from what is stored.
                f.store.assetTransaction {
                    execSQL("UPDATE source_format_evidence SET status='InvalidStructure',platformIds='',evidenceRevision=evidenceRevision+1 " +
                        "WHERE documentId=(SELECT documentId FROM scan_observation WHERE displayName='A.gbc' LIMIT 1)")
                }
                f.flatFiles = f.flatFiles + ("C.gbc" to bytes)
            }
            assertEquals("A follows its stored evidence", "NeedsPlatform", classification(f, "A.gbc"))
            assertEquals("only B is copied", 1L, count)
        }
    }

    @Test fun aChangedUserDecisionReusesNothing() = runBlocking {
        withLibraryScanFixture { f ->
            val bytes = cartridge()
            f.flatFiles = (0 until 3).associate { "Game $it.gbc" to bytes }
            f.roots(1)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            val count = rescan(f) {
                f.store.assetTransaction { execSQL("UPDATE library_root SET desiredPlatformId='gameboy'") }
                f.flatFiles = f.flatFiles + ("New.gbc" to bytes)
            }
            assertEquals("a changed basis copies nothing", 0L, count)
        }
    }

    @Test fun aChangedFolderLabelIsDerivedAgain() = runBlocking {
        withLibraryScanFixture { f ->
            // The picked folder's own name is the outermost folder for the folder rule (baseline 21).
            f.rootNames = mapOf("root-0" to "gb")
            f.flatFiles = mapOf("Kart.z64" to ByteArray(64))
            f.roots(1)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            assertEquals("FolderMismatch", classification(f, "Kart.z64"))
            val count = rescan(f) { f.rootNames = mapOf("root-0" to "n64"); f.flatFiles = f.flatFiles + ("Other.z64" to ByteArray(64)) }
            assertEquals("SingleSystemExtension", classification(f, "Kart.z64"))
            assertEquals(0L, count)
        }
    }

    @Test fun discSetsAndPlaylistsAreAlwaysDerived() = runBlocking {
        withLibraryScanFixture { f ->
            val bytes = cartridge()
            f.flatFiles = mapOf("A.gbc" to bytes, "B.gbc" to bytes)
            f.roots(1)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            val count = rescan(f) { f.flatFiles = f.flatFiles + ("C.gbc" to bytes) }
            assertEquals("the two cartridges are copied; the playlist and its disc are derived", 2L, count)
        }
    }
}
