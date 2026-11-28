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
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.excludedGames
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

/**
 * A bounded account of what the Library's store reads now (baselines 191, 191 C1 and 191 C2; INV-03/80/88/89/90/91/
 * 92), through the app's own read boundary, never the screen, and never written: the library's entry count and the
 * not-hidden scope's count (each from the reader's own validated first page), the not-hidden games paged from that
 * scope ([Paged]: at most [LIMIT] kept, plus at most one reader page held while it is cut), and the shelf's shown and
 * hidden counts.
 *
 * The out-of-view ids are read by the store's own bounded read (192), at most [LIMIT], and named by outcome
 * ("Excluded 3", "TooMany EXCLUDED 10000", "Unavailable", ...), never a truncated set. The parts are read in separate
 * sessions, never one snapshot; a read that is not a whole page is named ("Page then Changed", "InvalidView", ...),
 * never zero games; a cancellation is never caught.
 */
internal data class LibraryReadAccount(
    val entries: Long?,
    val entriesOutcome: String,
    val paged: Paged?,
    val outOfView: String,
    val shelfShown: Long?,
    val shelfHidden: Long?,
) {
    /** The not-hidden games read: a whole read, or a partial or over-budget one, by its named outcome. */
    data class Paged(val outcome: String, val count: Long?, val ids: List<String>, val over: Boolean) {
        /** Whole only when every page was read within the limit: its ids are then all the scope's not-hidden games. */
        val whole: Boolean get() = outcome == PAGE && !over
    }

    override fun toString() = "entries $entries ($entriesOutcome), not-hidden scope ${paged?.outcome} count " +
        "${paged?.count} kept ${paged?.ids?.size}${if (paged?.over == true) " (over $LIMIT)" else ""}, out of view " +
        "$outOfView, shelf shown $shelfShown, shelf hidden $shelfHidden (separate sessions, not one snapshot)"

    companion object {
        /** The most ids one account keeps; beyond it the account says so instead. */
        const val LIMIT = 10_000

        const val PAGE = "Page"

        /**
         * The not-hidden games of one paged read from [first] through [next], keeping at most [limit] ids (a page
         * crossing it keeps only the permitted part; the reader's page itself, at most 48 cards, is held while it is
         * cut) and naming the outcome: a first non-page outcome, "Page then" a later one (a partial read), or a whole
         * "Page". Nothing past [limit] is kept or read on.
         */
        suspend fun page(first: suspend () -> LibraryBrowseView, next: suspend (UUID) -> LibraryBrowseView,
            limit: Int): Paged {
            val start = first()
            val ids = mutableListOf<String>()
            var last: LibraryBrowseView = start
            var page = start as? LibraryBrowseView.Page
            var over = false
            while (page != null && !over) {
                val wanted = page.games.filter { it.hidden != true }.map { it.gameId.toString() }
                over = ids.size + wanted.size > limit
                ids += wanted.take(limit - ids.size)
                val token = page.nextToken
                if (over || token == null) {
                    page = null
                } else {
                    last = next(token)
                    page = last as? LibraryBrowseView.Page
                }
            }
            val outcome = when {
                start !is LibraryBrowseView.Page -> name(start)
                last !is LibraryBrowseView.Page -> "$PAGE then ${name(last)}"
                else -> PAGE
            }
            return Paged(outcome, (start as? LibraryBrowseView.Page)?.summary?.visibleCount, ids, over)
        }

        fun take(context: Context): LibraryReadAccount = runBlocking {
            val shelf = LibraryShelf.open(context)
            val shelfShown = known { shelf.platforms().first }
            val shelfHidden = known { shelf.hidden() }
            val (entriesOutcome, entries) = scopeCount(context, LibraryBrowseScope.SOURCE_ALL)
            val catalog = LibraryBrowseCatalog.open(context)
            val paged = try {
                page({ catalog.firstFiltered(LibraryBrowseScope.LIBRARY_VISIBLE) }, { catalog.next(it) }, LIMIT)
            } finally {
                catalog.close()
            }
            val outOfView = LibraryBrowseCatalog.open(context).let { session ->
                try {
                    boundedName(session.excludedGames(LIMIT))
                } finally {
                    session.close()
                }
            }
            LibraryReadAccount(entries, entriesOutcome, paged, outOfView, shelfShown, shelfHidden)
        }

        /** [block]'s value, or null when it could not be read; a cancellation is rethrown, never unknown. */
        private suspend fun <T> known(block: suspend () -> T): T? = try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

        /** A read outcome's own case name: Page, NoView, InvalidView, StoreChanged, and so on. */
        fun name(view: LibraryBrowseView): String = if (view is LibraryBrowseView.Page) PAGE else view.toString()
    }
}
