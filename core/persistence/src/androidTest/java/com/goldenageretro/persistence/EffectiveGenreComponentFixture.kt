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
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/*
 * Baseline447 effective-genre COMPONENT observations over the accepted 442 library (genre442Prepare/Genre442Plan) and
 * existing module-internal readers only: no seeder, schema, production hook or visibility change. Each component
 * runs in the same store-owned transaction type its production caller uses (assetTransaction, as
 * EffectiveGenreSearch.batch does). Component scopes are disclosed with every series; components are never summed and
 * never claimed equal to the complete input. SQL statement counts, PSS, OS page cache and any residual are UNKNOWN.
 */

/** The independent batch size this diagnostic plans for; production's MAX_GAMES must equal it. */
internal const val GENRE447_BATCH = 48

/** Independently planned batch cardinality: ceiling(N / 48), N including the fifteen real entries. */
internal fun genre447Batches(entries: Int): Int = (entries + GENRE447_BATCH - 1) / GENRE447_BATCH

/** One fixed bounded lookup list at a named browse position. */
internal class Genre447Lookups(val position: String, games: List<LibraryGamePreview>) {
    val games: List<LibraryGamePreview> = games.toList()
    val lookups: List<UserGenreLookup> = this.games.map { UserGenreLookup(it.gameId, it.identityLinkRevision) }
    val ids: List<UUID> = this.games.map { it.gameId }
}

/**
 * Three fixed 48-lookup lists from public browse order: first (rows 0–47), middle (the batch-aligned page at
 * (N/48)/2·48) and last (the trailing 48 rows, which need not be batch-aligned). Each is exactly 48 distinct games.
 */
internal fun genre447Lookups(scoped: LibrarySearchRead.Ready<LibraryGamePreview>): List<Genre447Lookups> {
    assertEquals("production batch size equals the planned 48", GENRE447_BATCH, EffectiveGenreSearch.MAX_GAMES)
    val games = scoped.games
    assertTrue("three disjoint 48-game lists fit: ${games.size}", games.size >= 3 * GENRE447_BATCH)
    val middle = (games.size / GENRE447_BATCH / 2) * GENRE447_BATCH
    val lists = listOf(
        Genre447Lookups("first", games.subList(0, GENRE447_BATCH)),
        Genre447Lookups("middle", games.subList(middle, middle + GENRE447_BATCH)),
        Genre447Lookups("last", games.subList(games.size - GENRE447_BATCH, games.size)))
    lists.forEach {
        assertEquals("bounded list ${it.position} has exactly 48 lookups", GENRE447_BATCH, it.lookups.size)
        assertEquals("list ${it.position} games are distinct", GENRE447_BATCH, it.ids.toSet().size)
    }
    return lists
}

/** One planned effective answer: its genres and whether the user (not the source) wins. */
internal data class Genre447Expected(val genreIds: Set<String>, val user: Boolean)

/** Expectations derived from [Genre442Plan] alone, fixed before any result is read. */
internal class Genre447Oracle(val plan: Genre442Plan) {
    /** Effective winners; every other game is unknown (None). */
    val effective: Map<UUID, Genre447Expected> = LinkedHashMap<UUID, Genre447Expected>().apply {
        plan.sourceRacing.forEach { put(it.gameId, Genre447Expected(setOf("racing"), user = false)) }
        put(plan.override.gameId, Genre447Expected(setOf("puzzle"), user = true))
        put(plan.explicitEmpty.gameId, Genre447Expected(emptySet(), user = true))
        put(plan.reset.gameId, Genre447Expected(setOf("racing"), user = false))
        put(plan.userChild.gameId, Genre447Expected(setOf("kart-racing"), user = true))
        put(plan.sourceEmpty.gameId, Genre447Expected(emptySet(), user = false))
    }

    /** Games with a present user choice; the reset game may keep a non-present row. */
    val userPresent: Set<UUID> = setOf(plan.override.gameId, plan.explicitEmpty.gameId, plan.userChild.gameId)

