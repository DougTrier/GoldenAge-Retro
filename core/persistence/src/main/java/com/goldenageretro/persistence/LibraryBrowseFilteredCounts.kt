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
import java.util.UUID

/** One read-transaction aggregate over the same immutable browse rows and current user choices as pages. */
internal object LibraryBrowseFilteredCounts {
    data class Totals(val source: Long, val sourceUnavailable: Long, val sourceUnclassified: Long,
        val selected: Long, val selectedUnavailable: Long, val selectedUnclassified: Long,
        val invalid: Long)

    private const val NOT_HIDDEN="(s.hidden IS NULL OR s.hidden=0)"

    fun predicate(scope: LibraryBrowseScope): String = when(scope) {
        LibraryBrowseScope.SOURCE_ALL -> "1=1"
        LibraryBrowseScope.LIBRARY_VISIBLE -> NOT_HIDDEN
        LibraryBrowseScope.LOCAL_FAVORITES -> "s.favorite=1"
        LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE -> "s.favorite=1 AND $NOT_HIDDEN"
        LibraryBrowseScope.LOCAL_HIDDEN -> "s.hidden=1"
        LibraryBrowseScope.LIBRARY_UNAVAILABLE -> "$NOT_HIDDEN AND ${LibraryAliasAvailability.unavailable}"
        LibraryBrowseScope.LIBRARY_UNRESOLVED -> "$NOT_HIDDEN AND e.platformId IS NULL"
    }

    /** The exact aggregate shape is also used by the disposable Android query measurement. */
    internal fun sql(scope: LibraryBrowseScope, platformId: String?): String {
        val eligible=predicate(scope)
        val invalid=invalidPredicate()
        fun sum(condition: String)="COALESCE(SUM(CASE WHEN $condition THEN 1 ELSE 0 END),0)"
        return "SELECT COUNT(*),"+sum("e.unavailable=1")+","+sum("e.platformId IS NULL")+","+
            sum(eligible)+","+sum("($eligible) AND ${LibraryAliasAvailability.unavailable}")+","+
            sum("($eligible) AND e.platformId IS NULL")+","+sum(invalid)+" " +
            "FROM library_browse_entry e INDEXED BY " +
            (if(platformId==null) "index_library_browse_entry_browseId_unknownOrder_sortKey_gameId "
            else "index_library_browse_entry_browseId_platformId_unknownOrder_sortKey_gameId_unavailable ") +
            "LEFT JOIN library_game_state s ON s.gameId=e.gameId " +
            "LEFT JOIN game_identity i ON i.gameId=e.gameId " +
            "WHERE e.browseId=?"+(if(platformId==null) "" else " AND e.platformId=?")
    }

    internal fun invalidPredicate(): String = "i.gameId IS NULL OR typeof(e.unavailable)!='integer' OR e.unavailable NOT IN (0,1) " +
            "OR typeof(i.linkRevision)!='integer' OR i.linkRevision<=0 " +
            "OR typeof(i.tombstoned)!='integer' OR i.tombstoned NOT IN (0,1) " +
            "OR (s.gameId IS NOT NULL AND (s.gameId!=e.gameId OR i.kind!='local_library' " +
            "OR i.canonicalGameId IS NOT NULL OR i.tombstoned!=0 " +
            "OR typeof(s.identityLinkRevision)!='integer' OR s.identityLinkRevision!=i.linkRevision " +
            "OR typeof(s.favoriteRevision)!='integer' OR s.favoriteRevision<0 " +
            "OR typeof(s.hiddenRevision)!='integer' OR s.hiddenRevision<0 " +
            "OR typeof(s.stateRevision)!='integer' OR s.stateRevision<=0 " +
            "OR s.favoriteRevision>s.stateRevision OR s.hiddenRevision>s.stateRevision " +
            "OR (s.favorite IS NOT NULL AND (typeof(s.favorite)!='integer' OR s.favorite NOT IN (0,1))) " +
            "OR (s.hidden IS NOT NULL AND (typeof(s.hidden)!='integer' OR s.hidden NOT IN (0,1)))))"

    /**
     * Prefer the maintained projection; fall back to the exact aggregate when it cannot be proven
     * current. Absence and staleness fall back, because a schema42 head and a head published before
     * the projection existed both legitimately have no rows. A malformed row is corruption, not
     * staleness, so [LibraryBrowseChoiceCounts.read] still raises rather than degrading silently.
     */
    suspend fun read(db: PooledConnection, browseId: String, platformId: String?,
        scope: LibraryBrowseScope): Totals =
        projected(db,browseId,platformId,scope) ?: exact(db,browseId,platformId,scope)

