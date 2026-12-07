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
import com.goldenageretro.persistence.providers.GameProviderKind
import java.util.Locale
import java.util.UUID

/** A presentation identity, never proof that a game is currently accessible or launchable. */
data class LibraryGamePreview(val gameId: UUID, val platformId: String?, val title: String?,
    val titleSource: LibraryTitleSource, val unavailable: Boolean, val favorite: Boolean?,
    val hidden: Boolean?, val favoriteRevision: Long, val hiddenRevision: Long,
    val identityLinkRevision: Long, val editable: Boolean,
    /** Source membership is presentation metadata, never launch authority. Local readers retain local defaults. */
    val hasCurrentLocalSource: Boolean = true, val providerKinds: List<GameProviderKind> = emptyList())

/** A source label is a file label, not an identified title. */
enum class LibraryTitleSource { SOURCE_LABEL, UNKNOWN }

/** Local-only membership and visibility; global Favorites may also contain catalog identities. */
/**
 * Local query scopes over one published browse generation.
 *
 * [LOCAL_HIDDEN] is what makes hiding reversible: without a way to list hidden games there is no
 * route back, so hiding would be a one-way trapdoor. [LIBRARY_UNAVAILABLE] and [LIBRARY_UNRESOLVED]
 * are attribute views over the visible Library, never over hidden games.
 */
enum class LibraryBrowseScope {
    SOURCE_ALL, LIBRARY_VISIBLE, LOCAL_FAVORITES, LOCAL_FAVORITES_VISIBLE,
    LOCAL_HIDDEN, LIBRARY_UNAVAILABLE, LIBRARY_UNRESOLVED,
}

/** Counts describe exactly this local query scope at one published browse generation and choice epoch. */
data class LibraryBrowseSummary(val browseId: UUID, val sourceBuildId: UUID, val completeScope: Boolean,
    val visibleCount: Long, val unavailableCount: Long, val unclassifiedCount: Long,
    val updatePending: Boolean, val userStateEpoch: Long, val platformId: String? = null,
    val scope: LibraryBrowseScope = LibraryBrowseScope.SOURCE_ALL,
    val collection: LibraryCollectionScopeProof? = null,
    /** Same-read unified authority, absent on historical local readers. */
    val unified: UnifiedLibrarySummary? = null)

/** A read outcome; no case grants provider access or launch authority. */
sealed interface LibraryBrowseView {
    /** One bounded title page with a private continuation token. */
    data class Page(val summary: LibraryBrowseSummary, val games: List<LibraryGamePreview>,
        val nextToken: UUID?, val letterFound: Boolean) : LibraryBrowseView
    /** No published browse generation exists. */
    data object NoView : LibraryBrowseView
    /** The published generation uses a different locale or sort version. */
    data object LocaleChanged : LibraryBrowseView
    /** Stored rows, source or counts failed validation. */
    data object InvalidView : LibraryBrowseView
    /** The process-owned durable store generation changed. */
    data object StoreChanged : LibraryBrowseView
    /** The durable store could not be read. */
    data object Unavailable : LibraryBrowseView
    /** The caller cancelled this read. */
    data object Cancelled : LibraryBrowseView
    /** A read already owns this session. */
    data object Busy : LibraryBrowseView
    /** This single-use session has finished or was closed. */
    data object Closed : LibraryBrowseView
    /** A continuation token did not match this session's pending page. */
    data object Changed : LibraryBrowseView
}

/** App-facing, read-only local-library session. Open a new session for a changed locale or ranking. */
class LibraryBrowseCatalog private constructor(internal val reader: LibraryBrowseReader, private val context: Context? = null) {
    /** Begin source title order at its first game, including known offline and currently hidden games. */
    suspend fun firstPage(): LibraryBrowseView = reader.begin().publicView()
    /** Begin an exact stable platform ID scope. An absent platform returns an empty page. */
    suspend fun firstPlatform(platformId: String): LibraryBrowseView = reader.beginPlatform(platformId).publicView()
    /** Seek the first title in one 0–9, A–Z or # group across unloaded rows. */
    suspend fun firstAt(letter: String): LibraryBrowseView = reader.beginAt(letter).publicView()
    /** Seek one alphabet group within the selected platform. */
    suspend fun firstAtPlatform(platformId: String, letter: String): LibraryBrowseView =
        reader.beginAtPlatform(platformId,letter).publicView()
    /** Start one local choice scope, with optional exact platform and whole-scope alphabet seek. */
    suspend fun firstFiltered(scope: LibraryBrowseScope, platformId: String? = null,
        letter: String? = null): LibraryBrowseView = reader.beginFiltered(scope,platformId,letter).publicView()
    /** Current folder/choice scope and exact nullable platform membership, with indexed paging and alphabet seek. */
    suspend fun firstScoped(scope: LibraryBrowseScope, filter: LibraryPlatformFilter? = null,
        letter: String? = null, collection: LibraryCollectionSelector? = null): LibraryBrowseView =
        reader.beginScoped(scope, filter, letter, collection).publicView()
    /** Consume the exact private token returned by the preceding page. */
    suspend fun next(token: UUID): LibraryBrowseView = reader.next(token).publicView()
    /** All currently visible games in one read-only WAL snapshot (bounded by [limit]). */
    suspend fun allVisible(limit: Int): LibraryBrowseView = reader.allVisible(limit).publicView()
    /** End the reader session; it does not close the process-shared durable store. */
    fun close() = reader.close()

