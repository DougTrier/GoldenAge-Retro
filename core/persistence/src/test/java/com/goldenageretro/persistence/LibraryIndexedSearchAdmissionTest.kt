/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for TASK-017 (U-019 / DSH-AUDIT-N1):
 * LibraryIndexedSearch.admission() uses read-only WAL snapshot (librarySearchRead) rather than
 * SQLite's IMMEDIATE writer lock (assetTransaction), and sameAdmission() fails closed on any change.
 */
class LibraryIndexedSearchAdmissionTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }
        .firstOrNull { File(it, "settings.gradle.kts").exists() }

    @Test fun largeSearchUsesPagedSnapshotsWithoutExpandingTheIndexOrUnboundedAllocation() {
        assertEquals(50_000, LibrarySearchIndex.MAX_ENTRIES)
        for (size in listOf(1L, 50_000L)) {
            assertEquals(LibraryIndexedSearch.Route.INDEX, LibraryIndexedSearch.route(size))
        }
        for (size in listOf(50_001L, 100_000L)) {
            assertEquals(LibraryIndexedSearch.Route.PAGED_SNAPSHOT, LibraryIndexedSearch.route(size))
        }
        for (size in listOf(-1L, 0L, 100_001L, Long.MAX_VALUE)) {
            assertEquals(LibraryIndexedSearch.Route.STRICT, LibraryIndexedSearch.route(size))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun cacheLimitCanOnlyBeLowered() {
        LibraryIndexedSearch.route(50_001L, cacheLimit = 50_001)
    }

    @Test fun admissionRunsOnReadOnlyWalSnapshotNotWriterTransaction() {
        val repoRoot = checkNotNull(root) { "repository root not found" }
        val source = File(repoRoot, "core/persistence/src/main/java/com/goldenageretro/persistence/LibraryIndexedSearch.kt")
            .readText()
        val admissionBody = source.substringAfter("private suspend fun admission(")
            .substringBefore("private val genreTables")
        assertTrue("admission must use store.librarySearchRead", "store.librarySearchRead {" in admissionBody)
        assertFalse("admission must not hold IMMEDIATE writer lock via assetTransaction",
            "assetTransaction" in admissionBody)
        assertTrue("admission must propagate live() WAL/cancellation guard to searchIndexTotals",
            "searchIndexTotals(this, pin, live)" in admissionBody)
        assertTrue("admission must propagate live() WAL/cancellation guard to genreWitness",
            "genreWitness(digest, live)" in admissionBody)

        val sourceGenre = File(repoRoot, "core/persistence/src/main/java/com/goldenageretro/persistence/SourceGenreRows.kt")
            .readText()
        val stateAtBody = sourceGenre.substringAfter("private suspend fun stateAt(").substringBefore("private fun compatible(")
        assertTrue("observedState must use read-only ProviderTransactions.observedRead",
            "ProviderTransactions.observedRead(" in stateAtBody)
        val providerTx = File(repoRoot, "core/persistence/src/main/java/com/goldenageretro/persistence/ProviderTransactions.kt")
            .readText()
        assertTrue("observedMetadata must pass initializeIfAbsent = false",
            "metadata(db, initializeIfAbsent = false)" in providerTx)
    }

    @Test fun sameAdmissionRejectsKeyOrStampMismatchAndNullAfter() {
        val indexId = UUID(1, 1).toString()
        val generation = UUID(9, 9).toString()
        val build = UnifiedLibraryBuildRow(
            indexId = indexId,
            ownerGeneration = generation,
            sourceEpoch = 1L,
            sourceStoreRevision = 2L,
            sourceBrowseId = UUID(2, 2).toString(),
            sourceBrowseHeadRevision = 1L,
            sourceBrowseClock = 1L,
            sourceMembershipRevision = 1L,
            localeTag = "en-US",
            sortVersion = "v1",
            normalizerVersion = 1L,
            phase = "PUBLISHED",
            activeSlot = null,
            afterGameId = null,
            buildRevision = 1L,
            outputRevision = 1L,
            gameCount = 10L,
            localCount = 10L,
            providerOnlyCount = 0L,
            providerKindCount = 0L,
        )
        val head = UnifiedLibraryHeadRow("DEFAULT", indexId, 1L)
        val pin = UnifiedLibraryViewPin(
            head = head,
            build = build,
            outputClock = 1L,
            currentSource = UnifiedLibraryQueries.source(build),
            choiceClock = 1L,
            collection = null,
        )
        val stamp = EffectiveGenreStamp(
            user = UserGenreStamp(generation, 2L),
            authority = LibraryEffectiveGenreAuthority(
                generation = generation,
                userRevision = 2L,
                sourceRevision = 5L,
                sourceEpoch = 1L,
                providerRevision = 1L,
                enabled = true,
                authorized = true,
            ),
        )
        val summary = UnifiedLibrarySummary(
            stamp = UnifiedLibraryStamp(pin),
            selection = UnifiedLibrarySelection.All,
            scope = UnifiedLibraryScope.LIBRARY_VISIBLE,
            totals = UnifiedLibraryTotals(10L, 0L, 0L),
        )
        val before = LibraryIndexedSearch.Admission(summary, stamp, "abc123")
        assertTrue(LibraryIndexedSearch.sameAdmission(before, before.copy()))
        assertFalse(LibraryIndexedSearch.sameAdmission(before, null))
        assertFalse(LibraryIndexedSearch.sameAdmission(before, before.copy(key = "def456")))
        assertFalse(LibraryIndexedSearch.sameAdmission(before, before.copy(
            stamp = stamp.copy(user = UserGenreStamp(generation, 3L)))))
    }
}
