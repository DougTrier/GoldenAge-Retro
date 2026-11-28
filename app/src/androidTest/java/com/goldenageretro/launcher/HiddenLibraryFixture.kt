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
import com.goldenageretro.persistence.CheckedShelfWrite
import com.goldenageretro.persistence.LibraryBoundedRead
import com.goldenageretro.persistence.LibraryBrowseCatalog
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryBrowseView
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryScopeAuthority
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ShelfWrite
import com.goldenageretro.persistence.shownGames
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail

/**
 * Up to [limit] games of one browse [scope], read page by page through the store's own bounded pages (baseline
 * 179C1), or null as soon as more than [limit] arrive: nothing past the bound is read. A view that is not a page
 * (unavailable, changed, invalid) fails honestly; no view at all is an empty library. The session is always closed.
 */
internal fun boundedGames(context: Context, scope: LibraryBrowseScope, limit: Int): List<LibraryGamePreview>? =
    runBlocking {
        val catalog = LibraryBrowseCatalog.open(context)
        try {
            val games = mutableListOf<LibraryGamePreview>()
            var view = catalog.firstFiltered(scope)
            while (view is LibraryBrowseView.Page) {
                games += view.games
                if (games.size > limit) return@runBlocking null
                view = catalog.next(view.nextToken ?: return@runBlocking games)
            }
            if (view != LibraryBrowseView.NoView) fail("the $scope view could not be read: $view")
            emptyList()
        } finally {
            catalog.close()
        }
    }

/**
 * [parts] summed with overflow checked and narrowed exactly to an Int, or null when any is negative (an invalid count,
 * as a damaged journal could give) or they do not fit (191 C1/C2): never wrapped, narrowed or taken as zero.
 */
internal fun checkedCount(vararg parts: Long): Int? = if (parts.any { it < 0 }) null else try {
    Math.toIntExact(parts.fold(0L) { sum, part -> Math.addExact(sum, part) })
} catch (_: ArithmeticException) {
    null
}

/**
 * A browse [scope]'s own count and its read outcome's name (191 C1/C2), from the reader's validated first page (one
 * page at most is read): 0 for no published library, null for any outcome that is not a page.
 */
internal fun scopeCount(context: Context, scope: LibraryBrowseScope): Pair<String, Long?> = runBlocking {
    val catalog = LibraryBrowseCatalog.open(context)
    try {
        when (val view = catalog.firstFiltered(scope)) {
            is LibraryBrowseView.Page -> LibraryReadAccount.PAGE to view.summary.visibleCount
            LibraryBrowseView.NoView -> LibraryReadAccount.name(view) to 0L
            else -> LibraryReadAccount.name(view) to null
        }
    } finally {
        catalog.close()
    }
}

/** The most out-of-view ids the fixture reads (192), well within the store's own [LibraryBoundedRead.MAX_IDS]. */
internal const val EXCLUDED_LIMIT = 2_000

/** The reader's page: the most cards one bounded read holds while it filters (192). */
internal const val PAGE_CARDS = 48

/** The exact remaining blocker (192): ticks carry no revision, so no stamp fences tick membership across reads. */
internal const val D_192_1 = "D-192-1 (folder ticks carry no revision: tick membership is compared as ids, not fenced)"

/** One bounded read's own outcome (192): "Excluded 3", "Shown 6", "TooMany SHOWN 500", or the case's name. */
internal fun boundedName(read: LibraryBoundedRead): String = when (read) {
    is LibraryBoundedRead.Excluded -> "Excluded ${read.ids.size}"
    is LibraryBoundedRead.Shown -> "Shown ${read.games.size}"
    is LibraryBoundedRead.TooMany -> "TooMany ${read.set} ${read.limit}"
    else -> read.toString()
}

/**
 * The games the Library shows, within [shownLimit], and the out-of-view ids they were filtered by, within
 * [excludedLimit], read by the store in one snapshot (192); the session is always closed.
 */
internal fun shownRead(context: Context, shownLimit: Int, excludedLimit: Int): LibraryBoundedRead = runBlocking {
    val catalog = LibraryBrowseCatalog.open(context)
    try {
        catalog.shownGames(shownLimit, excludedLimit)
    } finally {
        catalog.close()
    }
}

/**
 * Whether two shown reads taken before any write agree (192): both complete, from the same source, at the same stamp,
 * with the same out-of-view ids and the same shown games in order. Ticks carry no revision in the stamp ([D_192_1]), so
 * the ids are compared rather than trusted to it; the scope authority (193) must also be the same. Null when they
 * agree; otherwise the refusal, by name. Agreement admits nothing by itself: each hide is checked by the store (193).
 */