    /**
     * Null whenever the projection is absent or unproven; never a guess. The published build supplies
     * the authoritative source totals, so a projection that disagrees with it is not used at all.
     */
    internal suspend fun projected(db: PooledConnection, browseId: String, platformId: String?,
        scope: LibraryBrowseScope): Totals? {
        // Legacy cached unavailable subtotals describe raw sources, not confirmed alternative-source availability.
        if (db.usePrepared("SELECT 1 FROM game_alias LIMIT 1") { it.step() }) return null
        val epoch=LibraryGameStateEpoch.current(db) ?: return null
        val id=runCatching { UUID.fromString(browseId) }.getOrNull() ?: return null
        val build=LibraryBrowseQueries.read(db,id) ?: return null
        if(build.phase!="published" || build.activeSlot!=null) return null
        val all=LibraryBrowseChoiceCounts.read(db,browseId,"all") ?: return null
        if(all.choiceEpoch!=epoch || all.sourceCount!=build.visibleCount ||
            all.sourceUnavailable!=build.unavailableCount ||
            all.sourceUnclassified!=build.unclassifiedCount) return null
        val row=if(platformId==null) all
            else LibraryBrowseChoiceCounts.read(db,browseId,"platform",platformId)?.takeIf {
                it.choiceEpoch==epoch } ?: return null
        return totals(row,scope)
    }

    /**
     * Null when a subtotal this scope needs is not part of the recorded projection contract, which
     * stores each choice set intersected with unavailable and with unclassified but not the two
     * attributes intersected with each other. That is only ambiguous when the row actually has
     * unclassified rows, so platform rows and fully classified libraries still answer here.
     * The projection refuses to accumulate an invalid row, so a proven-current row reports none.
     */
    private fun totals(row: LibraryBrowseChoiceCountRow, scope: LibraryBrowseScope): Totals? {
        fun less(whole: Long, part: Long)=Math.subtractExact(whole,part)
        return when(scope) {
            LibraryBrowseScope.SOURCE_ALL -> Totals(row.sourceCount,row.sourceUnavailable,
                row.sourceUnclassified,row.sourceCount,row.sourceUnavailable,row.sourceUnclassified,0)
            LibraryBrowseScope.LIBRARY_VISIBLE -> Totals(row.sourceCount,row.sourceUnavailable,
                row.sourceUnclassified,less(row.sourceCount,row.hiddenCount),
                less(row.sourceUnavailable,row.hiddenUnavailable),
                less(row.sourceUnclassified,row.hiddenUnclassified),0)
            LibraryBrowseScope.LOCAL_FAVORITES -> Totals(row.sourceCount,row.sourceUnavailable,
                row.sourceUnclassified,row.favoriteCount,row.favoriteUnavailable,
                row.favoriteUnclassified,0)
            LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE -> Totals(row.sourceCount,row.sourceUnavailable,
                row.sourceUnclassified,less(row.favoriteCount,row.favoriteHiddenCount),
                less(row.favoriteUnavailable,row.favoriteHiddenUnavailable),
                less(row.favoriteUnclassified,row.favoriteHiddenUnclassified),0)
            LibraryBrowseScope.LOCAL_HIDDEN -> Totals(row.sourceCount,row.sourceUnavailable,
                row.sourceUnclassified,row.hiddenCount,row.hiddenUnavailable,row.hiddenUnclassified,0)
            LibraryBrowseScope.LIBRARY_UNAVAILABLE -> {
                val selected=less(row.sourceUnavailable,row.hiddenUnavailable)
                // Every selected row is unavailable; the unclassified share is only known to be
                // zero when the whole row has no unclassified games at all.
                if(row.sourceUnclassified!=0L && selected!=0L) null
                else Totals(row.sourceCount,row.sourceUnavailable,row.sourceUnclassified,
                    selected,selected,0,0)
            }
            LibraryBrowseScope.LIBRARY_UNRESOLVED -> {
                val selected=less(row.sourceUnclassified,row.hiddenUnclassified)
                if(row.sourceUnavailable!=0L && selected!=0L) null
                else Totals(row.sourceCount,row.sourceUnavailable,row.sourceUnclassified,
                    selected,0,selected,0)
            }
        }
    }

    /** Exposed for tests that must compare the delivered read against the authoritative query. */
    internal suspend fun exact(db: PooledConnection, browseId: String, platformId: String?,
        scope: LibraryBrowseScope): Totals {
        return db.usePrepared(sql(scope,platformId)) { statement ->
            statement.bindText(1,browseId)
            if(platformId!=null) statement.bindText(2,platformId)
            if(!statement.step()) throw ObservedOutcomeInvalid()
            val result=Totals(statement.getLong(0),statement.getLong(1),statement.getLong(2),
                statement.getLong(3),statement.getLong(4),statement.getLong(5),statement.getLong(6))
            if(statement.step()) throw ObservedOutcomeInvalid()
            result
        }
    }
}
