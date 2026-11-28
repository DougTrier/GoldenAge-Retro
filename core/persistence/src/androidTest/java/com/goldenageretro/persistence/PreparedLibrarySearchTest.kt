/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PreparedLibrarySearchTest {
    @Test fun fixedPagesReuseAdmissionAndRejectARevokedSource() = runBlocking {
        withLargeLibraryOwners(240) { library, _ ->
            val prepared = genre442Prepare(library)
            val store = library.store
            comparePreparedReads(prepared)
            val stamp = effectiveStamp(store)
            val old = UnifiedLibraryCatalog.forStore(store, "en-US", stamp)
            val ordinary = UnifiedLibraryCatalog.forStore(store, "en-US")
            try {
                val first = old.first() as UnifiedLibraryView.Page
                val ordinaryFirst = ordinary.first() as UnifiedLibraryView.Page
                effectiveSignOut(store, prepared.reference)
                val revoked = effectiveStamp(store)
                assertEquals(stamp.user, revoked.user)
                assertTrue(stamp.authority != revoked.authority)
                assertTrue(ordinary.next(checkNotNull(ordinaryFirst.nextToken)) is UnifiedLibraryView.Page)
                assertEquals(UnifiedLibraryView.Changed, old.next(checkNotNull(first.nextToken)))
            } finally {
                old.close()
                ordinary.close()
            }
            val current = read(store, effectiveStamp(store), reuseAdmission = true)
            assertEquals(prepared.plan.userChild.gameId, current.genres.entries.single { (_, resolution) ->
                resolution is GenreProvenance.Resolution.Resolved && "kart-racing" in resolution.genreIds
            }.key)
            assertEquals(GenreProvenance.Resolution.None,
                current.genres.getValue(prepared.plan.sourceRacing.first().gameId))
            assertEquals(emptySet<String>(),
                (current.genres.getValue(prepared.plan.explicitEmpty.gameId) as GenreProvenance.Resolution.Resolved).genreIds)
        }
    }

    @Test fun fullCatalogReadAtFlip2ScaleKeepsTheExactResults() = runBlocking {
        withLargeLibraryOwners(2_528) { library, _ -> comparePreparedReads(genre442Prepare(library)) }
    }

    @Test fun fullCatalogReadAtTenThousandKeepsTheExactResults() = runBlocking {
        withLargeLibraryOwners(10_000) { library, _ -> comparePreparedReads(genre442Prepare(library)) }
    }

    private suspend fun comparePreparedReads(prepared: Genre442Library) {
        val store = prepared.library.store
        val stamp = effectiveStamp(store)
        suspend fun sample(reuse: Boolean): Pair<Prepared, Long> {
            val started = SystemClock.elapsedRealtimeNanos()
            val result = read(store, stamp, reuse)
            return result to (SystemClock.elapsedRealtimeNanos() - started)
        }
        val (separate, separatedFirst) = sample(false)
        val (shared, sharedFirst) = sample(true)
        val pinnedStarted = SystemClock.elapsedRealtimeNanos()
        val pinned = readPinned(store, stamp)
        val pinnedElapsed = SystemClock.elapsedRealtimeNanos() - pinnedStarted
        val (sharedAgain, sharedSecond) = sample(true)
        val (separateAgain, separatedSecond) = sample(false)
        assertEquals(prepared.scoped.games.map { it.gameId }.toSet(), shared.ids.toSet())
        assertEquals(prepared.scoped.games.size, shared.ids.size)
        assertEquals(separate, shared)
        assertEquals("the pinned search rebuild preserves every ordered identity and genre", shared, pinned)
        assertEquals(separate, sharedAgain)
        assertEquals(separate, separateAgain)
        assertEquals(prepared.plan.known, shared.genres.filterValues {
            it is GenreProvenance.Resolution.Resolved
        }.keys)
        assertEquals(prepared.plan.racing, shared.genres.filterValues {
            it is GenreProvenance.Resolution.Resolved && GenreWords.matches("racing", it.genreIds)
        }.keys)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("stream", "\nPREPARED_LIBRARY_SEARCH entries=${shared.ids.size} " +
                "separateNanos=$separatedFirst,$separatedSecond sharedNanos=$sharedFirst,$sharedSecond " +
                "pinnedNanos=$pinnedElapsed " +
                "exactMembership=true meaning=same_store_reciprocal_samples_os_cache_unknown\n")
        })
    }

    private data class Prepared(val ids: List<UUID>, val genres: Map<UUID, GenreProvenance.Resolution>)

    private suspend fun readPinned(store: DurableStore, stamp: EffectiveGenreStamp): Prepared {
        val catalog = UnifiedLibraryCatalog.forStore(store, "en-US")
        val first = try { catalog.first() as UnifiedLibraryView.Page } finally { catalog.close() }
        val totals = first.summary.totals
        val reader = UnifiedLibraryBrowseReader.forStore(store, "en-US", stamp)
        val ids = ArrayList<UUID>()
        val genres = LinkedHashMap<UUID, GenreProvenance.Resolution>()
        assertTrue(reader.searchSeed(first.summary.stamp.pin,
            UnifiedLibraryBrowseTotals(totals.games, totals.unavailable, totals.unresolvedLocal)) { page ->
            for (card in page.cards) {
                val id = UUID.fromString(card.entry.gameId)
                ids += id
                assertTrue(genres.put(id, checkNotNull(page.effectiveGenres).getValue(id)) == null)
            }
        })
        assertEquals(stamp, effectiveStamp(store))
        return Prepared(ids, genres)
    }

    private suspend fun read(store: DurableStore, stamp: EffectiveGenreStamp, reuseAdmission: Boolean): Prepared {
        val catalog = UnifiedLibraryCatalog.forStore(store, "en-US", stamp.takeIf { reuseAdmission })
        try {
            val ids = ArrayList<UUID>()
            val genres = LinkedHashMap<UUID, GenreProvenance.Resolution>()
            var page = catalog.first() as UnifiedLibraryView.Page
            while (true) {
                val keys = page.games.map { it.gameId }
                val batch = if (reuseAdmission) checkNotNull(page.effectiveGenres) else {
                    val lookups = page.games.map { UserGenreLookup(it.gameId, it.identityLinkRevision) }
                    (EffectiveGenreSearch.batch(store, stamp, lookups) as EffectiveGenreBatch.Ready).resolutions
                }
                assertEquals(keys.toSet(), batch.keys)
                ids.addAll(keys)
                for ((id, genre) in batch) assertTrue(genres.put(id, genre) == null)
                page = catalog.next(page.nextToken ?: break) as UnifiedLibraryView.Page
            }
            assertEquals(stamp, effectiveStamp(store))
            return Prepared(ids, genres)
        } finally { catalog.close() }
    }
}
