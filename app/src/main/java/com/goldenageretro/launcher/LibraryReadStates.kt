/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.goldenageretro.persistence.LibraryEffectiveGenreSearchInput
import com.goldenageretro.persistence.LibraryGamePreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext

/**
 * One read of the Library's metadata for one context [key] (IMPLEMENTATION-BASELINE-245): still reading, read, or
 * unreadable. A failure is never a successful zero or an empty exclusion set; [last] is only the last value known,
 * for showing what was there while it is read again, never as a current count.
 */
internal sealed interface LibraryRead<out T : Any> {
    val key: Any
    val last: T?

    data class Loading<T : Any>(override val key: Any, override val last: T?) : LibraryRead<T>

    data class Ready<T : Any>(override val key: Any, val value: T) : LibraryRead<T> {
        override val last: T get() = value
    }

    data class Unavailable<T : Any>(override val key: Any, override val last: T?) : LibraryRead<T>
}

/** The value read for exactly [key], or null while it is being read, when it failed, or when it is an older read. */
internal fun <T : Any> LibraryRead<T>.readyFor(key: Any): T? = when (this) {
    is LibraryRead.Ready -> value.takeIf { this.key == key }
    else -> null
}

/** True only when the read for exactly [key] failed. */
internal fun LibraryRead<*>.failedFor(key: Any): Boolean = this is LibraryRead.Unavailable && this.key == key

/**
 * Reads [read] on the IO dispatcher for [key], publishing Loading and then Ready or Unavailable from the composition's
 * own coroutine, so Compose state is only written on the main thread. A new key starts a new read; the old one is
 * cancelled with its effect and cannot publish.
 */
@Composable
internal fun <T : Any> rememberLibraryRead(key: Any, read: suspend () -> T): State<LibraryRead<T>> =
    produceState<LibraryRead<T>>(LibraryRead.Loading(key, null), key) {
        val last = value.last
        value = LibraryRead.Loading(key, last)
        value = resultOrNull { withContext(Dispatchers.IO) { read() } }?.let { LibraryRead.Ready(key, it) }
            ?: LibraryRead.Unavailable(key, last)
    }

/**
 * [read]'s value, or null when it fails with an ordinary exception. Cancellation is rethrown first and an Error is never
 * caught (baseline 245), so a cancelled read is never turned into "unavailable" or an answer.
 */
