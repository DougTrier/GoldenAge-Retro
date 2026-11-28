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
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/*
 * Baseline442 effective-genre scale helpers over the EXISTING qualified large library (baseline197/206):
 * withLargeLibrary/LargeLibrary build, amplify and qualify the real published graph; nothing here seeds rows, adds a
 * schema or changes an old fixture. Genre state is written only through the accepted public writers (effective* from
 * EffectiveGenreSearchFixture), for a bounded set of deterministic anchors. Every name is Genre442-prefixed.
 */

/**
 * The independently planned genre state of one large library (baseline442). Anchors are chosen by fixed positions in
 * the public browse order (48-game input pages) and in canonical gameId order (200-row capture pages); a position
 * already taken moves to the next free game, deterministically. Expected sets come from this plan, never from a
 * result under test.
 */
internal class Genre442Plan(browse: List<LibraryGamePreview>) {
    private val used = HashSet<UUID>()
    private val canonical = browse.sortedBy { it.gameId.toString() }

    private fun pick(list: List<LibraryGamePreview>, index: Int): LibraryGamePreview {
        require(list.isNotEmpty())
        var at = index.coerceIn(0, list.lastIndex)
        repeat(list.size) {
            val game = list[at]
            if (used.add(game.gameId)) return game
            at = (at + 1) % list.size
        }
        error("Genre442Plan: no free game left")
    }

    /** Source racing only: first/48-edge/last browse rows and the 200-row canonical edges. */
    val sourceRacing: List<LibraryGamePreview> = listOf(
        pick(browse, 0), pick(browse, BATCH - 1), pick(browse, BATCH), pick(canonical, PAGE - 1),
        pick(canonical, PAGE), pick(browse, browse.lastIndex), pick(canonical, canonical.lastIndex))
    /** Source racing plus a user "puzzle" choice: the user wins. */
    val override: LibraryGamePreview = pick(browse, browse.size / 2)
    /** Source racing plus an explicit empty user choice: deliberately no genre, known. */
    val explicitEmpty: LibraryGamePreview = pick(browse, 2 * BATCH - 1)
    /** Source racing, a user "puzzle" choice, then a reset: the source is inherited again. */
    val reset: LibraryGamePreview = pick(browse, 2 * BATCH)
    /** User "kart-racing" only: a racing child, matched by its parent. */
    val userChild: LibraryGamePreview = pick(canonical, canonical.size / 2)
    /** A complete empty source answer: known, no genre. */
    val sourceEmpty: LibraryGamePreview = pick(canonical, 0)

    val anchors: List<LibraryGamePreview> =
        sourceRacing + listOf(override, explicitEmpty, reset, userChild, sourceEmpty)

    /** Games an ordinary typed "racing games" query must find: racing source, reset-inherited source, racing child. */
    val racing: Set<UUID> = (sourceRacing.map { it.gameId } + reset.gameId + userChild.gameId).toSet()

    /** Games whose effective genres are a deliberate, known empty set. */
    val knownEmpty: Set<UUID> = setOf(explicitEmpty.gameId, sourceEmpty.gameId)

    /** Every game with any known effective metadata; all others are unknown (None). */
    val known: Set<UUID> = anchors.map { it.gameId }.toSet()

    companion object {
        const val BATCH = EffectiveGenreSearch.MAX_GAMES
        const val PAGE = 200
    }
}

/**
 * One library with its plan applied and the authority it was applied under. [publicationNanos] is the unified
 * publication alone; [preparationNanos] covers publication, the public input read and the bounded writes.
 */
internal class Genre442Library(val library: LargeLibrary, val scoped: LibrarySearchRead.Ready<LibraryGamePreview>,
    val plan: Genre442Plan, val reference: ProviderCredentialReference, val preparationNanos: Long,
    val publicationNanos: Long)

/**
 * Root C1: completes the accepted normal unified publication AFTER the qualified large-library amplification. The
 * existing unified head (revision from the two real publications) otherwise represents only the real games, and
 * canonical admission rightly refuses to borrow the synthetic legacy membership. Normal publisher only: no seeder,
 * manual SQL or admission bypass. A refused publication is a prerequisite red.
 */
