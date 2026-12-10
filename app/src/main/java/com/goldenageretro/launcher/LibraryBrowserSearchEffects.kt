/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.goldenageretro.persistence.GenreSearchCoverage
import com.goldenageretro.persistence.LibraryBackgroundWork
import com.goldenageretro.persistence.LibraryEffectiveGenreAuthority
import com.goldenageretro.persistence.LibraryEffectiveGenreSearchInput
import com.goldenageretro.persistence.LibraryPlatformRead
import com.goldenageretro.persistence.LibrarySearchInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Runs the Library's asynchronous game search for [queryOccurrence] against the prepared search [pools],
 * enforcing filter-turn ownership, collection fencing, empty-library detection, and bounded genre-authority retries.
 */
@Composable
internal fun rememberLibrarySearchedQuery(
    context: Context,
    queryOccurrence: QueryOccurrence,
    words: String,
    searchWords: LibrarySearchWords,
    exclusions: Set<String>?,
    choiceView: PlatformLibraryView,
    ordinary: Boolean,
    liveHiddenRead: () -> LibraryRead<Long>,
    pages: LibraryBrowsePages<BrowseView>,
    pools: OwnedPreparation<Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>, ShelfSearch>,
    poolKey: (PlatformLibraryView, Int, Int) -> Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>,
    poolRead: (PlatformLibraryView, String, Long) -> suspend () -> ShelfSearch,
    filterTurn: () -> Int,
    collectionFence: LibraryCollectionInputFence?,
    onCollectionRefused: () -> Unit,
    genreRetryGuard: GenreRetryGuard,
    onPreparedGenreAuthority: (LibraryEffectiveGenreAuthority) -> Unit,
    onGenreRetryPending: () -> Unit,
): LibraryQuery? {
    val searched by produceState<LibraryQuery?>(null, queryOccurrence) {
        val asked = queryOccurrence
        val sought = asked.context
        val turn = filterTurn()
        if (sought.words.isEmpty()) { value = null; return@produceState }
        SearchStabilityTrace.record {
            "request_start request=${asked.traceId} previous=${value?.javaClass?.simpleName} " +
                "reload=${sought.reload} genres=${sought.genres}"
        }
        value = LibraryQuery.Loading(asked)
        if (BuildConfig.DEBUG) FilterVerificationProbe.current?.awaitQuery()
        if (!searchWords.searchesAtOnce(words)) delay(SEARCH_SETTLE_MS)
        if (exclusions == null) return@produceState
        SearchStabilityTrace.profile("await pool")
        val key = poolKey(choiceView, sought.reload, sought.genres)
        SearchStabilityTrace.record { "pool_await request=${asked.traceId} previous=${pools.stateFor(key)}" }
        val pool = try {
            pools.await(key, poolRead(choiceView, "query", asked.traceId))
        } catch (cancelled: CancellationException) {
            SearchStabilityTrace.record { "request_cancelled request=${asked.traceId} stage=await-pool" }
            throw cancelled
        }
        SearchStabilityTrace.profile("pool ready")
        val noGames = pool != null && pool.empty && ordinary && sought.platform == null &&
            liveHiddenRead().readyFor(sought.reload) == 0L
        if ((pool == null && pages.neverBuiltAt == sought.reload) || noGames) {
            ensureActive()
            if (filterTurn() == turn) value = LibraryQuery.NoLibrary(asked)
            return@produceState
        }
        val evaluation = pool?.evaluate(context, sought.words)
        val matches = evaluation?.matches
        val needsGenreMatch = evaluation?.needsGenreMatch == true
        val currentGenres = evaluation?.currentGenres
        val verifiedGenres = evaluation?.verifiedGenres == true
        ensureActive()
        if (filterTurn() != turn) return@produceState
        if (matches != null && collectionFence != null && !collectionFence.admit(matches.summary.stamp.collection)) {
            if (collectionFence.invalidate()) onCollectionRefused()
            return@produceState
        }
        if (pool != null && verifiedGenres) {
            if (needsGenreMatch) {
                onPreparedGenreAuthority(pool.authority)
                genreRetryGuard.reset()
            }
        } else if (pool != null && currentGenres != null) {
            if (genreRetryGuard.recordMismatch(sought)) {
                onGenreRetryPending()
                SearchStabilityTrace.record { "request_retry request=${asked.traceId} reason=genre-authority-changed" }
                return@produceState
            }
            genreRetryGuard.reset()
            SearchStabilityTrace.record {
                "request_retry_exhausted request=${asked.traceId} reason=genre-authority-churn"
            }
        }
        SearchStabilityTrace.profile("publish query")
        SearchStabilityTrace.record {
            "request_finish request=${asked.traceId} pool=${pool?.traceId} ready=${matches != null && verifiedGenres}"
        }
        value = matches?.takeIf { verifiedGenres }?.let {
            LibraryQuery.Ready(asked, it.games, it.parsed, null, it.coverage, it.authority, it.summary, it)
        } ?: LibraryQuery.Unavailable(asked)
    }
    return searched
}

