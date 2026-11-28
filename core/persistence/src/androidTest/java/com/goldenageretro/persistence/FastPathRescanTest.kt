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
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Rescan fast path (IMPLEMENTATION-BASELINE-32). On Doug's Odin a no-change rescan spent 33 of its 34 minutes rebuilding
 * an identical library. An unchanged library must be confirmed without rebuilding; any change must rebuild.
 */
@RunWith(AndroidJUnit4::class)
class FastPathRescanTest {
    private val single = RootScopeProofVerifier { _, _ -> error("single folder") }

    private fun cartridge(): ByteArray {
        val bytes = ByteArray(32 * 1024)
        "TEST".forEachIndexed { index, c -> bytes[0x134 + index] = c.code.toByte() }
        bytes[0x143] = 0xC0.toByte()
        bytes[0x14D] = GameBoyHeaderReader.headerChecksum(bytes).toByte()
        return bytes
    }

    private suspend fun scan(f: LibraryScanFixture) = f.controller(
        preparation = { LibraryPreparationCoordinator.forStore(f.store, single) },
        publication = { LibraryPublicationCoordinator.forStore(f.store) }, formatEvidence = true, fastPath = true).scanGames()

    private suspend fun library(f: LibraryScanFixture): LibraryScanStatus.Published {
        f.extraOrdinaryDocuments = 70
        f.flatFiles = (1..3).associate { "Game $it.gbc" to cartridge() }
        f.roots(1)
        val first = scan(f)
        assertTrue("first scan publishes: $first", first is LibraryScanStatus.Published)
        assertEquals("the basis is recorded with the publish", 1L, f.count("library_publication_basis"))
        return first as LibraryScanStatus.Published
    }

    @Test fun anUnchangedRescanIsUpToDateWithoutRebuilding() = runBlocking {
        withLibraryScanFixture { f ->
            val first = library(f)
            val builds = f.count("library_projection_build"); val preparations = f.count("library_preparation")
            val again = scan(f)
            assertEquals(LibraryScanStatus.UpToDate(first.gameCount, first.unavailableCount, first.reviewCount), again)
            assertEquals("nothing rebuilt", builds, f.count("library_projection_build"))
            assertEquals("nothing prepared", preparations, f.count("library_preparation"))
            assertEquals("still up to date", again, scan(f))
        }
    }

    private suspend fun assertRebuilds(f: LibraryScanFixture, change: String) {
        val builds = f.count("library_projection_build")
        val result = scan(f)
        assertTrue("$change must rebuild and publish: $result", result is LibraryScanStatus.Published)
        assertTrue("$change must create a new build", f.count("library_projection_build") > builds)
        // And once rebuilt, the next unchanged rescan is up to date again.
        assertTrue("$change: next rescan is up to date", scan(f) is LibraryScanStatus.UpToDate)
    }

