/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Only an unqualified, single typed word may double as a title after an empty category search. */
internal inline fun SearchQuery.typedCategoryTitle(empty: Boolean, strongTitle: (String) -> Boolean): SearchQuery? {
    if (!empty || intent != SearchIntent.Find || title.isNotEmpty() || platformIds.isNotEmpty() ||
        ' ' in heard
    ) return null
    val genre = genreIds.singleOrNull() ?: return null
    if (GenreWords.WORDS[heard] != genre || !strongTitle(heard)) return null
    return copy(title = heard, genreIds = emptySet())
}

/** Exact selected Library preview scope and its effective canonical genres, or a truthful refusal (436). */
sealed interface LibraryEffectiveGenreSearchRead {
    /**
     * Complete selected scope; every scoped game appears in [genres] (unknown projects to empty for matching) and in
     * [resolutions], where [GenreProvenance.Resolution.None] (unknown) stays distinct from a Resolved empty set.
     * Both maps are unmodifiable snapshots read under [authority] and one full shared-revision fence.
     */
    data class Ready(val scoped: LibrarySearchRead.Ready<LibraryGamePreview>, val genres: Map<UUID, Set<String>>,
        val authority: LibraryEffectiveGenreAuthority, val resolutions: Map<UUID, GenreProvenance.Resolution>) :
        LibraryEffectiveGenreSearchRead
    /** No successful counts or empty match set may be inferred from this refusal. */
    data class Refused(val reason: LibraryPlatformRefusal) : LibraryEffectiveGenreSearchRead
}

/**
 * Additive effective-genre input (436); [LibraryGenreSearchInput] and its user-only authority are unchanged. The
 * preview input is still the foundation whole-library read, not indexed/100k qualification. Genre SQL is bounded per
 * browse page; the full shared revision and the effective authority (including the independent source marker and
 * provider authorization) fence every page and the final result, so a source-only change refuses the whole input.
 */