internal fun samePlan(first: LibraryBoundedRead, second: LibraryBoundedRead): String? = when {
    first !is LibraryBoundedRead.Shown -> "the shown games read within the budget (${boundedName(first)})"
    second !is LibraryBoundedRead.Shown -> "the shown games read again within the budget (${boundedName(second)})"
    first.stamp.browseId != second.stamp.browseId || first.stamp.sourceBuildId != second.stamp.sourceBuildId ->
        "source mismatch between reads (${first.stamp} then ${second.stamp})"
    first.stamp != second.stamp -> "the head or choices changed between reads (${first.stamp} then ${second.stamp})"
    first.authority != second.authority ->
        "the scope authority changed between reads (${first.authority} then ${second.authority})"
    first.excluded != second.excluded -> "the out-of-view games changed between reads, $D_192_1"
    first.games.map { it.gameId } != second.games.map { it.gameId } -> "the shown games changed between reads"
    else -> null
}

/**
 * The hidden-library fixture's write-ahead journal (baseline 179C1): one append-only file of lines, each forced to the
 * device's storage before the write it announces. `PLAN <visible> <hiddenBefore>` opens a run; `ATTEMPT <gameId>`
 * precedes each hide whose outcome may never be confirmed; `OUTCOME <gameId> <result>` follows it; `UNRESOLVED` marks
 * a recovery that could not finish. It is deleted only after a recovery that resolved every attempt.
 */
internal class HiddenJournal(val file: File) {
    data class Plan(val visible: Long, val hiddenBefore: Long, val attempted: Set<UUID>)

    fun exists(): Boolean = file.exists()