    /** A real stored version2 basis must not acknowledge a version3 list as an unchanged scan (407). */
    @Test fun aRecordedVersionTwoIgnoreListRebuildsAfterTheMarkerCorrection() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val legacy = f.store.assetTransaction {
                // Independent encoding of the shipped version2 authority, preserving these exact user inputs.
                val sha = MessageDigest.getInstance("SHA-256")
                fun feed(value: String?) {
                    val bytes = (value ?: "\u0000null").toByteArray(Charsets.UTF_8)
                    sha.update(ByteBuffer.allocate(4).putInt(bytes.size).array()); sha.update(bytes)
                }
                feed("basis-2"); feed("registry-${PlatformRegistry.REGISTRY_VERSION}")
                feed("rules-${ClassificationRules.RULE_SET_VERSION}"); feed("projection-2")
                feed(PlatformTable.ENTRIES.toString()); feed("nongame-2")
                for (table in listOf("manual_mapping", "manual_mapping_revision", "mapping_dispute_ack",
                    "library_root", "library_root_include", "library_root_cover")) {
                    feed("table-$table")
                    val columns = usePrepared("PRAGMA table_info($table)") {
                        buildList { while (it.step()) add(it.getText(1)) }
                    }
                    val ordered = columns.joinToString(",") { "\"$it\"" }
                    usePrepared("SELECT $ordered FROM $table ORDER BY $ordered") { row ->
                        while (row.step()) {
                            feed("row")
                            for (index in columns.indices) feed(if (row.isNull(index)) null else row.getText(index))
                        }
                    }
                }
                sha.digest().joinToString("") { "%02x".format(it) }
            }
            f.store.assetTransaction {
                usePrepared("UPDATE library_publication_basis SET basisDigest=?") {
                    it.bindText(1, legacy); it.step()
                }
            }
            assertRebuilds(f, "the previous version2 non-game list")
        }
    }

    /**
     * INV-787: a basis recorded before a format reader was added rebuilds, so files that had no reader are read once.
     * Found 2026-11-04 on the Thor: the disc reader never reached Doug's unchanged library, since the fast path
     * answered before the evidence pass. The legacy digest is this one's encoding without the reader set.
     */
    @Test fun aBasisFromBeforeAReaderWasAddedRebuilds1119() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val legacy = f.store.assetTransaction {
                val sha = MessageDigest.getInstance("SHA-256")
                fun feed(value: String?) {
                    val bytes = (value ?: "\u0000null").toByteArray(Charsets.UTF_8)
                    sha.update(ByteBuffer.allocate(4).putInt(bytes.size).array()); sha.update(bytes)
                }
                feed("basis-${PublicationBasis.VERSION}"); feed("registry-${PlatformRegistry.REGISTRY_VERSION}")
                feed("rules-${ClassificationRules.RULE_SET_VERSION}"); feed("projection-2")
                feed(PlatformTable.ENTRIES.toString()); feed("nongame-${NonGameFiles.LIST_VERSION}")
                for (table in listOf("manual_mapping", "manual_mapping_revision", "mapping_dispute_ack",
                    "library_root", "library_root_include", "library_root_cover")) {
                    feed("table-$table")
                    val columns = usePrepared("PRAGMA table_info($table)") {
                        buildList { while (it.step()) add(it.getText(1)) }
                    }
                    val ordered = columns.joinToString(",") { "\"$it\"" }
                    usePrepared("SELECT $ordered FROM $table ORDER BY $ordered") { row ->
                        while (row.step()) {
                            feed("row")
                            for (index in columns.indices) feed(if (row.isNull(index)) null else row.getText(index))
                        }
                    }
                }
                sha.digest().joinToString("") { "%02x".format(it) }
            }
            f.store.assetTransaction {
                usePrepared("UPDATE library_publication_basis SET basisDigest=?") { it.bindText(1, legacy); it.step() }
            }
            assertRebuilds(f, "a basis from before the disc reader")
        }
    }

    @Test fun aNewFileRebuilds() = runBlocking {
        withLibraryScanFixture { f -> library(f); f.extraOrdinaryDocuments = 71; assertRebuilds(f, "a new file") }
    }

    @Test fun aResizedFileRebuilds() = runBlocking {
        withLibraryScanFixture { f -> library(f); f.flatFiles = f.flatFiles + ("Game 1.gbc" to cartridge().copyOf(64 * 1024)); assertRebuilds(f, "a resized file") }
    }

    @Test fun aRedatedFileRebuilds() = runBlocking {
        withLibraryScanFixture { f -> library(f); f.flatModified = 2L; assertRebuilds(f, "a re-dated file") }
    }

    @Test fun aRenamedFileRebuilds() = runBlocking {
        withLibraryScanFixture { f -> library(f); f.flatFiles = f.flatFiles.mapKeys { if (it.key == "Game 1.gbc") "Game One.gbc" else it.key }; assertRebuilds(f, "a renamed file") }
    }

    @Test fun anAddedFolderRebuilds() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            check(StoreLibraryFolderRoots(f.store).register(LibraryFolderCandidate("content://fixture/tree/root-1", "personal", "fixture", "root-1")) != null)
            assertRebuilds(f, "an added folder")
        }
    }

    @Test fun aManualSystemFixRebuilds() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            f.mapping(f.currentCandidates().first(), ManualMappingScope.ContentSet, "gameboy")
            assertRebuilds(f, "a manual system fix")
        }
    }

    @Test fun withoutARecordedBasisTheRescanRebuilds() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            // As after an app update from schema 48, or a publish whose inputs changed mid-scan.
            f.store.assetTransaction { execSQL("DELETE FROM library_publication_basis") }
            assertRebuilds(f, "a missing basis")
        }
    }

    @Test fun aChangedDisputeAnswerOrFolderAvailabilityRebuilds() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            // A user decision recorded outside any scan: the digest must see it.
            f.store.assetTransaction { execSQL("UPDATE library_root SET desiredPlatformId='gameboy'") }
            assertRebuilds(f, "a changed folder setting")
        }
    }

    /**
     * A reader update reaches an unchanged library (INV-171, baseline 47): header evidence stored by an older reader
     * version ends the fast path, the full path reads those files again at the shipped version, and the next rescan is
     * up to date again.
     */
    @Test fun headerEvidenceFromAnOlderReaderVersionRebuilds() = runBlocking {
        withLibraryScanFixture { f ->
            library(f)
            val current = "readerVersion='${GameBoyHeaderReader.READER_VERSION}'"
            val read = f.count("source_format_evidence", current)
            assertTrue("the library has header evidence", read > 0)
            f.store.assetTransaction { execSQL("UPDATE source_format_evidence SET readerVersion='0'") }
            assertRebuilds(f, "an older reader's evidence")
            assertEquals("every file read again at the shipped version", read, f.count("source_format_evidence", current))
        }
    }

    /**
     * Flip 2 defect D2 (baseline 46): a scan said "Review: 0" while Needs review listed 17 files needing a system.
     * The scan's review figure, and the fast path's, is what Needs review lists for the published library.
     */
    @Test fun theScanReviewFigureIsWhatNeedsReviewLists() = runBlocking {
        withLibraryScanFixture { f ->
            f.treeFiles = mapOf("root-0" to linkedMapOf(
                "Downloads/A.iso" to ByteArray(64), "Downloads/B.iso" to ByteArray(64), "Downloads/C.cso" to ByteArray(64),
                "gb/Mario.z64" to ByteArray(64), "n64/Kart.z64" to ByteArray(64), "Downloads/notes.txt" to "x".toByteArray(),
            ))
            f.roots(1)
            val first = scan(f)
            assertTrue("first scan publishes: $first", first is LibraryScanStatus.Published)
            val listed = (NeedsReviewService.forStore(f.store).load() as NeedsReviewService.Load.Ready).snapshot
            // Three files need a system and one sits in another system's folder; the text file is ignored.
            assertEquals(3, listed.unresolvedCount); assertEquals(1, listed.mismatchCount)
            val shown = (listed.unresolvedCount + listed.disputedCount + listed.mismatchCount).toLong()
            assertEquals(shown, (first as LibraryScanStatus.Published).reviewCount)
            assertEquals(LibraryScanStatus.UpToDate(first.gameCount, first.unavailableCount, shown), scan(f))
        }
    }

    /**
     * INV-805: a disc whose contents narrowed it without deciding (Sony's licence, no SYSTEM.CNF read: PlayStation or
     * PlayStation 2) is offered only those systems in Needs review; a file nothing narrowed keeps the extension's list.
     */
    @Test fun aNarrowedDiscIsOfferedOnlyTheSystemsThatStillFit1126() = runBlocking {
        withLibraryScanFixture { f ->
            val sony = ByteArray(10 * 2048).also { "Sony Computer Entertainment Inc.".toByteArray().copyInto(it, 4 * 2048 + 32) }
            f.treeFiles = mapOf("root-0" to linkedMapOf("Downloads/Sony.iso" to sony, "Downloads/Plain.iso" to ByteArray(64)))
            f.roots(1)
            assertTrue(scan(f) is LibraryScanStatus.Published)
            val listed = (NeedsReviewService.forStore(f.store).load() as NeedsReviewService.Load.Ready).snapshot
            val files = listed.unresolved.flatMap { it.files }
            assertEquals(listOf("playstation", "playstation-2"), files.single { it.name == "Sony.iso" }.fits.map { it.platformId })
            assertTrue("nothing narrowed the plain file", files.single { it.name == "Plain.iso" }.fits.isEmpty())
            assertEquals("both stay in one group, so Set all still covers the folder", 1, listed.unresolved.size)
        }
    }
}