    /** All platform metadata in one qualified choice/folder scope, bounded independently of game count (254). */
    suspend fun platforms(scope: LibraryBrowseScope = LibraryBrowseScope.LIBRARY_VISIBLE,
        filter: LibraryPlatformFilter? = null,
        collection: LibraryCollectionSelector? = null): LibraryPlatformRead = reader.platforms(scope, filter, collection)

    private fun LibraryBrowseRead.publicView(): LibraryBrowseView = when(this) {
        is LibraryBrowseRead.Page -> LibraryBrowseView.Page(
            LibraryBrowseSummary(snapshot.browseId,snapshot.sourceBuildId,snapshot.completeScope,
                snapshot.visibleCount,snapshot.unavailableCount,snapshot.unclassifiedCount,updatePending,
                snapshot.userStateEpoch,snapshot.platformId,snapshot.scope,snapshot.collection),
            cards.map { it.preview() },nextToken,letterFound)
        LibraryBrowseRead.NoView -> LibraryBrowseView.NoView
        LibraryBrowseRead.LocaleChanged -> LibraryBrowseView.LocaleChanged
        LibraryBrowseRead.InvalidView -> LibraryBrowseView.InvalidView
        LibraryBrowseRead.StoreChanged -> LibraryBrowseView.StoreChanged
        LibraryBrowseRead.Unavailable -> LibraryBrowseView.Unavailable
        LibraryBrowseRead.Cancelled -> LibraryBrowseView.Cancelled
        LibraryBrowseRead.Busy -> LibraryBrowseView.Busy
        LibraryBrowseRead.Closed -> LibraryBrowseView.Closed
        LibraryBrowseRead.Changed -> LibraryBrowseView.Changed
    }

    /** Games in the shown list whose folder has been removed since the last scan; they are not shown (see the reader). */
    suspend fun outOfViewGames(): Set<String> = reader.outOfViewGames()

    /** The store stamp a search read is fenced to (baseline 125). */
    internal suspend fun genreStamp(): UserGenreStamp = reader.genreStamp()

    internal suspend fun genreAuthority(): LibraryGenreAuthority? = reader.genreAuthority()

    /** One page's user genres at [stamp] (baseline 125). */
    internal suspend fun userGenres(stamp: UserGenreStamp, lookups: Collection<UserGenreLookup>): UserGenreBatch =
        reader.userGenres(stamp, lookups)

    /** The shared stamp and effective genre authority, read together (436). */
    internal suspend fun effectiveGenreStamp(): EffectiveGenreStamp? = reader.effectiveGenreStamp()

    internal suspend fun effectiveGenreAuthority(): LibraryEffectiveGenreAuthority? = reader.effectiveGenreAuthority()

    /** One page's effective genres at [stamp] (436). */
    private val verifiedGenres by lazy { context?.let(::VerifiedGenreRead) }

    internal suspend fun effectiveGenres(stamp: EffectiveGenreStamp, lookups: Collection<UserGenreLookup>,
        parallelOffline: Boolean = false):
        EffectiveGenreBatch {
        if (lookups.size > EffectiveGenreSearch.MAX_GAMES) return EffectiveGenreBatch.Invalid
        val bounded = lookups.asSequence().take(EffectiveGenreSearch.MAX_GAMES + 1).toList()
        if (bounded.size > EffectiveGenreSearch.MAX_GAMES || bounded.any { it.identityLinkRevision <= 0 } ||
            bounded.map { it.gameId }.toSet().size != bounded.size) return EffectiveGenreBatch.Invalid
        val verifier = if (bounded.any { it.genreHint != null }) verifiedGenres else null
        val proof = if (verifier == null) emptyMap()
            else verifier.observations(bounded, parallelOffline) ?: return EffectiveGenreBatch.Invalid
        return reader.effectiveGenres(stamp, bounded, proof)
    }

    /** Creates a session using the same app-private store as folder selection and foreground scans. */
    companion object {
        private const val STORE_NAME="goldenage-retro.db"
        /** The underlying durable store is process-shared with folder selection and foreground scanning. */
        suspend fun open(context: Context,
            localeTag: String=Locale.getDefault().toLanguageTag()): LibraryBrowseCatalog {
            val store=DurableStore.open(context.applicationContext,STORE_NAME)
            return LibraryBrowseCatalog(LibraryBrowseReader.forStore(store,localeTag), context.applicationContext)
        }
        internal suspend fun forTesting(store: DurableStore, localeTag: String): LibraryBrowseCatalog =
            LibraryBrowseCatalog(LibraryBrowseReader.forStore(store,localeTag))
    }
}
