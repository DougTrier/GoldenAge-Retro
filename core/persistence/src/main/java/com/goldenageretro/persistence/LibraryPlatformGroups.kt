/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import androidx.sqlite.SQLiteStatement

/** Exact stored membership, including null for unclassified; a null filter itself means all platforms. */
data class LibraryPlatformFilter(val platformId: String?)

/** One platform's selected, shown games. Display-name aliases never merge these stored keys. */
data class LibraryPlatformGroup(val platformId: String?, val games: Long, val unavailable: Long)

/** A bounded metadata read; neither a successful read nor its proof authorizes a game launch. */
sealed interface LibraryPlatformRead {
    /** All groups, from one qualified transaction. [change] binds choices and folders as well as the head. */
    data class Ready(val summary: LibraryBrowseSummary, val groups: List<LibraryPlatformGroup>,
        val change: LibraryChangeStamp, val authority: LibraryScopeAuthority,
        val filter: LibraryPlatformFilter?, val collection: LibraryCollectionScopeProof? = null) : LibraryPlatformRead

    /** No partial metadata survives a refusal; absence, damage and capacity are separate outcomes. */
    data class Refused(val reason: LibraryPlatformRefusal) : LibraryPlatformRead

    companion object {
        /** Inventory limit, independent of how many game rows the aggregate counts. */
        const val MAX_GROUPS = 512
    }
}

/** Why grouped platform metadata is unavailable; none of these means an empty successful library. */
enum class LibraryPlatformRefusal {
    NO_VIEW, LOCALE_CHANGED, INVALID_VIEW, STORE_CHANGED, UNAVAILABLE, CANCELLED, BUSY, CLOSED,
    SCOPE_AUTHORITY_UNAVAILABLE, SCOPE_AUTHORITY_EXHAUSTED, TOO_MANY_GROUPS, CHANGED,
}

/** Existing choice/folder predicates, aggregated by exact key without allocating any per-game data (254). */
internal object LibraryPlatformGroups {
    class TooMany : RuntimeException()
    data class Totals(val source: Long, val unavailable: Long, val unclassified: Long, val selected: Long,
        val selectedUnavailable: Long, val selectedUnclassified: Long)
    data class Read(val groups: List<LibraryPlatformGroup>, val totals: Totals)

    private const val INTEGER = 1
    private const val TEXT = 3
    private const val NULL = 5
    private const val MAX_KEY_BYTES = 256L
    private const val FROM = " FROM library_browse_entry e " +
        "LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
        "LEFT JOIN game_identity i ON i.gameId=e.gameId " +
        "LEFT JOIN scan_generation g ON g.generationId=e.sourceGenerationId " +
        "LEFT JOIN library_root r ON r.rootId=g.rootId "