/**
 * Refreshes offline genre-coverage counts for an active genre query after a short settle delay,
 * returning the verified count paired with the [QueryOccurrence] that owns it.
 */
@Composable
internal fun rememberLibraryGenreCoverageCount(
    context: Context,
    genreSearch: LibraryQuery.Ready?,
    started: Boolean,
    choiceView: PlatformLibraryView,
    reload: Int,
    genreReload: Int,
    selectionRead: Int,
    artRevision: Long,
    pools: OwnedPreparation<Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>, ShelfSearch>,
    poolKey: (PlatformLibraryView) -> Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>,
    poolRead: (PlatformLibraryView, String, Long) -> suspend () -> ShelfSearch,
    filterTurn: () -> Int,
    liveChoice: () -> PlatformLibraryView,
): Pair<QueryOccurrence, GenreSearchCoverage.Coverage.Counted>? {
    var lastGenreCoverage by remember(choiceView, reload, genreReload, selectionRead, artRevision) {
        mutableStateOf<LibraryEffectiveGenreSearchInput.UnifiedReady?>(null)
    }
    LaunchedEffect(genreSearch?.occurrence, started, lastGenreCoverage) {
        val asked = genreSearch ?: return@LaunchedEffect
        if (!started || asked.genres is GenreSearchCoverage.Coverage.Counted ||
            lastGenreCoverage?.summary === asked.unified
        ) return@LaunchedEffect
        val key = poolKey(choiceView)
        val turn = filterTurn()
        delay(GENRE_COVERAGE_SETTLE_MS)
        val pool = pools.await(key, poolRead(choiceView, "genre-coverage", asked.occurrence.traceId))
            ?: return@LaunchedEffect
        if (pool.input.summary !== asked.unified) return@LaunchedEffect
        val verified = resultOrNull {
            LibraryBackgroundWork.run {
                withContext(Dispatchers.IO) {
                    checkNotNull(LibraryEffectiveGenreSearchInput.refreshOffline(context, pool.input))
                }
            }
        }
        ensureActive()
        if (verified != null && turn == filterTurn() && poolKey(liveChoice()) == key) lastGenreCoverage = verified
    }
    val lastCount by produceState<Pair<QueryOccurrence, GenreSearchCoverage.Coverage.Counted>?>(
        null, lastGenreCoverage, genreSearch?.occurrence,
    ) {
        val asked = genreSearch ?: return@produceState
        val snapshot = lastGenreCoverage?.takeIf {
            it.summary === asked.unified && it.authority == asked.genreAuthority
        } ?: return@produceState
        val count = withContext(Dispatchers.Default) {
            snapshot.verifiedCoverage(checkNotNull(asked.parsed)) as? GenreSearchCoverage.Coverage.Counted
        }
        value = count?.let { asked.occurrence to it }
    }
    return lastCount
}

