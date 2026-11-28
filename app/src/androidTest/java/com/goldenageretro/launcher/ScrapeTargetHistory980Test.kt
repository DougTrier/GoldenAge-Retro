/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.scrape.ScrapeInputSeal
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryCaptureCommand
import com.goldenageretro.persistence.LibraryCaptureMode
import com.goldenageretro.persistence.LibraryCaptureResult
import com.goldenageretro.persistence.LibraryCapturedSnapshot
import com.goldenageretro.persistence.LibraryGameQuery
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibrarySearchInput
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.LibrarySelectionAction
import com.goldenageretro.persistence.LibrarySelectionCommand
import com.goldenageretro.persistence.LibrarySelectionContext
import com.goldenageretro.persistence.LibrarySelectionResult
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ScrapeRunProvider
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Bounded metadata discovery/classification only, through the shared real owner and owned corruption fixture. */
@RunWith(AndroidJUnit4::class)
class ScrapeTargetHistory980Test {
    private val fixture = ScraperGenreImportFixture(1)
    private val shelf get() = LibraryShelf.open(fixture.context)

    @After fun cleanup() = fixture.close()

    @Test fun discoveryIsOwnedInertDistinctAndDoesNotConflateOrdinaryHistory980() = runBlocking {
        val original = seedScrape978(fixture)
        val privateScope = LibraryScrapeRuns.open(fixture.context).capture(original).context
        seedScrape978(fixture)
        val ordinary = ordinaryCapture()
        val revision = fixture.store.status().revision
        val contexts = shelf.bulkCapture().historyContexts()
        assertEquals(setOf(privateScope, ordinary.context), contexts.toSet())
        assertEquals(2, contexts.size)
        assertEquals(ScrapeRunProvider.FREE_ART, ScrapeInputSeal.provider(privateScope))
        assertNull(ScrapeInputSeal.provider(ordinary.context))
        assertTrue(runCatching { (contexts as MutableList<LibrarySelectionContext>).clear() }.isFailure)
        assertEquals(revision, fixture.store.status().revision)
        assertEquals(original.plan, readScrape978(fixture, original.plan.identity.jobId).plan)
    }

    @Test fun originalOpaqueRecipeIsRecognizedWithoutRebuildingLatestQuery980() {
        val specification = "historical/opaque/specification/Ω"
        val legacy = mapOf(ScrapeRunProvider.FREE_ART to "FREE_ART",
            ScrapeRunProvider.SCREEN_SCRAPER to "SCREEN_SCRAPER")
        for ((provider, storedName) in legacy) {
            val name = "GAR/scrape-input/1/$storedName/$specification"
            val id = UUID.nameUUIDFromBytes(name.toByteArray(Charsets.UTF_8))
            val context = LibrarySelectionContext(id, specification)
            assertEquals(provider, ScrapeInputSeal.provider(context))
            assertNull(ScrapeInputSeal.provider(context.copy(id = UUID.randomUUID())))
        }
        val ordinary = UUID.nameUUIDFromBytes(specification.toByteArray(Charsets.UTF_8))
        assertNull(ScrapeInputSeal.provider(LibrarySelectionContext(ordinary, specification)))
    }

    @Test fun corruptMetadataAndOverboundPoolRefuseInsteadOfInventingEmptyHistory980() = runBlocking {
        val capture = ordinaryCapture()
        val revision = fixture.store.status().revision
        try {
            fixture.database().use { db ->
                db.prepare("UPDATE library_capture_job SET state=? WHERE operationId=?").use {
                    it.bindText(1, "Unrecognized980"); it.bindText(2, capture.operationId.toString()); it.step()
                }
            }
            assertTrue(runCatching { shelf.bulkCapture().historyContexts() }.isFailure)
        } finally {
            fixture.database().use { db ->
                db.prepare("UPDATE library_capture_job SET state=? WHERE operationId=?").use {
                    it.bindText(1, capture.state.name); it.bindText(2, capture.operationId.toString()); it.step()
                }
            }
        }
        assertEquals(listOf(capture.context), shelf.bulkCapture().historyContexts())
        fixture.database().use { db ->
            repeat(50) {
                db.prepare("INSERT INTO library_capture_job SELECT ?,?,generation,epoch,contextId,specification," +
                    "requestIdentity,digest,state,expectedCount,reservedBytes,capturedCount,visitedCount," +
                    "afterGameId,createdAtMillis,failure FROM library_capture_job WHERE operationId=?").use { sql ->
                    sql.bindText(1, UUID.randomUUID().toString()); sql.bindText(2, UUID.randomUUID().toString())
                    sql.bindText(3, capture.operationId.toString()); sql.step()
                }
            }
        }
        assertTrue(runCatching { shelf.bulkCapture().historyContexts() }.isFailure)
        assertEquals(revision, fixture.store.status().revision)
    }

    private suspend fun ordinaryCapture(): LibraryCapturedSnapshot {
        val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null,
            Locale.getDefault().toLanguageTag(), LibraryGameQuery.Order.Title)
        val owner = query.context(UUID.nameUUIDFromBytes(query.specification.toByteArray(Charsets.UTF_8)))
        val initial = shelf.selections().read(owner)
        val game = fixture.games.single()
        val selected = shelf.selections().edit(LibrarySelectionCommand(UUID.randomUUID(), initial,
            LibrarySelectionAction.Select, game.gameId, game.identityLinkRevision)) as LibrarySelectionResult.Durable
        val shown = LibrarySearchInput.platforms(fixture.context) as LibraryPlatformRead.Ready
        val command = LibraryCaptureCommand(UUID.randomUUID(), selected.snapshot, query,
            LibraryCaptureMode.Selected, shown, selected.snapshot.selectedCount)
        return (shelf.bulkCapture().capture(command) as LibraryCaptureResult.Recorded).snapshot
    }
}