internal suspend fun genre442Publish(library: LargeLibrary) {
    val published = UnifiedLibraryPublicationProgress.forStore(library.store, "en-US").publish()
    assertTrue("prerequisite: the unified library publishes the amplified graph ($published)",
        published is UnifiedLibraryPublication.Published)
}

/**
 * Publishes the amplified library through the normal unified publisher, reads the complete public scoped input,
 * checks its exact size against the fixture's own shape (S synthetic plus the fifteen real cartridges, never
 * "exactly S"), then applies [Genre442Plan] through the accepted writers only: a synthetic provider reference,
 * explicit opt-in, source observations, user choices and one reset. Every anchor must first have a current
 * canonical source scope (published at its preview's link, source authorized); nothing is written otherwise.
 */
internal suspend fun genre442Prepare(library: LargeLibrary): Genre442Library {
    val started = SystemClock.elapsedRealtimeNanos()
    val store = library.store
    genre442Publish(library)
    val publicationNanos = SystemClock.elapsedRealtimeNanos() - started
    val scoped = effectiveScoped(store)
    assertEquals("prerequisite: the public input holds S + 15 games, never exactly S", library.shape.head,
        scoped.games.size)
    assertEquals("prerequisite: no game appears twice", scoped.games.size, scoped.games.map { it.gameId }.toSet().size)
    val synthetic = scoped.games.count { genre442IsSynthetic(library, it) }
    assertEquals("prerequisite: exactly S synthetic games", library.shape.scale, synthetic)
    val plan = Genre442Plan(scoped.games)
    assertEquals("prerequisite: the plan's anchors are distinct", plan.anchors.size, plan.known.size)
    val reference = checkNotNull(effectiveConnection(store))
    effectiveEnable(store)
    val source = SourceGameGenres(store)
    for (anchor in plan.anchors) {
        assertTrue("prerequisite: anchor ${anchor.gameId} is currently published at its preview link " +
            "${anchor.identityLinkRevision}", source.scope(anchor.gameId, anchor.identityLinkRevision) != null)
    }
    for (game in plan.sourceRacing + listOf(plan.override, plan.explicitEmpty, plan.reset)) {
        effectiveSource(store, game.flow(), setOf(GENRE442_RACING_SOURCE_ID))
    }
    effectiveSource(store, plan.sourceEmpty.flow(), emptySet())
    effectiveUser(store, plan.override.flow(), listOf("puzzle"))
    effectiveUser(store, plan.explicitEmpty.flow(), emptyList())
    val chosen = effectiveUser(store, plan.reset.flow(), listOf("puzzle"))
    effectiveUser(store, plan.reset.flow(), null, chosen)
    effectiveUser(store, plan.userChild.flow(), listOf("kart-racing"))
    return Genre442Library(library, scoped, plan, reference, SystemClock.elapsedRealtimeNanos() - started,
        publicationNanos)
}

/**
 * True when [game] is the fixture's generated game of its displayed number: its id is the fixture's deterministic id
 * for that index (baseline197), checked one game at a time, never through a stored map.
 */
private fun genre442IsSynthetic(library: LargeLibrary, game: LibraryGamePreview): Boolean {
    val index = game.title?.removePrefix("Synthetic ")?.toIntOrNull() ?: return false
    return library.id(index) == game.gameId.toString()
}

/** The complete effective input at the current stamp, through a catalog that is always closed. */
internal suspend fun genre442Input(store: DurableStore, scoped: LibrarySearchRead.Ready<LibraryGamePreview>):
    LibraryEffectiveGenreSearchRead {
    val catalog = LibraryBrowseCatalog.forTesting(store, "en-US")
    try {
        val stamp = checkNotNull(catalog.effectiveGenreStamp()) { "a readable effective stamp" }
        return LibraryEffectiveGenreSearchInput.complete(catalog, stamp, scoped)
    } finally { catalog.close() }
}

/**
 * The planned oracle for one Ready input: exact keys, unknown/known-empty counts, the winner of each role and the
 * typed "racing games" matches through the shared interpreter and matcher.
 */