    /** Source observations as written: racing everywhere except the complete empty answer. */
    val source: Map<UUID, Set<String>> = LinkedHashMap<UUID, Set<String>>().apply {
        (plan.sourceRacing + listOf(plan.override, plan.explicitEmpty, plan.reset))
            .forEach { put(it.gameId, setOf("racing")) }
        put(plan.sourceEmpty.gameId, emptySet())
    }

    init {
        assertEquals("the plan's anchors are all expected", plan.known, effective.keys)
        assertEquals("nine planned racing members", 9, plan.racing.size)
    }

    fun assertResolution(gameId: UUID, resolution: GenreProvenance.Resolution?) {
        val expected = effective[gameId]
        if (expected == null) {
            assertEquals("unplanned game $gameId is unknown", GenreProvenance.Resolution.None, resolution)
            return
        }
        assertTrue("planned game $gameId resolves: $resolution", resolution is GenreProvenance.Resolution.Resolved)
        resolution as GenreProvenance.Resolution.Resolved
        assertEquals("planned genres for $gameId", expected.genreIds, resolution.genreIds)
        assertEquals("planned winner for $gameId", expected.user, resolution.provenance is GenreProvenance.Provenance.User)
    }
}

/** Raw user rows observed for one list. */
internal class Genre447UserRows(val stored: Set<UUID>, val present: Set<UUID>)

/** Raw source rows for one list, with the observed source state's authorization. */
internal class Genre447SourceRows(val authorized: Boolean, val observed: Map<UUID, Set<String>>)

/**
 * The five sampled components over one bounded list, each one store-owned assetTransaction per call:
 * - userRows: UserGameGenreStored.current + members (when stored) + wellFormed, per lookup;
 * - sourceRows: SourceGenreRows.observedState ONCE per call (as one batch does), then current + observation per lookup;
 * - links: UnifiedLibraryGameAdmission.canonicalLink per lookup;
 * - published: UnifiedLibraryGameAdmission.published per lookup (it re-reads the canonical link internally);
 * - batch: EffectiveGenreSearch.batch(store, stamp, lookups), the production batch including its own transaction,
 *   authority check, policy resolution and LinkedHashMap result.
 */
internal class Genre447Components(private val store: DurableStore, private val oracle: Genre447Oracle) {
    suspend fun userRows(list: Genre447Lookups): Genre447UserRows = store.assetTransaction { _ ->
        val stored = LinkedHashSet<UUID>()
        val present = LinkedHashSet<UUID>()
        for (lookup in list.lookups) {
            val id = lookup.gameId.toString()
            val row = UserGameGenreStored.current(this, id)
            val members = if (row == null) emptyList() else UserGameGenreStored.members(this, id)
            if (row != null) {
                check(UserGameGenreStored.wellFormed(row, members)) { "user row $id is well formed" }
                stored += lookup.gameId
                if (row.present) present += lookup.gameId
            }
        }
        Genre447UserRows(stored, present)
    }

    fun assertUserRows(list: Genre447Lookups, rows: Genre447UserRows) {
        val ids = list.ids.toSet()
        assertEquals("present user choices in ${list.position}", oracle.userPresent.intersect(ids), rows.present)
        val allowed = oracle.userPresent + oracle.plan.reset.gameId
        assertTrue("stored user rows in ${list.position} are planned: ${rows.stored}",
            rows.stored.containsAll(rows.present) && allowed.containsAll(rows.stored))
    }

    suspend fun sourceRows(list: Genre447Lookups): Genre447SourceRows = store.assetTransaction { meta ->
        val state = SourceGenreRows.observedState(this, meta)
        val observed = LinkedHashMap<UUID, Set<String>>()
        for (lookup in list.lookups) {
            val row = SourceGenreRows.current(this, lookup.gameId, state.sourceRevision) ?: continue
            observed[lookup.gameId] = SourceGenreRows.observation(this, row).genreIds.toSet()
        }
        Genre447SourceRows(state.authorized, observed)
    }