    fun append(line: String) {
        file.parentFile?.mkdirs()
        FileOutputStream(file, true).use {
            it.write((line + "\n").toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
    }

    fun read(): Plan {
        val lines = file.readLines(Charsets.UTF_8)
        val plan = lines.firstOrNull()?.split(' ')
        assertTrue("the journal ${file.name} opens with its plan ($plan)", plan?.size == PLAN_FIELDS && plan[0] == PLAN)
        val attempted = lines.map { it.split(' ') }.filter { it[0] == ATTEMPT }.map { UUID.fromString(it[1]) }
        return Plan(checkNotNull(plan)[1].toLong(), plan[2].toLong(), attempted.toSet())
    }

    fun delete() = assertTrue("the resolved journal ${file.name} is removed", file.delete())

    companion object {
        const val PLAN = "PLAN"
        const val ATTEMPT = "ATTEMPT"
        const val OUTCOME = "OUTCOME"
        const val UNRESOLVED = "UNRESOLVED"
        private const val PLAN_FIELDS = 3

        /** The fixture's own journal: test-owned, beside no app content, in the app's no-backup storage. */
        fun standard(context: Context) = named(context, "hidden-179c1")

        /** A test-owned journal of its own [name], for a case that must not share the standard one. */
        fun named(context: Context, name: String) =
            HiddenJournal(File(context.noBackupFilesDir, "instrumentation/$name.journal"))
    }
}

/**
 * Hides every game the library shows, through the store's own revision-checked writes, and shows again exactly the
 * games it changed (baseline 179C1). The library is read in bounded pages and refused above [bound] before any write;
 * each write is journalled before it is tried, so [restore] (in `finally`) or a later fixture's recovery can put back
 * exactly the owned changes after a failure or an interrupted process. Nothing is reset, cleared or seeded.
 * [asWritten] is what the store is asked to write for a game: the game itself, except in a case that needs a write the
 * store genuinely refuses; [scoped] likewise is the scope authority the store is asked to hold (193).
 *
 * 193: each hide is the store's checked hide, admitted only while the selection's scope authority (membership, browse
 * head and store generation) is unchanged, checked inside the same write transaction as the hide itself; a change at
 * any point before or between the hides is refused by name before that hide writes. Recovery is unchanged.
 */
internal class OwnedHiddenLibrary(
    private val context: Context,
    private val bound: Int = MAX_GAMES,
    val journal: HiddenJournal = HiddenJournal.standard(context),
    private val excludedLimit: Int = EXCLUDED_LIMIT,
) {
    fun hideAll(scoped: (LibraryScopeAuthority) -> LibraryScopeAuthority = { it },
        asWritten: (LibraryGamePreview) -> LibraryGamePreview = { it }) {
        if (journal.exists()) restore()
        val shelf = LibraryShelf.open(context)
        val visibleCount = runBlocking { shelf.platforms().first }
        assertTrue("prerequisite: the library has games to hide ($visibleCount)", visibleCount > 0L)
        assertTrue("prerequisite: at most $bound games to hide ($visibleCount)", visibleCount <= bound)
        // 192: the shown games and the out-of-view ids they leave out are read by the store in one bounded snapshot,
        // twice before any write, and must agree (D-192-1); the whole budget is checked before the first read.
        val budget = checkedCount(excludedLimit.toLong(), bound.toLong(), PAGE_CARDS.toLong())
        assertTrue("prerequisite: the read budget is valid ($excludedLimit out of view + $bound shown + one " +
            "$PAGE_CARDS-card page = $budget)", budget != null)
        val planned = shownRead(context, bound, excludedLimit)
        val refusal = samePlan(planned, shownRead(context, bound, excludedLimit))
        assertTrue("prerequisite: $refusal", refusal == null)
        val plan = planned as LibraryBoundedRead.Shown
        val visible = plan.games.filter { it.hidden != true }
        assertTrue("prerequisite: the visible games read within $bound", visible.size <= bound)
        assertEquals("prerequisite: the games read as shown agree with the shelf's shown count, read in its own " +
            "session", visibleCount, visible.size.toLong())
        // 193: a membership change after these reads, or between the hides, is refused by the store inside each hide's
        // own write transaction (ScopeChanged), so no stale plan writes; the journal is opened as before.
        journal.append("${HiddenJournal.PLAN} $visibleCount ${runBlocking { shelf.hidden() }}")
        for (game in visible) {
            journal.append("${HiddenJournal.ATTEMPT} ${game.gameId}")
            val write = runCatching { runBlocking { shelf.hideChecked(asWritten(game), scoped(plan.authority)) } }
            journal.append("${HiddenJournal.OUTCOME} ${game.gameId} ${write.getOrNull() ?: "Threw"}")
            assertEquals("prerequisite: '${game.title}' is hidden by the store", CheckedShelfWrite.Saved,
                write.getOrNull())
        }
        assertEquals("prerequisite: nothing visible is left", 0L, runBlocking { shelf.platforms().first })
        val after = shownRead(context, 0, excludedLimit)
        assertTrue("prerequisite: the out-of-view games are those planned, after the writes ($D_192_1; " +
            "${boundedName(after)})", after is LibraryBoundedRead.Shown && after.excluded == plan.excluded)
    }

    /**
     * Puts back exactly what the journal says was attempted (see [HiddenJournal]): every attempted game still hidden
     * is shown again from a fresh read, every other attempted game must be found visible, and a final bounded read
     * confirms it. Anything missing, unreadable or refused leaves the journal, marked, and fails honestly.
     */
    fun restore() {
        if (!journal.exists()) return
        val plan = journal.read()
        val problems = mutableListOf<String>()
        // 191 C2: recovery reads only within limits derived from the journal's own plan, each checked first; an
        // invalid or overflowing count, or a library larger than the plan allows, keeps the journal, marked.
        val hiddenLimit = checkedCount(plan.hiddenBefore, plan.attempted.size.toLong())
        val hidden = hiddenLimit?.let { boundedGames(context, LibraryBrowseScope.LOCAL_HIDDEN, it) }
        if (hiddenLimit == null) {
            problems += "the journal's counts are invalid (${plan.hiddenBefore} hidden, " +
                "${plan.attempted.size} attempted)"
        } else if (hidden == null) {
            problems += "more than $hiddenLimit games are hidden now"
        }
        val shelf = LibraryShelf.open(context)
        hidden.orEmpty().filter { it.gameId in plan.attempted }.forEach {
            val write = runCatching { runBlocking { shelf.hide(it, false) } }.getOrNull()
            if (write != ShelfWrite.Saved) problems += "'${it.title}' was not shown again ($write)"
        }
        problems += unconfirmed(plan)
        if (problems.isEmpty()) {
            journal.delete()
        } else {
            journal.append("${HiddenJournal.UNRESOLVED} ${problems.size}")
            fail("cleanup: the journal ${journal.file.name} is kept; unresolved: $problems")
        }
    }

    /**
     * The attempted games not now visible, read again in bounded pages after the restore. The not-hidden scope also
     * holds not-hidden out-of-view games (192), so its limit allows [EXCLUDED_LIMIT] more, checked like the rest.
     */
    private fun unconfirmed(plan: HiddenJournal.Plan): List<String> {
        val limit = checkedCount(plan.visible, bound.toLong(), EXCLUDED_LIMIT.toLong())
        val visible = limit?.let { boundedGames(context, LibraryBrowseScope.LIBRARY_VISIBLE, it) }
        return when {
            limit == null -> listOf("the journal's visible count is invalid (${plan.visible})")
            visible == null -> listOf("the visible library is larger than $limit")
            else -> (plan.attempted - visible.map { it.gameId }.toSet()).map { "game $it is not visible" }
        }
    }

    companion object {
        const val MAX_GAMES = 500
    }
}