internal fun genre442AssertInput(prepared: Genre442Library, read: LibraryEffectiveGenreSearchRead) {
    val plan = prepared.plan
    assertTrue("the complete effective input is Ready: $read", read is LibraryEffectiveGenreSearchRead.Ready)
    val ready = read as LibraryEffectiveGenreSearchRead.Ready
    val ids = prepared.scoped.games.map { it.gameId }.toSet()
    assertEquals("every scoped game is represented", ids, ready.genres.keys)
    assertEquals(ids, ready.resolutions.keys)
    val none = ready.resolutions.count { it.value == GenreProvenance.Resolution.None }
    assertEquals("unknown = all games without planned metadata", ids.size - plan.known.size, none)
    val empty = ready.resolutions.filterValues {
        it is GenreProvenance.Resolution.Resolved && it.genreIds.isEmpty()
    }.keys
    assertEquals("known-empty games exactly as planned", plan.knownEmpty, empty)
    fun resolved(game: LibraryGamePreview) =
        ready.resolutions.getValue(game.gameId) as GenreProvenance.Resolution.Resolved
    assertEquals(setOf("puzzle"), resolved(plan.override).genreIds)
    assertTrue("the user wins over the source", resolved(plan.override).provenance is GenreProvenance.Provenance.User)
    assertTrue(resolved(plan.explicitEmpty).provenance is GenreProvenance.Provenance.User)
    assertEquals("a reset inherits the source again", setOf("racing"), resolved(plan.reset).genreIds)
    assertTrue(resolved(plan.reset).provenance is GenreProvenance.Provenance.Source)
    assertEquals(setOf("kart-racing"), resolved(plan.userChild).genreIds)
    assertTrue(resolved(plan.sourceEmpty).provenance is GenreProvenance.Provenance.Source)
    plan.sourceRacing.forEach { assertEquals(setOf("racing"), resolved(it).genreIds) }
    val games = prepared.scoped.games.map { game ->
        SearchGame(game.gameId.toString(), game.title.orEmpty(), game.platformId.orEmpty(),
            ready.genres.getValue(game.gameId), hidden = game.hidden == true)
    }
    val query = SearchInterpreter.parse("racing games", games.map { it.title })
    assertTrue("typed words name the racing genre: $query", "racing" in query.genreIds)
    assertEquals("exactly the planned racing games match", plan.racing.mapTo(HashSet()) { it.toString() },
        SearchMatcher.all(query, games).mapTo(HashSet()) { it.game.gameId })
    val coverage = EffectiveGenreCoverage.of(query, games, ready.resolutions)
    assertEquals("missing-metadata coverage counts unknown games only",
        GenreSearchCoverage.Coverage.Counted(games.count { !it.hidden }, none), coverage)
}

/** Scoped telemetry lines for Root to bind; observations of one run only, never a threshold or PASS. */
internal class Genre442Report(private val scale: Int) {
    fun emit(line: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("stream", "\nEFFECTIVE_GENRE_442 scale=$scale $line\n")
        })
    }

    fun series(samples: LargeSamples, meaning: String) = emit("query=${samples.label} meaning=$meaning " +
        "firstNanos=${samples.first} samples=${samples.rest.size} quantile=${LargeSamples.CONVENTION} " +
        "p50Nanos=${samples.p50} p95Nanos=${samples.p95} maxNanos=${samples.max} " +
        "proposedComparison=search_p95_150ms_at_10k_250ms_at_100k_not_a_gate sqlStatements=UNKNOWN pss=UNKNOWN")

    /** Java heap in use and the owned database/WAL file sizes, read without changing them. */
    fun files(stage: String, library: LargeLibrary) {
        val runtime = Runtime.getRuntime()
        val file = DatabaseGenerations.activeFile(InstrumentationRegistry.getInstrumentation().targetContext,
            library.f.name)
        emit("stage=$stage javaHeapUsedBytes=${runtime.totalMemory() - runtime.freeMemory()} " +
            "javaHeapMaxBytes=${runtime.maxMemory()} dbBytes=${file.length()} " +
            "walBytes=${File(file.path + "-wal").length()} pss=UNKNOWN")
    }
}

/** ScreenScraper's numeric racing genre in the reviewed table (maps to canonical "racing"). */
internal const val GENRE442_RACING_SOURCE_ID = 2884