object LibraryEffectiveGenreSearchInput {
    /** Read only the requested Library scope and fence all of its effective genre batches. */
    suspend fun read(context: Context, scope: LibraryBrowseScope,
        filter: LibraryPlatformFilter? = null,
        collection: LibraryCollectionSelector? = null): LibraryEffectiveGenreSearchRead {
        currentCoroutineContext().ensureActive()
        return try {
            val catalog = LibraryBrowseCatalog.open(context)
            try {
                val before = catalog.effectiveGenreStamp()
                if (before == null) refused()
                else when (val input = LibrarySearchInput.previews(context, scope, filter, collection)) {
                    is LibrarySearchRead.Refused -> LibraryEffectiveGenreSearchRead.Refused(input.reason)
                    is LibrarySearchRead.Ready -> complete(catalog, before, input)
                }
            } finally {
                catalog.close()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            refused()
        }
    }

    /** Actual complete unified membership and the same effective-genre fences; no fabricated local platform proof. */
    class UnifiedReady internal constructor(val summary: UnifiedLibrarySummary,
        val games: List<LibraryGamePreview>, val genres: Map<UUID, Set<String>>,
        val authority: LibraryEffectiveGenreAuthority, val resolutions: Map<UUID, GenreProvenance.Resolution>,
        private val offlineEvaluated: Boolean, private val evaluatedQuery: SearchQuery? = null,
        internal val displayedTitles: Map<String, String> = emptyMap()) {

        private val pool by lazy {
            SearchPool(games.map {
                SearchGame(it.gameId.toString(), it.title.orEmpty(), it.platformId.orEmpty(),
                    genreIds = genres.getValue(it.gameId),
                    alternateTitles = listOfNotNull(displayedTitles[it.gameId.toString()]))
            })
        }
        private val previews by lazy { games.associateBy { it.gameId.toString() } }

        /** Display labels add search aliases without changing membership, source filenames or genre evidence. */
        fun withDisplayedTitles(titles: Map<String, String>): UnifiedReady =
            UnifiedReady(summary, games, genres, authority, resolutions, offlineEvaluated, evaluatedQuery,
                Collections.unmodifiableMap(HashMap(titles)))

        fun interpret(words: String): SearchQuery = SearchInterpreter.parse(words, pool)

        fun strongTitle(words: String): Boolean = SearchInterpreter.isStrongTitle(words, pool)

        /** A title lookup is separate from genre membership. Never assign genres based on a name. */
        suspend fun matchTyped(query: SearchQuery): UnifiedMatches {
            val original = match(query)
            val title = original.parsed.typedCategoryTitle(original.games.isEmpty()) {
                currentCoroutineContext().ensureActive()
                strongTitle(it)
            } ?: return original
            currentCoroutineContext().ensureActive()
            return results(title, categoryTitleFallback = true).takeIf { it.games.isNotEmpty() } ?: original
        }

        /** One result feeds the displayed cards and any later capture. Callers cannot supply a subset. */
        fun match(query: SearchQuery): UnifiedMatches = results(query, categoryTitleFallback = false)

        private fun results(query: SearchQuery, categoryTitleFallback: Boolean): UnifiedMatches {
            check(query.genreIds.isEmpty() || offlineEvaluated && (evaluatedQuery == null || evaluatedQuery == query))
            val frozen = query.frozen()
            val coverage = if (evaluatedQuery == null) verifiedCoverage(frozen) else GenreSearchCoverage.Coverage.NotAsked
            check(coverage != GenreSearchCoverage.Coverage.Unavailable)
            val matched = SearchMatcher.all(frozen, pool).map { previews.getValue(it.game.gameId) }
            return UnifiedMatches(summary, authority, frozen, Collections.unmodifiableList(matched), coverage,
                displayedTitles, categoryTitleFallback)
        }

        fun verifiedCoverage(query: SearchQuery): GenreSearchCoverage.Coverage {
            check(query.genreIds.isEmpty() || offlineEvaluated && evaluatedQuery == null)
            return EffectiveGenreCoverage.of(query, pool.games, resolutions)
        }

        internal fun genreScope(query: SearchQuery): Set<String> =
            SearchMatcher.all(query.copy(genreIds = emptySet()), pool).mapTo(HashSet()) { it.game.gameId }

        internal fun withoutOfflinePack(query: SearchQuery): UnifiedReady? =
            if (offlineEvaluated) null else UnifiedReady(summary, games, genres, authority, resolutions,
                offlineEvaluated = true, evaluatedQuery = query, displayedTitles = displayedTitles)

        internal fun offlineEvaluated(): UnifiedReady = if (offlineEvaluated) this else
            UnifiedReady(summary, games, genres, authority, resolutions, offlineEvaluated = true,
                displayedTitles = displayedTitles)
    }

    class UnifiedMatches internal constructor(val summary: UnifiedLibrarySummary,
        val authority: LibraryEffectiveGenreAuthority, val parsed: SearchQuery, val games: List<LibraryGamePreview>,
        val coverage: GenreSearchCoverage.Coverage,
        val displayedTitles: Map<String, String> = emptyMap(),
        val categoryTitleFallback: Boolean = false) {
        val dependsOnGenres: Boolean get() = categoryTitleFallback || parsed.genreIds.isNotEmpty()

        /** Only a completed, scoped result can issue a title query bound to an empty category check. */
        fun freezeCategoryTitle(scope: LibraryBrowseScope, filter: LibraryPlatformFilter?, localeTag: String,
            order: LibraryGameQuery.Order, collection: LibraryCollectionSelector?): LibraryGameQuery? {
            if (!categoryTitleFallback || games.isEmpty()) return null
            if (summary.stamp.pin.collection?.collectionId != collection?.collectionId) return null
            return try {
                if (summary.scope != LibraryPages.scope(scope) ||
                    summary.selection != LibraryPages.selection(filter)
                ) return null
                LibraryGameQuery.freezeCategoryTitle(scope, filter, localeTag, order, parsed, collection, authority)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

    /** Source labels and provider names, with optional displayed card titles attached by the app. */
    suspend fun readUnified(context: Context, scope: LibraryBrowseScope, filter: LibraryPlatformFilter? = null,
        collection: LibraryCollectionSelector? = null, includeOffline: Boolean = true): UnifiedReady? {
        val strict: suspend () -> UnifiedReady? = { readValidatedUnified(context, scope, filter, collection, includeOffline) }
        if (includeOffline || collection != null) return strict()
        if (scope == LibraryBrowseScope.LIBRARY_VISIBLE && filter == null) {
            return LibraryIndexedSearch.read(context, strict = strict)
        }
        val derivesFromVisible = scope == LibraryBrowseScope.LIBRARY_VISIBLE ||
            scope == LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE ||
            scope == LibraryBrowseScope.LIBRARY_UNAVAILABLE ||
            scope == LibraryBrowseScope.LIBRARY_UNRESOLVED
        if (!derivesFromVisible) return strict()
        val selection = try {
            LibraryPages.selection(filter)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val visible = LibraryIndexedSearch.read(context) {
            readValidatedUnified(context, LibraryBrowseScope.LIBRARY_VISIBLE, includeOffline = false)
        } ?: return strict()
        return filterVisible(visible, scope, selection)
    }

    /** Exact in-memory projection of a visible sub-scope or filter from the verified visible index. */
    private fun filterVisible(
        visible: UnifiedReady,
        scope: LibraryBrowseScope,
        selection: UnifiedLibrarySelection,
    ): UnifiedReady {
        val unifiedScope = LibraryPages.scope(scope)
        val filtered = visible.games.filter { game ->
            val inScope = when (scope) {
                LibraryBrowseScope.LIBRARY_VISIBLE -> true
                LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE -> game.favorite == true
                LibraryBrowseScope.LIBRARY_UNAVAILABLE -> game.hasCurrentLocalSource && game.unavailable
                LibraryBrowseScope.LIBRARY_UNRESOLVED -> game.hasCurrentLocalSource && game.platformId == null
                else -> false
            }
            val inSelection = when (selection) {
                UnifiedLibrarySelection.All -> true
                is UnifiedLibrarySelection.RetroPlatform -> game.hasCurrentLocalSource &&
                    game.platformId == selection.platformId
                UnifiedLibrarySelection.UnresolvedLocal -> game.hasCurrentLocalSource && game.platformId == null
                is UnifiedLibrarySelection.ProviderKind -> selection.kind in game.providerKinds
            }
            inScope && inSelection
        }
        val unavailable = filtered.count { it.hasCurrentLocalSource && it.unavailable }.toLong()
        val unresolvedLocal = filtered.count { it.hasCurrentLocalSource && it.platformId == null }.toLong()
        val summary = UnifiedLibrarySummary(
            visible.summary.stamp,
            selection,
            unifiedScope,
            UnifiedLibraryTotals(filtered.size.toLong(), unavailable, unresolvedLocal),
        )
        val keptIds = filtered.mapTo(HashSet(filtered.size)) { it.gameId }
        val genres = Collections.unmodifiableMap(visible.genres.filterKeys { it in keptIds })
        val resolutions = Collections.unmodifiableMap(visible.resolutions.filterKeys { it in keptIds })
        return UnifiedReady(
            summary,
            Collections.unmodifiableList(filtered),
            genres,
            visible.authority,
            resolutions,
            offlineEvaluated = false,
            evaluatedQuery = null,
            displayedTitles = visible.displayedTitles,
        )
    }

    /** Also used as the reference reader for device tests of the derived index. */
    internal suspend fun readValidatedUnified(context: Context, scope: LibraryBrowseScope, filter: LibraryPlatformFilter? = null,
        collection: LibraryCollectionSelector? = null, includeOffline: Boolean = true): UnifiedReady? {
        currentCoroutineContext().ensureActive()
        val catalog = LibraryBrowseCatalog.open(context)
        try {
            val before = catalog.effectiveGenreStamp() ?: return null
            val unified = if (includeOffline) UnifiedLibraryCatalog.open(context)
                else UnifiedLibraryCatalog.forSearch(context, before)
            try {
                var view = unified.first(LibraryPages.scope(scope), LibraryPages.selection(filter), collection = collection)
                val first = view as? UnifiedLibraryView.Page ?: return null
                val summary = first.summary
                if (summary.stamp.pin.currentSource.provider.storeRevision != before.user.revision ||
                    summary.stamp.pin.currentSource.provider.generation.toString() != before.user.generation) return null
                val games = ArrayList<LibraryGamePreview>()
                val genres = LinkedHashMap<UUID, Set<String>>()
                val resolutions = LinkedHashMap<UUID, GenreProvenance.Resolution>()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val page = view as? UnifiedLibraryView.Page ?: return null
                    if (!page.summary.stamp.sameView(summary.stamp) || page.summary.selection != summary.selection ||
                        page.summary.scope != summary.scope || page.summary.totals != summary.totals) return null
                    val previews = page.games.map { UnifiedLibraryCards.of(it).preview }
                    val pageGenres = if (includeOffline) {
                        val resolved = LinkedHashMap<UUID, GenreProvenance.Resolution>()
                        for (games in previews.chunked(EffectiveGenreSearch.MAX_GAMES)) {
                            val batch = catalog.effectiveGenres(before, games.map { it.effectiveGenreLookup() })
                                as? EffectiveGenreBatch.Ready ?: return null
                            if (batch.resolutions.keys != games.map { it.gameId }.toSet()) return null
                            resolved.putAll(batch.resolutions)
                        }
                        resolved
                    } else page.effectiveGenres
                    if (pageGenres == null || pageGenres.keys != previews.map { it.gameId }.toSet()) return null
                    for ((id, resolution) in pageGenres) {
                        val ids = matchable(resolution) ?: return null
                        if (resolutions.put(id, resolution) != null || genres.put(id, ids) != null) return null
                    }
                    games += previews
                    if (games.size.toLong() > summary.totals.games) return null
                    val next = page.nextToken ?: break
                    view = unified.next(next)
                }
                currentCoroutineContext().ensureActive()
                if (games.size.toLong() != summary.totals.games || catalog.effectiveGenreStamp() != before) return null
                return UnifiedReady(summary, Collections.unmodifiableList(games), Collections.unmodifiableMap(genres),
                    before.authority, Collections.unmodifiableMap(resolutions), offlineEvaluated = includeOffline)
            } finally { unified.close() }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { currentCoroutineContext().ensureActive(); return null }
        finally { catalog.close() }
    }

    /** An exact query can omit byte reads that cannot affect its matches. A full refresh supplies coverage. */
    suspend fun refreshOffline(context: Context, input: UnifiedReady, query: SearchQuery? = null): UnifiedReady? =
        OdinSearchProfile.run(if (query == null) "coverage" else "query-live") { refreshOfflineMeasured(context, input, query) }

    private suspend fun refreshOfflineMeasured(context: Context, input: UnifiedReady, query: SearchQuery?): UnifiedReady? {
        val requested = query?.frozen()
        val scope = requested?.let(input::genreScope)
        fun matches(ids: Set<String>) = requested != null && requested.genreIds.all { GenreWords.matches(it, ids) }
        val pack = VerifiedGenrePack.bundled(context)
        if (pack == null) {
            // An independently verified fallback can answer this query. Full coverage still needs pack verification.
            if (requested == null || authority(context) != input.authority) return null
            return input.withoutOfflinePack(requested)
        }
        val candidates = OdinSearchProfile.time("query.shortlist") { input.games.mapNotNull { game ->
            if (!game.hasCurrentLocalSource || game.unavailable) return@mapNotNull null
            val rows = pack.candidates(game.platformId, game.title)
            if (rows.isEmpty()) return@mapNotNull null
            // Still validate both stored rows. A current user decision wins without reading the ROM again.
            val resolved = input.resolutions.getValue(game.gameId) as? GenreProvenance.Resolution.Resolved
            val canAffectMatches = scope == null || (game.gameId.toString() in scope &&
                (matches(input.genres.getValue(game.gameId)) || rows.any { matches(it.genre.ids) }))
            val lookup = game.effectiveGenreLookup(includeOffline = canAffectMatches &&
                resolved?.provenance !is GenreProvenance.Provenance.User)
            lookup to if (lookup.genreHint != null) rows else emptyList()
        }
        }
        if (candidates.isEmpty()) return input.offlineEvaluated()
        val lookups = candidates.map { it.first }
        // Pack live reads into full pages when the entire query fits the existing budgets even if every row is tried.
        // Near a cap, retain encounter order so the verifier keeps its original admission decisions.
        val fits = requested != null &&
            candidates.sumOf { (_, rows) -> rows.size } <= VerifiedGenrePack.MAX_VERIFICATION_ATTEMPTS &&
            candidates.sumOf { (_, rows) -> rows.sumOf { it.identity.bytes.toLong() } } <=
            VerifiedGenrePack.MAX_VERIFICATION_BYTES
        val ordered = if (fits) lookups.sortedBy { it.genreHint == null } else lookups
        val catalog = LibraryBrowseCatalog.open(context)
        try {
            val stamp = catalog.effectiveGenreStamp()?.takeIf { it.authority == input.authority } ?: return null
            val genres = LinkedHashMap(input.genres)
            val resolutions = LinkedHashMap(input.resolutions)
            for (page in ordered.chunked(EffectiveGenreSearch.MAX_GAMES)) {
                currentCoroutineContext().ensureActive()
                val batch = OdinSearchProfile.time("query.batch") { catalog.effectiveGenres(stamp, page, parallelOffline = true) }
                    as? EffectiveGenreBatch.Ready ?: return null
                if (batch.resolutions.size != page.size) return null
                // If a stored fallback unexpectedly became a match under the same stamp, its ROM may displace it.
                // Refuse a query-specific read that did not obtain that proof.
                if (scope != null && page.any {
                        val current = batch.resolutions[it.gameId] as? GenreProvenance.Resolution.Resolved
                        it.genreHint == null && it.gameId.toString() in scope && current != null &&
                            current.provenance !is GenreProvenance.Provenance.User && matches(current.genreIds)
                    }) return null
                for ((id, resolution) in batch.resolutions) {
                    genres[id] = matchable(resolution) ?: return null
                    resolutions[id] = resolution
                }
            }
            if (catalog.effectiveGenreStamp() != stamp) return null
            return UnifiedReady(input.summary, input.games, Collections.unmodifiableMap(genres),
                input.authority, Collections.unmodifiableMap(resolutions), offlineEvaluated = true,
                  evaluatedQuery = requested, displayedTitles = input.displayedTitles)
        } finally { catalog.close() }
    }

    private fun SearchQuery.frozen(): SearchQuery =
        copy(platformIds = Collections.unmodifiableSet(LinkedHashSet(platformIds)),
            genreIds = Collections.unmodifiableSet(LinkedHashSet(genreIds)))

    /** Effective marker verification only; a missing/refused marker never means unchanged. */
    suspend fun authority(context: Context): LibraryEffectiveGenreAuthority? {
        currentCoroutineContext().ensureActive()
        try {
            val catalog = LibraryBrowseCatalog.open(context)
            try {
                val found = catalog.effectiveGenreAuthority()
                currentCoroutineContext().ensureActive()
                return found
            } finally { catalog.close() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            return null
        }
    }

    /**
     * One game's effective genre ids under the same policy as search (436, INV-776): a present user choice first, else
     * the exact offline genre fact, then the enabled ScreenScraper observation at the game's current link.
     * Empty means the user chose no genres or no observation exists. Null means the read failed. Read only.
     * The slot machine and the Game Details Genres panel use the same resolver as search.
     */
    suspend fun genresOf(context: Context, gameId: UUID, identityLinkRevision: Long): Set<String>? {
        currentCoroutineContext().ensureActive()
        val catalog = LibraryBrowseCatalog.open(context)
        try {
            return genresOf(catalog, gameId, identityLinkRevision, includeOffline = true)
        } finally {
            catalog.close()
        }
    }

    /** [genresOf] over an open [catalog]: one bounded batch of one game at a fresh stamp. */
    internal suspend fun genresOf(catalog: LibraryBrowseCatalog, gameId: UUID, identityLinkRevision: Long,
        includeOffline: Boolean = false): Set<String>? {
        val stamp = catalog.effectiveGenreStamp() ?: return null
        val hint = if (includeOffline) VerifiedGenreHint(resolveSource = true) else null
        val batch = catalog.effectiveGenres(stamp, listOf(UserGenreLookup(gameId, identityLinkRevision, hint)))
        return (batch as? EffectiveGenreBatch.Ready)?.resolutions?.get(gameId)?.let(::matchable)
    }

    /** Internal boundary observation is a test hook only; it grants no authority and replaces no final check. */
    internal suspend fun complete(catalog: LibraryBrowseCatalog, before: EffectiveGenreStamp,
        input: LibrarySearchRead.Ready<LibraryGamePreview>,
        boundary: suspend () -> Unit = {}): LibraryEffectiveGenreSearchRead {
        val genres = LinkedHashMap<UUID, Set<String>>()
        val resolutions = LinkedHashMap<UUID, GenreProvenance.Resolution>()
        for (start in input.games.indices step EffectiveGenreSearch.MAX_GAMES) {
            val page = input.games.subList(start, minOf(input.games.size, start + EffectiveGenreSearch.MAX_GAMES))
            currentCoroutineContext().ensureActive()
            val batch = catalog.effectiveGenres(before, page.map { it.effectiveGenreLookup() })
            val usable = batch is EffectiveGenreBatch.Ready && batch.resolutions.keys == page.map { it.gameId }.toSet() &&
                batch.resolutions.all { (id, resolution) ->
                    val ids = matchable(resolution)
                    ids != null && resolutions.put(id, resolution) == null && genres.put(id, ids) == null
                }
            if (!usable) return refused()
            boundary()
        }
        currentCoroutineContext().ensureActive()
        return if (catalog.effectiveGenreStamp() != before) refused()
        else LibraryEffectiveGenreSearchRead.Ready(input, Collections.unmodifiableMap(genres), before.authority,
            Collections.unmodifiableMap(resolutions))
    }

    /** Resolved genres, or empty for unknown; null (refusing the whole input) for any other resolution. */
    private fun matchable(resolution: GenreProvenance.Resolution): Set<String>? = when (resolution) {
        is GenreProvenance.Resolution.Resolved -> resolution.genreIds
        GenreProvenance.Resolution.None -> Collections.emptySet()
        is GenreProvenance.Resolution.Unavailable -> null
    }

    private fun refused() = LibraryEffectiveGenreSearchRead.Refused(LibraryPlatformRefusal.UNAVAILABLE)
}