    fun assertSourceRows(list: Genre447Lookups, rows: Genre447SourceRows) {
        assertTrue("source observations are authorized", rows.authorized)
        val ids = list.ids.toSet()
        assertEquals("source observations in ${list.position}", oracle.source.filterKeys { it in ids }, rows.observed)
    }

    suspend fun links(list: Genre447Lookups): List<Long?> = store.assetTransaction { _ ->
        list.lookups.map { UnifiedLibraryGameAdmission.canonicalLink(this, it.gameId) }
    }

    fun assertLinks(list: Genre447Lookups, links: List<Long?>) =
        assertEquals("canonical links equal preview links in ${list.position}",
            list.lookups.map { it.identityLinkRevision }, links)

    suspend fun published(list: Genre447Lookups): List<Boolean> = store.assetTransaction { meta ->
        list.lookups.map { UnifiedLibraryGameAdmission.published(this, meta, it.gameId) }
    }

    fun assertPublished(list: Genre447Lookups, published: List<Boolean>) =
        assertEquals("every scoped game is currently published in ${list.position}",
            List(list.lookups.size) { true }, published)

    suspend fun batch(list: Genre447Lookups, stamp: EffectiveGenreStamp): EffectiveGenreBatch =
        EffectiveGenreSearch.batch(store, stamp, list.lookups)

    fun assertBatch(list: Genre447Lookups, batch: EffectiveGenreBatch) {
        assertTrue("the ${list.position} batch is Ready: $batch", batch is EffectiveGenreBatch.Ready)
        batch as EffectiveGenreBatch.Ready
        assertEquals("the ${list.position} batch covers exactly its 48 lookups, in request order",
            list.ids, batch.resolutions.keys.toList())
        list.ids.forEach { oracle.assertResolution(it, batch.resolutions[it]) }
    }
}

/**
 * The complete public effective input once, with the existing per-page boundary observation counting batches. The
 * catalog is always closed; nothing here grants authority or replaces the final fence.
 */
internal class Genre447Input(val read: LibraryEffectiveGenreSearchRead, val batches: Int, val nanos: Long)

internal suspend fun genre447Input(store: DurableStore, scoped: LibrarySearchRead.Ready<LibraryGamePreview>):
    Genre447Input {
    val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
    try {
        val stamp = checkNotNull(catalog.effectiveGenreStamp()) { "a readable effective stamp" }
        var batches = 0
        val started = android.os.SystemClock.elapsedRealtimeNanos()
        val read = LibraryEffectiveGenreSearchInput.complete(catalog, stamp, scoped) { batches++ }
        return Genre447Input(read, batches, android.os.SystemClock.elapsedRealtimeNanos() - started)
    } finally { catalog.close() }
}

/** Raw instrumentation-stream lines for Root to bind; observations of one run, never a threshold or PASS. */
internal class Genre447Report(private val scale: Int) {
    fun emit(line: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("stream", "\nEFFECTIVE_GENRE_447 scale=$scale $line\n")
        })
    }

    fun series(samples: LargeSamples, list: Genre447Lookups, scope: String) {
        assertEquals("fixed three counted samples after one discarded first", GENRE447_SAMPLES, samples.rest.size)
        emit("component=${samples.label} position=${list.position} lookups=${list.lookups.size} " +
            "discardedFirstNanos=${samples.first} samples=${samples.rest.size} quantile=${LargeSamples.CONVENTION} " +
            "p50Nanos=${samples.p50} p95Nanos=${samples.p95} maxNanos=${samples.max} scope=$scope " +
            "sqlStatements=UNKNOWN pss=UNKNOWN osCache=UNKNOWN residual=UNKNOWN notSummed=true")
    }
}

/** Counted samples per component series, after one discarded first sample. */
internal const val GENRE447_SAMPLES = 3