internal suspend fun <T : Any> resultOrNull(read: suspend () -> T): T? = try {
    read()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

/** What a search is for: its trimmed [words], the [platform] row and the [reload] its exclusions were read at. */
internal data class LibraryQueryContext(val words: String, val platform: String?, val reload: Int, val genres: Int = 0)

/**
 * One occurrence of a search [context] (baseline 245 C1): a new one each time the context is replaced, also when the
 * same words come back (A, B, then A again), so an older search can never answer a later one. Compared by identity.
 */
internal class QueryOccurrence(val context: LibraryQueryContext) {
    val traceId = SearchStabilityTrace.id()
}

/** One search's outcome, always with the exact [occurrence] it answers (baseline 245). */
internal sealed interface LibraryQuery {
    val occurrence: QueryOccurrence
    val context: LibraryQueryContext get() = occurrence.context

    data class Loading(override val occurrence: QueryOccurrence) : LibraryQuery

    /** The search ran; [games] can truly be empty ("Nothing matches"). */
    data class Ready(override val occurrence: QueryOccurrence, val games: List<LibraryGamePreview>,
        val parsed: com.goldenageretro.persistence.SearchQuery? = null,
        val displayed: com.goldenageretro.persistence.LibraryPlatformRead.Ready? = null,
        val genres: com.goldenageretro.persistence.GenreSearchCoverage.Coverage =
            com.goldenageretro.persistence.GenreSearchCoverage.Coverage.NotAsked,
        val genreAuthority: com.goldenageretro.persistence.LibraryEffectiveGenreAuthority? = null,
        val unified: com.goldenageretro.persistence.UnifiedLibrarySummary? = null,
        val matches: LibraryEffectiveGenreSearchInput.UnifiedMatches? = null) : LibraryQuery {
        val dependsOnGenres: Boolean get() = matches?.dependsOnGenres ?: (parsed?.genreIds?.isNotEmpty() == true)
    }

    /** The library could not be read for this search: never "Nothing matches". */
    data class Unavailable(override val occurrence: QueryOccurrence) : LibraryQuery

    /**
     * No library has ever been built (the store has no published view, before the first scan): an empty library, said
     * as the empty Library says it, never a failure to read (baseline 560). No game can match, and no title can.
     */
    data class NoLibrary(override val occurrence: QueryOccurrence) : LibraryQuery
}

/**
 * The search outcome for the [current] occurrence: none without words; unavailable when the exclusions it must filter
 * by could not be read; the [produced] outcome only when it answers this very occurrence; otherwise still searching.
 * An older search cannot supply current results, counts or actions, even after the same words return (baseline 245 C1).
 * The proof-only picture is kept by the presentation layer and never enters this API.
 */
internal fun currentQuery(current: QueryOccurrence, exclusionsFailed: Boolean, produced: LibraryQuery?): LibraryQuery? =
    when {
        current.context.words.isEmpty() -> null
        exclusionsFailed -> LibraryQuery.Unavailable(current)
        produced?.occurrence === current -> produced
        else -> LibraryQuery.Loading(current)
    }

/**
 * Focus only. A proof refresh carries one game ID forward and cannot carry an answer or action authority.
 * The replacement search still has to pass [currentQuery].
 */
internal class ProofSearchFocus(val gameKey: String, val scope: Scope, val inputTurn: Long) {
    data class Scope(val query: LibraryQueryContext, val view: PlatformLibraryView, val owner: Any, val selectionRead: Int)

    fun holds(current: Scope, input: Long): Boolean = scope == current && inputTurn == input

    fun target(current: QueryOccurrence, result: LibraryQuery.Ready): String? =
        gameKey.takeIf { result.occurrence === current && current.context == scope.query &&
            result.games.any { game -> game.gameId.toString() == gameKey } }
}

/** Already rendered cover and labels. No game identity, media locator, result or input handler. */
internal data class ProofCardPicture(val title: String, val system: String, val cover: ImageBitmap?)

internal data class ProofCardPlacement(val picture: ProofCardPicture, val offset: IntOffset, val size: IntSize)

/** A render registration owned by one result occurrence. Its key is never copied into the retained picture. */
internal class ProofCardRender(val occurrence: QueryOccurrence) {
    var picture: ProofCardPicture? = null
}

internal class ProofSearchPreview(
    private val scope: ProofSearchFocus.Scope,
    private val letter: String?,
    private val inputTurn: Long,
    private val cards: List<ProofCardPlacement>,
) {
    fun pictureFor(current: ProofSearchFocus.Scope, currentLetter: String?, input: Long,
        query: LibraryQuery?, readHealthy: Boolean): List<ProofCardPlacement>? =
        cards.takeIf { readHealthy && current == scope && currentLetter == letter && input == inputTurn &&
            query is LibraryQuery.Loading && query.context == scope.query }
}

internal const val PROOF_PREVIEW_CARD_LIMIT = 8
internal const val PROOF_PREVIEW_MS = 8_000L

/**
 * Activity-level key gate active only while [ProofRefreshPicture] is displayed (GA-IND-002).
 * Retires the verifying picture on explicit controller/key input and consumes the dismissing press (including its
 * matching ACTION_UP) so the press cannot fire an unrelated control behind the retired grid. Volume, Home, Power and
 * cancelled keys are untouched; Back/B still propagates after retiring the preview.
 */
internal class ProofRefreshKeyGate {
    private var handler: (() -> Boolean)? = null
    private var consumedKeyCode: Int? = null

    fun bind(onRetire: () -> Boolean): () -> Unit {
        handler = onRetire
        return {
            if (handler === onRetire) {
                handler = null
            }
        }
    }

    fun onKey(action: Int, keyCode: Int, isCanceled: Boolean): Boolean {
        if (keyCode in SYSTEM_KEYS) return false
        if (action == android.view.KeyEvent.ACTION_UP) {
            if (consumedKeyCode == keyCode) {
                consumedKeyCode = null
                return true
            }
            return false
        }
        if (action != android.view.KeyEvent.ACTION_DOWN || isCanceled) return false
        consumedKeyCode = null
        val retired = handler?.invoke() == true
        if (!retired) return false
        if (keyCode == android.view.KeyEvent.KEYCODE_BACK || keyCode == android.view.KeyEvent.KEYCODE_BUTTON_B) {
            return false
        }
        consumedKeyCode = keyCode
        return true
    }

    private companion object {
        val SYSTEM_KEYS = setOf(
            android.view.KeyEvent.KEYCODE_VOLUME_UP,
            android.view.KeyEvent.KEYCODE_VOLUME_DOWN,
            android.view.KeyEvent.KEYCODE_VOLUME_MUTE,
            android.view.KeyEvent.KEYCODE_HOME,
            android.view.KeyEvent.KEYCODE_POWER,
        )
    }
}

/**
 * Policy for genre-authority refreshes (GA-FA-01, GA-FA-02):
 * - A Ready search that did not depend on genres must not be torn down or replaced with "Searching…"
 *   when only genre authority moves; defer the pool refresh until the query ends or becomes a genre query.
 * - Consecutive authority-change retries on the same logical query are strictly bounded so continuous churn settles
 *   to [LibraryQuery.Unavailable] (offering Retry) instead of looping forever.
 */
internal object GenreRefreshPolicy {
    const val MAX_CONSECUTIVE_RETRIES = 3

    fun shouldDeferInvalidation(genreInputOwned: Boolean, query: LibraryQuery?): Boolean =
        genreInputOwned || (query is LibraryQuery.Ready && !query.dependsOnGenres)

    /**
     * Background genre-authority hints (e.g. from concurrent ScreenScraper genre imports) must never cancel an
     * in-flight [LibraryQuery.Loading] search pool; only an explicit bounded genre-mismatch retry may refresh
     * immediately while Loading.
     */
    fun shouldDeferObserverInvalidation(
        genreInputOwned: Boolean,
        query: LibraryQuery?,
        retryRequested: Boolean,
    ): Boolean = when {
        retryRequested -> genreInputOwned
        query is LibraryQuery.Loading -> true
        else -> shouldDeferInvalidation(genreInputOwned, query)
    }

    fun requiresGenreAuthorityMatch(usesGenreWords: Boolean): Boolean = usesGenreWords
}

internal class GenreRetryGuard(private val maxRetries: Int = GenreRefreshPolicy.MAX_CONSECUTIVE_RETRIES) {
    private data class LogicalQuery(val words: String, val platform: String?, val reload: Int)

    private var active: LogicalQuery? = null
    private var retries = 0

    fun recordMismatch(context: LibraryQueryContext): Boolean {
        val logical = LogicalQuery(context.words, context.platform, context.reload)
        if (active != logical) {
            active = logical
            retries = 0
        }
        if (retries >= maxRetries) return false
        retries++
        return true
    }

    fun reset() {
        active = null
        retries = 0
    }
}

/**
 * One cached preparation, owned by one context [K] (baseline 245): the search pool, read once while a view is shown.
 * Main thread only. A different key cancels and retires the one held; [retire] does so when its context is replaced
 * or disposed. The read itself never touches this holder or Compose state, and never fails the page's scope: it ends
 * with its value, or null when it failed with an ordinary exception.
 */
internal class OwnedPreparation<K : Any, T : Any>(private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO) {
    private var heldKey: K? = null
    private var held: Deferred<T?>? = null

    /** The preparation for [key]: the one held for it, or a new one started with [read]. */
    fun prepare(key: K, read: suspend () -> T): Deferred<T?> {
        val current = held
        if (current != null && heldKey == key) return current
        retire()
        return scope.async(dispatcher) { resultOrNull(read) }.also { held = it; heldKey = key }
    }

    /**
     * The prepared value for [key], or null when its read failed. Only that failed preparation is evicted, and only
     * while it is still the one held, so a newer read is never cleared; the next request reads again.
     */
    suspend fun await(key: K, read: suspend () -> T): T? {
        val running = prepare(key, read)
        val prepared = running.await()
        if (prepared == null && held === running) {
            held = null
            heldKey = null
        }
        return prepared
    }

    fun stateFor(key: K): String {
        val current = held ?: return "empty"
        if (heldKey != key) return "different-key"
        return if (current.isCancelled) "cancelled" else if (current.isCompleted) "complete" else "building"
    }

    /** Cancels and forgets the preparation for [key], when it is the one held. */
    fun retire(key: K) {
        if (heldKey == key) retire()
    }

    private fun retire() {
        held?.cancel()
        held = null
        heldKey = null
    }
}