    /**
     * Groups the whole source; [collection], when given, narrows only the selected (eligible) totals to that
     * collection's exact current members (288). Source totals stay whole so source integrity is still checked.
     */
    suspend fun read(db: PooledConnection, browseId: String, scope: LibraryBrowseScope,
        filter: LibraryPlatformFilter?, live: () -> Unit, collection: LibraryCollectionSelector? = null): Read {
        val keyCondition = when {
            filter == null -> "1=1"
            filter.platformId == null -> "e.platformId IS NULL"
            else -> "e.platformId=?"
        }
        val member = if (collection == null) "" else " AND (${LibraryCollectionScopeQueries.predicate(collection)})"
        val eligible = "(${LibraryFolderScopeQueries.SHOWN_ENTRY}) AND " +
            "(${LibraryBrowseFilteredCounts.predicate(scope)}) AND ($keyCondition)$member"
        val invalid = "(${LibraryBrowseFilteredCounts.invalidPredicate()}) OR " +
            "(e.platformId IS NOT NULL AND (typeof(e.platformId)!='text' OR " +
            "length(CAST(e.platformId AS BLOB)) NOT BETWEEN 1 AND $MAX_KEY_BYTES))"
        fun sum(condition: String) = "COALESCE(SUM(CASE WHEN $condition THEN 1 ELSE 0 END),0)"
        // Group the entire source, not only matches. Even hidden/excluded malformed keys refuse the whole read.
        // Measure key type/bytes before reading its text. CASE prevents oversized result-text allocation.
        val measuredKey = "CASE WHEN typeof(e.platformId)='text' AND " +
            "length(CAST(e.platformId AS BLOB)) BETWEEN 1 AND $MAX_KEY_BYTES THEN e.platformId ELSE NULL END"
        val sql = "SELECT typeof(e.platformId),length(CAST(e.platformId AS BLOB)),$measuredKey," +
            "COUNT(*),${sum("e.unavailable=1")},${sum(eligible)}," +
            "${sum("($eligible) AND ${LibraryAliasAvailability.unavailable}")},${sum(invalid)}" + FROM +
            "WHERE e.browseId=? GROUP BY e.platformId " +
            "ORDER BY COUNT(*) DESC,e.platformId COLLATE BINARY LIMIT ${LibraryPlatformRead.MAX_GROUPS + 1}"
        var totals = Totals(0, 0, 0, 0, 0, 0)
        val groups = db.usePrepared(sql) { row ->
            var index = 1
            // The eligible text occurs twice; each occurrence binds its platform key, then its collection.
            repeat(2) {
                if (filter?.platformId != null) row.bindText(index++, filter.platformId)
                index = LibraryCollectionScopeQueries.bind(row, index, collection)
            }
            row.bindText(index, browseId)
            val found = ArrayList<LibraryPlatformGroup>()
            val keys = HashSet<String?>()
            while (row.step()) {
                live()
                if (keys.size == LibraryPlatformRead.MAX_GROUPS) throw TooMany()
                val id = key(row)
                if (!keys.add(id) || number(row, 7) != 0L) invalid()
                val source = number(row, 3)
                val sourceUnavailable = number(row, 4)
                val selected = number(row, 5)
                val selectedUnavailable = number(row, 6)
                if (source <= 0 || sourceUnavailable > source || selected > source ||
                    selectedUnavailable > selected || selectedUnavailable > sourceUnavailable) invalid()
                totals = Totals(add(totals.source, source), add(totals.unavailable, sourceUnavailable),
                    add(totals.unclassified, if (id == null) source else 0), add(totals.selected, selected),
                    add(totals.selectedUnavailable, selectedUnavailable),
                    add(totals.selectedUnclassified, if (id == null) selected else 0))
                if (selected > 0) found += LibraryPlatformGroup(id, selected, selectedUnavailable)
            }
            found.toList()
        }
        validTotals(totals)
        return Read(groups, totals)
    }

    private fun key(row: SQLiteStatement): String? {
        if (row.getColumnType(0) != TEXT) invalid()
        return when (row.getText(0)) {
            "null" -> {
                if (row.getColumnType(1) != NULL || row.getColumnType(2) != NULL) invalid()
                null
            }
            "text" -> {
                if (row.getColumnType(1) != INTEGER || row.getLong(1) !in 1..MAX_KEY_BYTES ||
                    row.getColumnType(2) != TEXT) invalid()
                row.getText(2).also { id ->
                    if (id.isEmpty() || id.any { it.isISOControl() } ||
                        id.toByteArray(Charsets.UTF_8).size.toLong() != row.getLong(1)) invalid()
                }
            }
            else -> invalid()
        }
    }

    private fun number(row: SQLiteStatement, index: Int): Long {
        if (row.getColumnType(index) != INTEGER) invalid()
        return row.getLong(index).also { if (it < 0) invalid() }
    }

    private fun validTotals(value: Totals) {
        if (value.unavailable > value.source || value.unclassified > value.source ||
            value.selected > value.source || value.selectedUnavailable > value.selected ||
            value.selectedUnclassified > value.selected) invalid()
    }

    private fun add(left: Long, right: Long): Long = try { Math.addExact(left, right) }
        catch (_: ArithmeticException) { invalid() }

    private fun invalid(): Nothing = throw ObservedOutcomeInvalid()
}
