/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import com.goldenageretro.persistence.LibraryBrowseSummary
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryGamePreview
import java.util.UUID

/**
 * The Library grid's pages for one browse occurrence at a time: the games read so far, the next page's token, whether
 * a read is running or has failed, the page summary, and the reload at which no library had ever been built.
 * Every value belongs to the occurrence it was read for ([owner], compared by identity); a newer occurrence sees
 * nothing old until its own read fills it (baseline 245 C1). Its fields are Compose state, so reading them in
 * composition recomposes.
 */
internal class LibraryBrowsePages<V : Any> {
    /** What a read's answer did, for the caller to act on. */
    enum class Accepted {
        /** For an occurrence that is no longer the held one: nothing changed. */
        Ignored,
        /** A page's games were added. */
        Added,
        /** The letter asked for has no games here: nothing was added, and the caller drops the letter. */
        LetterMissing,
        /** The page was for another collection than the one in force: the list stops, failed. */
        CollectionRefused,
        /** No page: the list ends, failed unless the library was never built. */
        Ended,
    }

    /** The games read so far for [owner]. */
    val games = mutableStateListOf<LibraryGamePreview>()

    /** The next page's token, or null when the list is complete, failed or not yet read. */
    var next by mutableStateOf<UUID?>(null)
        private set

    /** Whether a page read is running. */
    var loading by mutableStateOf(false)

    /** Whether the last page read failed; the list then waits for Retry. */
    var failed by mutableStateOf(false)

    /** The occurrence the held games were read for, or null when none is held. */
    var owner by mutableStateOf<V?>(null, referentialEqualityPolicy())
        private set

    private var retried by mutableStateOf<V?>(null, referentialEqualityPolicy())

    /** A stale continuation closes its session, even when only historical output changed. */
    fun retriedFor(view: V): Boolean = retried === view

    /** Retire the old prefix and token together. Only an explicit new browse can earn another restart. */
    fun retryContinuation(answer: LibraryBrowseView, into: V, token: UUID): Boolean {
        if (answer != LibraryBrowseView.Changed || !holds(into) || next != token ||
            !loading || failed || retriedFor(into)) return false
        retried = into
        begin(into)
        return true
    }

    /**
     * The reload at which the read found no library ever built (no published view, before the first scan), or null
     * (baseline 560). A finished scan advances the reload, so this never outlives the first publication.
     */
    var neverBuiltAt by mutableStateOf<Int?>(null)
        private set

    /** Keep the count and batch capture proof from the same accepted page. */
    private data class Scoped<V>(val occurrence: V, val summary: LibraryBrowseSummary)

    private var scoped by mutableStateOf<Scoped<V>?>(null)

    /** Starts holding [into]: everything read for the occurrence before it is dropped. */
    fun begin(into: V) {
        if (!retriedFor(into)) retried = null
        games.clear(); next = null; failed = false; scoped = null
        owner = into
    }

    /** Holds no occurrence, so nothing read before is shown or used until the next [begin]. */
    fun release() {
        owner = null
        scoped = null
    }

    /** Whether [view] is the occurrence held now. */
    fun holds(view: V): Boolean = owner === view

    /** The games to show for [view]: the held ones while it is the held occurrence, else none. */
    fun shown(view: V): List<LibraryGamePreview> = if (holds(view)) games else emptyList()

    /** Whether [view]'s list is still loading: always, until its own read has begun. */
    fun loadingFor(view: V): Boolean = !holds(view) || loading

    /** Whether [view]'s own read failed. */
    fun failedFor(view: V): Boolean = holds(view) && failed

    /** A retry can retire the page even though the same [view] still owns the replacement read. */
    fun summaryFor(view: V): LibraryBrowseSummary? =
        scoped?.takeIf { it.occurrence === view && holds(view) }?.summary

    /** [view]'s count from its own page summary, or null while that is unread. */
    fun countFor(view: V): Long? = summaryFor(view)?.visibleCount

    /**
     * Takes a read's [answer] for [into], read at [reload], when [into] is still the held occurrence. [admits] says
     * whether a page's summary belongs to the collection in force.
     */
    fun accept(answer: LibraryBrowseView, into: V, reload: Int, admits: (LibraryBrowseSummary) -> Boolean): Accepted {
        if (owner !== into) return Accepted.Ignored
        neverBuiltAt = reload.takeIf { answer == LibraryBrowseView.NoView }
        return when (answer) {
            is LibraryBrowseView.Page -> when {
                !admits(answer.summary) -> {
                    failed = true; next = null
                    Accepted.CollectionRefused
                }
                !answer.letterFound -> Accepted.LetterMissing
                else -> {
                    scoped = Scoped(into, answer.summary)
                    games += answer.games
                    next = answer.nextToken
                    Accepted.Added
                }
            }
            else -> {
                next = null; failed = answer != LibraryBrowseView.NoView
                Accepted.Ended
            }
        }
    }
}
