/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The all-match target snapshot behind Add all (IMP-07.06; IMPLEMENTATION-BASELINE-266's capture boundary, deferred
 * cases written by baseline 505): one sealed, bounded, immutable copy of the whole query at capture time, never rebuilt
 * from a later live read, captured once per operation, and never Ready unless its enumeration agrees with what was shown.
 * Real scanned library games; one disposable store per case.
 */
@RunWith(AndroidJUnit4::class)
class LibraryBulkCaptureTest {
    /**
     * INV-09, INV-117, INV-118: an all-match capture seals every match in bounded pages; hiding and favouriting games
     * afterwards changes neither its targets nor their captured values, an exact retry returns that same snapshot, and
     * only a new explicit capture sees the newer library.
     */
    @Test fun anAllMatchCaptureIsASealedSnapshotThatLaterLibraryChangesDoNotMove() = runBlocking {
        withBulkLibrary(59) { b ->
            val games = b.games()
            val command = b.allMatches()
            assertEquals("Add all counts the whole query, not a loaded page", 60L, command.matchCount)
            val first = b.sealed(command)
            assertEquals(60L, first.capturedCount)
            assertTrue("a sealed capture is inspection only", first.inspectionOnly)
            val sealedTargets = b.targets(first)
            assertEquals(games.map { it.gameId }.toSet(), sealedTargets.map { it.gameId }.toSet())
            assertTrue("$sealedTargets", sealedTargets.all { it.eligibleAtCapture && it.favoriteAtCapture != true })
            assertEquals("a capture changes no Favorite or Hidden", 0L, b.f.count("library_game_state", "favorite=1 OR hidden=1"))

            val hidden = games.take(3)
            hidden.forEach { b.userHide(it) }
            val liked = games[10]
            b.userFavorite(liked, true)
            assertEquals("later library changes do not move the sealed targets", sealedTargets, b.targets(first))
            assertEquals("the exact retry is the same sealed snapshot", LibraryCaptureResult.Recorded(first),
                b.captures.capture(command))
            assertEquals(LibraryCaptureResult.Recorded(first), b.captures.resolve(command))

            val newer = b.allMatches()
            assertEquals(57L, newer.matchCount)
            val second = b.sealed(newer)
            assertNotEquals(first.snapshotId, second.snapshotId)
            val now = b.targets(second)
            assertEquals(games.map { it.gameId }.toSet() - hidden.map { it.gameId }.toSet(), now.map { it.gameId }.toSet())
            assertEquals(true, now.single { it.gameId == liked.gameId }.favoriteAtCapture)
            assertEquals("the first capture still holds all 60, as captured", sealedTargets, b.targets(first))
        }
    }

    /** INV-90, INV-118: an enumeration that disagrees with the displayed count never seals, cannot start a Favorite job and writes nothing. */
    @Test fun aCaptureThatDisagreesWithTheDisplayedCountNeverSeals() = runBlocking {
        withBulkLibrary(9) { b ->
            val honest = b.allMatches()
            assertEquals(10L, honest.matchCount)
            val short = honest.copy(matchCount = honest.matchCount - 1)
            val result = b.captures.capture(short)
            assertFalse("never Ready: $result",
                result is LibraryCaptureResult.Recorded && result.snapshot.state == LibraryCaptureState.Ready)
            val recorded = b.captures.resolve(short)
            assertTrue("$recorded", recorded is LibraryCaptureResult.Recorded)
            val snapshot = (recorded as LibraryCaptureResult.Recorded).snapshot
            assertEquals(LibraryCaptureState.Incomplete, snapshot.state)
            assertNotNull("an incomplete capture names its failure", snapshot.failure)
            assertEquals("an incomplete capture cannot start Favorites", LibraryFavoriteResult.InvalidCommand,
                b.favorites.start(LibraryFavoriteStart(UUID.randomUUID(), snapshot.generation, snapshot.epoch, snapshot)))
            try {
                b.captures.page(snapshot)
                fail("an incomplete capture was offered as targets")
            } catch (_: IllegalStateException) { }
            assertEquals("the same operation never captures again", recorded, b.captures.capture(short))
            assertEquals(0L, b.f.count("library_game_state", "favorite=1"))
        }
    }

