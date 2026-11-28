/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID

/**
 * The published state one bounded read was taken at (baseline 192): browse head, build, source and choice epoch. Folder
 * ticks have no revision, so an equal stamp never proves unchanged tick membership (D-192-1); compare the ids too.
 */
data class LibraryReadStamp(val browseId: UUID, val browseHeadRevision: Long, val sourceBuildId: UUID,
    val sourceHeadRevision: Long, val userStateEpoch: Long, val aliasClock: Long = 0L)

/** Which bounded set was larger than its limit. */
enum class LibraryBoundedSet { EXCLUDED, SHOWN }

/**
 * One single-use bounded read, taken in one store transaction (baseline 192). A set larger than its limit is refused
 * whole, never truncated; any other case keeps nothing.
 */
sealed interface LibraryBoundedRead {
    /**
     * Every out-of-view game of the shown list: from a removed folder or an unticked subfolder, with the scope
     * [authority] it was read under (baseline 193).
     */
    data class Excluded(val stamp: LibraryReadStamp, val ids: Set<UUID>,
        val authority: LibraryScopeAuthority) : LibraryBoundedRead
    /**
     * Every not-hidden game that is not out of view, in title order, the out-of-view ids it was filtered by, and the
     * scope [authority] a checked hide of these games must still hold (baseline 193).
     */
    data class Shown(val stamp: LibraryReadStamp, val games: List<LibraryGamePreview>,
        val excluded: Set<UUID>, val authority: LibraryScopeAuthority) : LibraryBoundedRead
    /** More than [limit] games are in [set]; none are kept. */
    data class TooMany(val stamp: LibraryReadStamp, val set: LibraryBoundedSet, val limit: Int) : LibraryBoundedRead
    /** A limit was outside 0..[MAX_IDS]; nothing was read and the session is unused. */
    data object InvalidArgument : LibraryBoundedRead
    /** No published browse generation exists. */
    data object NoView : LibraryBoundedRead
    /** The published generation uses a different locale or sort version. */
    data object LocaleChanged : LibraryBoundedRead
    /** Stored rows, ids, source or counts failed validation. */
    data object InvalidView : LibraryBoundedRead
    /** The process-owned durable store generation changed. */
    data object StoreChanged : LibraryBoundedRead
    /** The durable store could not be read. */
    data object Unavailable : LibraryBoundedRead
    /** The caller cancelled this read. */
    data object Cancelled : LibraryBoundedRead
    /** A read already owns this session. */
    data object Busy : LibraryBoundedRead
    /** This single-use session has finished or was closed. */
    data object Closed : LibraryBoundedRead
    /** The membership authority is missing, altered or malformed (baseline 193); nothing was selected. */
    data object ScopeAuthorityUnavailable : LibraryBoundedRead
    /** The membership clock is at its last value (baseline 193); no authority is issued. */
    data object ScopeAuthorityExhausted : LibraryBoundedRead

    /** The bounded reads' shared limit. */
    companion object {
        /** The largest limit any bounded read accepts. */
        const val MAX_IDS = 10_000
    }
}

/**
 * The out-of-view game ids within [limit] (0..[LibraryBoundedRead.MAX_IDS]): complete, or refused whole as
 * [LibraryBoundedRead.TooMany] (baseline 192). Uses this catalog's single-use session.
 */
suspend fun LibraryBrowseCatalog.excludedGames(limit: Int): LibraryBoundedRead = reader.excluded(limit)

/**
 * The games the Library shows (not hidden, not out of view) within [shownLimit], filtered by at most [excludedLimit]
 * out-of-view ids read in the same snapshot (baseline 192). Uses this catalog's single-use session.
 */
suspend fun LibraryBrowseCatalog.shownGames(shownLimit: Int, excludedLimit: Int): LibraryBoundedRead =
    reader.shown(shownLimit,excludedLimit)

/** The app-facing preview of one validated card; shared by paged and bounded reads. */
internal fun LibraryBrowseCard.preview(): LibraryGamePreview = LibraryGamePreview(gameId,platformId,displayTitle,
    if(titleOrigin=="source-label") LibraryTitleSource.SOURCE_LABEL else LibraryTitleSource.UNKNOWN,
    unavailable,favorite,hidden,favoriteRevision,hiddenRevision,identityLinkRevision,editable)

/** A paged-read refusal as a bounded-read outcome; a page or token change cannot arise in a bounded read. */
internal fun LibraryBrowseRead.asBounded(): LibraryBoundedRead = when(this) {
    LibraryBrowseRead.NoView -> LibraryBoundedRead.NoView
    LibraryBrowseRead.LocaleChanged -> LibraryBoundedRead.LocaleChanged
    LibraryBrowseRead.StoreChanged -> LibraryBoundedRead.StoreChanged
    LibraryBrowseRead.Unavailable -> LibraryBoundedRead.Unavailable
    LibraryBrowseRead.Cancelled -> LibraryBoundedRead.Cancelled
    LibraryBrowseRead.Busy -> LibraryBoundedRead.Busy
    LibraryBrowseRead.Closed -> LibraryBoundedRead.Closed
    else -> LibraryBoundedRead.InvalidView
}