/** Observes genre-authority changes, collection-fence invalidations, and idle search-pool prewarming. */
@Composable
internal fun LibraryObserverAndPrewarmEffects(
    context: Context,
    changes: LibraryChangeWatch,
    choiceView: PlatformLibraryView,
    reload: Int,
    genreReload: Int,
    gameScopeOwner: GameScopeToken,
    started: Boolean,
    liveStartedFlag: () -> Boolean,
    liveReload: () -> Int,
    liveGenreReload: () -> Int,
    liveGameScopeOwner: () -> GameScopeToken,
    liveChoice: () -> PlatformLibraryView,
    liveResourceOnly: () -> Boolean,
    liveWords: () -> String,
    preparedGenreAuthority: () -> LibraryEffectiveGenreAuthority?,
    onPreparedGenreAuthority: (LibraryEffectiveGenreAuthority) -> Unit,
    onGenreRefreshPending: () -> Unit,
    genreRefreshPending: Boolean,
    genreRetryPending: Boolean,
    genreRefreshDeferred: Boolean,
    onApplyGenreRefresh: () -> Unit,
    pools: OwnedPreparation<Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>, ShelfSearch>,
    warmKey: Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>,
    canWarmSearch: Boolean,
    poolKey: (PlatformLibraryView) -> Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>,
    poolRead: (PlatformLibraryView, String, Long) -> suspend () -> ShelfSearch,
    holdsBrowseView: () -> Boolean,
    lettersShown: () -> Boolean,
    collectionFence: LibraryCollectionInputFence?,
    onLibraryChanged: () -> Unit,
) {
    LaunchedEffect(changes.asks, changes.started, changes.observeFailed, choiceView, reload, gameScopeOwner) {
        val asked = changes.asks
        val owner = changes.owner
        val at = choiceView
        val load = reload
        val version = genreReload
        val watchScope = gameScopeOwner
        fun current() = changes.owner === owner && changes.asks == asked && changes.started && liveStartedFlag() &&
            liveGameScopeOwner() === watchScope && liveChoice() == at && liveReload() == load &&
            liveGenreReload() == version && !liveResourceOnly()
        if (asked == 0 || !current()) return@LaunchedEffect
        val authority = if (changes.observeFailed) null else resultOrNull {
            LibraryBackgroundWork.run {
                withContext(Dispatchers.IO) { checkNotNull(LibraryEffectiveGenreSearchInput.authority(context)) }
            }
        }
        if (!current()) return@LaunchedEffect
        val prior = preparedGenreAuthority()
        if (authority == null || prior != null && prior != authority) onGenreRefreshPending()
        else onPreparedGenreAuthority(authority)
    }
    LaunchedEffect(genreRefreshPending, genreRetryPending, genreRefreshDeferred, started) {
        if ((!genreRefreshPending && !genreRetryPending) || genreRefreshDeferred || !started) return@LaunchedEffect
        onApplyGenreRefresh()
    }
    LaunchedEffect(pools, warmKey, canWarmSearch) {
        if (!canWarmSearch || !liveStartedFlag() || liveResourceOnly() || liveWords().isNotBlank() ||
            poolKey(liveChoice()) != warmKey || !holdsBrowseView()
        ) return@LaunchedEffect
        try {
            pools.await(warmKey, poolRead(ALL_VIEW, "idle-prewarm", 0L))
        } finally {
            if (liveResourceOnly() || (!liveStartedFlag() && liveWords().isBlank() && !lettersShown())) {
                pools.retire(warmKey)
            }
        }
    }
    LaunchedEffect(changes.asks, changes.started, changes.observeFailed, choiceView, reload, gameScopeOwner) {
        val fence = collectionFence ?: return@LaunchedEffect
        val asked = changes.asks
        val owner = changes.owner
        val at = choiceView
        val load = reload
        val watchScope = gameScopeOwner
        fun current() = changes.owner === owner && changes.asks == asked && changes.started && liveStartedFlag() &&
            liveGameScopeOwner() === watchScope && liveChoice() == at && liveReload() == load && !liveResourceOnly()
        if (asked == 0 || !current()) return@LaunchedEffect
        if (changes.observeFailed) {
            if (fence.invalidate()) onLibraryChanged()
            return@LaunchedEffect
        }
        val read = resultOrNull {
            LibraryBackgroundWork.run {
                withContext(Dispatchers.IO) {
                    LibrarySearchInput.platforms(context, at.scope, at.filter, at.collection)
                }
            }
        }
        if (!current()) return@LaunchedEffect
        if (fence.observe((read as? LibraryPlatformRead.Ready)?.collection)) onLibraryChanged()
    }
}

/** Creates a traced search-pool reader closure for [at] and retires the owned key on disposal. */
internal fun createLibraryPoolReader(
    context: Context,
    at: PlatformLibraryView,
    operation: String = "selection",
    request: Long = 0L,
): suspend () -> ShelfSearch = {
    val id = SearchStabilityTrace.id()
    SearchStabilityTrace.record {
        "pool_start component=LibraryBrowser operation=$operation request=$request pool=$id"
    }
    try {
        val input = LibraryBackgroundWork.run { readSearchView(context, at) }
        SearchStabilityTrace.record {
            "pool_complete pool=$id generation=${input.authority.generation} " +
                "head=${input.summary.stamp.indexId}"
        }
        ShelfSearch(input, id)
    } catch (cancelled: CancellationException) {
        SearchStabilityTrace.record { "pool_cancelled pool=$id request=$request" }
        throw cancelled
    }
}

/** Retires the current search-pool key when view/reload/art revision changes or leaves composition. */
@Composable
internal fun LibraryPoolLifecycleEffect(
    pools: OwnedPreparation<Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>, ShelfSearch>,
    owned: Triple<PlatformLibraryView, Triple<Int, Int, Long>, Int>,
) {
    DisposableEffect(pools, owned) {
        onDispose {
            SearchStabilityTrace.record {
                "pool_retired reason=pool-key-disposed reload=${owned.second.first} genres=${owned.third} " +
                    "previous=${pools.stateFor(owned)}"
            }
            pools.retire(owned)
        }
    }
}