    @Test fun equalCountSearchCaptureUsesPreviewIdentitiesAndRejectsChangedRetry() = runBlocking {
        withBulkLibrary(1) { b ->
            val (displayed, providerOnly) = b.games()
            effectiveEnable(b.store)
            effectiveSource(b.store, providerOnly.flow(), setOf(2884))
            val scoped = effectiveScoped(b.store)
            val catalog = LibraryBrowseCatalog.forTesting(b.store, "en-US")
            val authority = try { checkNotNull(catalog.effectiveGenreAuthority()) } finally { catalog.close() }
            val legacy = effectiveCaptureQuery(scoped, authority)
            val fallback = b.sealed(effectiveCaptureCommand(b.store, scoped, legacy, 1))
            assertEquals(listOf(providerOnly.gameId), b.targets(fallback).map { it.gameId })

            val query = legacy.forUnified()
            val draft = b.selections.read(query.context(UUID.randomUUID()))
            val summary = publishedUnifiedSummary(b)
            val operation = UUID.randomUUID()
            val countOnly = LibraryCaptureCommand(operation, draft, query, LibraryCaptureMode.AllMatches, summary, 1)
            assertEquals(LibraryCaptureResult.InvalidCommand, b.captures.capture(countOnly))

            // A provider-only preparation cannot issue a genre result that owns write targets.
            try {
                b.matches(summary, listOf(displayed, providerOnly), "racing games",
                    mapOf(providerOnly.gameId to setOf("racing")), offlineEvaluated = false)
                fail("Provisional genres were issued as an exact searched membership")
            } catch (_: IllegalStateException) { }

            // The preview resolves the same one-match query with stronger offline evidence for the other game.
            val shown = b.matches(summary, listOf(displayed, providerOnly), "racing games",
                mapOf(displayed.gameId to setOf("racing"), providerOnly.gameId to setOf("basketball")))
            assertEquals(listOf(displayed.gameId), shown.games.map { it.gameId })
            val command = LibraryCaptureCommand(operation, draft, query, LibraryCaptureMode.AllMatches, shown)
            val capture = b.sealed(command)
            assertEquals(listOf(displayed.gameId to displayed.identityLinkRevision),
                b.targets(capture).map { it.gameId to it.identityLinkRevision })
            assertEquals(LibraryCaptureResult.Recorded(capture), b.captures.capture(command))
            val swapped = b.matches(summary, listOf(displayed, providerOnly), "racing games",
                mapOf(providerOnly.gameId to setOf("racing")))
            val substitution = LibraryCaptureCommand(operation, draft, query, LibraryCaptureMode.AllMatches, swapped)
            assertEquals(LibraryCaptureResult.OperationIdReused, b.captures.capture(substitution))
            val other = effectiveCaptureQuery(scoped, authority, "basketball games").forUnified()
            val unrelated = b.selections.read(other.context(UUID.randomUUID()))
            val reusedProof = command.copy(expected = unrelated, query = other)
            assertEquals(LibraryCaptureResult.InvalidCommand, b.captures.capture(reusedProof))

            val added = b.run(b.start(capture), LibraryFavoriteAction.Resume)
            assertEquals(true, b.state(displayed.gameId).favorite)
            assertEquals(null, b.state(providerOnly.gameId).favorite)
            val paused = b.start(capture)
            val copy = LibrarySelectionCopy(UUID.randomUUID(), draft, capture)
            val saved = b.selections.copy(copy) as LibrarySelectionResult.Durable
            val journal = b.store.libraryScrapeRuns()
            val plan = ScrapeRunPlan(ScrapeRunIdentity(UUID.randomUUID(), capture.generation,
                capture.operationId, capture.snapshotId, capture.epoch), 1,
                ScrapeRunOptions(ScrapeRunProvider.FREE_ART, ScrapeRunOptions.FREE_ROLES, false,
                    ScrapeRunOptions.NO_CREDENTIAL))
            val scrape = (journal.start(plan) as ScrapeRunRead.Recorded).record

            // Simulate an already persisted R021 effective capture with exactly the historical v5 shape.
            // Existing job/history entries persist across the upgrade. This test database is disposable.
            val body = Base64.getDecoder().decode(command.identity())
            val old = body.copyOf(body.size - 66).also { ByteBuffer.wrap(it).putInt(0, 5) }
            val oldIdentity = Base64.getEncoder().encodeToString(old)
            val oldDigest = MessageDigest.getInstance("SHA-256").digest(oldIdentity.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it.toInt() and 255) }
            b.store.assetTransaction {
                usePrepared("UPDATE library_capture_job SET requestIdentity=?,digest=?," +
                    "reservedBytes=reservedBytes+? WHERE operationId=?") {
                    it.bindText(1, oldIdentity); it.bindText(2, oldDigest)
                    it.bindLong(3, (oldIdentity.length - command.identity().length).toLong())
                    it.bindText(4, capture.operationId.toString()); it.step()
                }
            }
            assertEquals(paused, b.inspect(paused.jobId))
            assertEquals(listOf(displayed.gameId), b.targets(capture).map { it.gameId })
            assertEquals(saved, b.selections.resolve(copy))
            assertEquals(LibrarySelectionResult.InvalidCommand,
                b.selections.copy(LibrarySelectionCopy(UUID.randomUUID(), saved.snapshot, capture)))
            assertFalse(journal.permitsForwardTargets(scrape))
            assertEquals(ScrapeRunRead.Changed, journal.claim(scrape, UUID.randomUUID()))
            val stopped = (journal.cancel(UUID.randomUUID(), scrape) as ScrapeRunRead.Recorded).record
            try {
                journal.retryPage(stopped)
                fail("A historical count-only capture seeded an artwork retry")
            } catch (_: IllegalStateException) { }
            assertEquals(LibraryFavoriteResult.Changed,
                b.favorites.start(LibraryFavoriteStart(UUID.randomUUID(), capture.generation, capture.epoch, capture)))
            val revision = b.store.snapshot().revision
            assertEquals(LibraryFavoriteResult.Changed, b.favorites.execute(
                LibraryFavoriteCommand(UUID.randomUUID(), paused, LibraryFavoriteAction.Resume)))
            assertEquals(revision, b.store.snapshot().revision)
            b.run(paused, LibraryFavoriteAction.Cancel)
            b.run(added, LibraryFavoriteAction.Undo)
            assertTrue(b.state(displayed.gameId).favorite != true)
            assertEquals(null, b.state(providerOnly.gameId).favorite)
        }
    }

    @Test fun stalePreviewLinkRefusesTargetsAndFavoritesDespiteTheSameGameIdAndCount() = runBlocking {
        withBulkLibrary(1) { b ->
            val game = b.games().first { !it.title.isNullOrBlank() }
            val parsed = SearchQuery(SearchIntent.Find, SearchMatcher.titleKey(checkNotNull(game.title)),
                emptySet(), emptySet(), "")
            val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US",
                LibraryGameQuery.Order.Ranking, parsed).forUnified()
            val draft = b.selections.read(query.context(UUID.randomUUID()))
            val shown = publishedUnifiedSummary(b)
            val changed = b.games().map { if (it.gameId == game.gameId)
                it.copy(identityLinkRevision = it.identityLinkRevision + 1) else it }
            val matched = b.matches(shown, changed, parsed.title)
            val command = LibraryCaptureCommand(UUID.randomUUID(), draft, query, LibraryCaptureMode.AllMatches, matched)
            val captured = b.captures.capture(command) as LibraryCaptureResult.Recorded
            assertEquals(LibraryCaptureState.Incomplete, captured.snapshot.state)
            assertEquals(LibraryCaptureFailure.Changed, captured.snapshot.failure)
            assertEquals(LibraryFavoriteResult.InvalidCommand, b.favorites.start(LibraryFavoriteStart(
                UUID.randomUUID(), captured.snapshot.generation, captured.snapshot.epoch, captured.snapshot)))
            assertEquals(0L, b.favoriteCount())
        }
    }

    @Test fun restoredDraftMustStillBelongToTheEffectiveSearch() = runBlocking {
        withBulkLibrary(1) { b ->
            val (current, carried) = b.games()
            val catalog = LibraryBrowseCatalog.forTesting(b.store, "en-US")
            val authority = try { checkNotNull(catalog.effectiveGenreAuthority()) } finally { catalog.close() }
            val parsed = SearchInterpreter.parse("racing games")
            val query = LibraryGameQuery.freezeEffective(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US",
                LibraryGameQuery.Order.Title, parsed, authority = authority).forUnified()
            val draft = b.select(listOf(carried), query.context(UUID.randomUUID()))
            val shown = b.matches(publishedUnifiedSummary(b), listOf(current, carried), "racing games",
                mapOf(current.gameId to setOf("racing")))
            assertEquals(1, shown.games.size)
            assertEquals(1L, draft.selectedCount)
            val command = LibraryCaptureCommand(UUID.randomUUID(), draft, query, LibraryCaptureMode.Selected, shown)
            val result = b.captures.capture(command) as LibraryCaptureResult.Recorded
            assertEquals(LibraryCaptureState.Incomplete, result.snapshot.state)
            assertEquals(LibraryCaptureFailure.Changed, result.snapshot.failure)
            assertEquals(draft, b.selections.read(draft.context))
            assertEquals(0L, b.favoriteCount())
        }
    }

    private suspend fun publishedUnifiedSummary(b: LibraryBulkFixture): UnifiedLibrarySummary {
        assertTrue(UnifiedLibraryPublicationProgress.forStore(b.store, "en-US").publish()
            is UnifiedLibraryPublication.Published)
        val catalog = UnifiedLibraryCatalog.forStore(b.store, "en-US")
        try {
            return (catalog.first() as UnifiedLibraryView.Page).summary
        } finally { catalog.close() }
    }

    /** INV-91, INV-118: one operation captures once; a repeat never starts another capture and a reused operation ID with another request is refused. */
    @Test fun anOperationCapturesOnceAndAReusedOperationIsRefused() = runBlocking {
        withBulkLibrary(5) { b ->
            val command = b.allMatches()
            val first = b.sealed(command)
            assertEquals(LibraryCaptureResult.Recorded(first), b.captures.capture(command))
            assertEquals(LibraryCaptureResult.OperationIdReused, b.captures.capture(b.selected(id = command.operationId)))
            val history = b.captures.history(b.context)
            assertTrue("$history", history is LibraryCaptureHistoryRead.Ready)
            assertEquals("one capture, never two", listOf(first), (history as LibraryCaptureHistoryRead.Ready).captures)
        }
    }
}
