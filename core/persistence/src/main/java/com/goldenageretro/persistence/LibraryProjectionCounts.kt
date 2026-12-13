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
import com.goldenageretro.persistence.LibraryProjectionQueries.refuse
import com.goldenageretro.persistence.LibraryProjectionQueries.sum
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.number
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.text
import kotlinx.coroutines.currentCoroutineContext

/** Checked aggregates of the final staged entries. Review observations are never a game total. */
internal object LibraryProjectionCounts {
    data class Entry(val buildId: String,val gameId: String,val disposition: String,val platformId: String?,val unavailable: Long)
    data class Change(val previous: LibraryProjectionCountRow?, val next: LibraryProjectionCountRow)
    private val columns=listOf(text("buildId",36),text("scopeKind",32),text("scopeId",256,allowEmpty=true),number("entryCount"),
        number("unavailableCount"),number("unclassifiedCount"),number("reviewObservationCount"))

    suspend fun read(db: PooledConnection, build: String, kind: String, id: String=""): LibraryProjectionCountRow? =
        ObservedOutcomeRows(db,currentCoroutineContext()).read("library_projection_count",columns,
            "buildId=? AND (scopeKind=? OR scopeKind=CAST(? AS BLOB)) AND (scopeId=? OR scopeId=CAST(? AS BLOB))",
            listOf(build,kind,kind,id,id),1).singleOrNull()?.let { r ->
            LibraryProjectionCountRow(r.text(0),r.text(1),r.text(2),r.number(3),r.number(4),r.number(5),r.number(6)).also(::validate)
        }

    private fun validate(s: LibraryProjectionCountRow) {
        LibraryProjectionQueries.uuid(s.buildId)
        if(s.scopeKind !in setOf("all","platform","review") || (s.scopeKind=="platform")!=s.scopeId.isNotEmpty() ||
            s.scopeKind=="platform" && !DescriptorClosurePlans.StringBudget().text(s.scopeId,256) ||
            listOf(s.entryCount,s.unavailableCount,s.unclassifiedCount,s.reviewObservationCount).any { it<0 } ||
            s.unavailableCount>s.entryCount || s.unclassifiedCount>s.entryCount) refuse()
        if(s.scopeKind=="review") {
            if(s.entryCount!=0L || s.unavailableCount!=0L || s.unclassifiedCount!=0L) refuse()
        } else if(s.reviewObservationCount!=0L || s.scopeKind=="platform" && s.unclassifiedCount!=0L) refuse()
    }

    suspend fun initialize(db: PooledConnection, s: LibraryProjectionBuildRow): List<Change> {
        val rows=listOf(LibraryProjectionCountRow(s.buildId,"all","",0,0,0,0),
            LibraryProjectionCountRow(s.buildId,"review","",0,0,0,s.reviewCount))
        return rows.map { row ->
            if(read(db,s.buildId,row.scopeKind)!=null) refuse()
            Change(null,row)
        }
    }

    suspend fun page(db: PooledConnection, s: LibraryProjectionBuildRow, entries: List<Entry>): List<Change> {
        require(entries.size<=LibraryProjectionStages.PAGE)
        val changes=linkedMapOf<Pair<String,String>,Change>()
        val all=read(db,s.buildId,"all") ?: refuse()
        val review=read(db,s.buildId,"review") ?: refuse()
        if(all.entryCount>s.processedCount || review.reviewObservationCount!=s.reviewCount) refuse()
        for(entry in entries) {
            if(entry.buildId!=s.buildId || entry.disposition !in setOf("visible","review","suppressed","ignored") || entry.unavailable !in 0..1) refuse()
            // Relation members and listed non-game files are not Library entries (IMPLEMENTATION-BASELINE-19).
            if(entry.disposition=="suppressed" || entry.disposition=="ignored") continue
            for(key in listOfNotNull("all" to "",entry.platformId?.let { "platform" to it })) {
                val prior=changes[key]
                val stored=prior?.previous ?: if(prior==null) read(db,s.buildId,key.first,key.second) else null
                val count=prior?.next ?: stored ?: LibraryProjectionCountRow(s.buildId,key.first,key.second,0,0,0,0)
                changes[key]=Change(stored,count.copy(entryCount=sum(count.entryCount,1),
                    unavailableCount=sum(count.unavailableCount,entry.unavailable),
                    unclassifiedCount=sum(count.unclassifiedCount,if(entry.platformId==null) 1 else 0)))
            }
        }
        return changes.values.toList()
    }

    suspend fun write(db: PooledConnection, change: Change) {
        val s=change.next
        validate(s)
        if(read(db,s.buildId,s.scopeKind,s.scopeId)!=change.previous) refuse(LibraryProjectionResult.Changed)
        if(change.previous==null) LibraryProjectionQueries.execute(db,
            "INSERT INTO library_projection_count(buildId,scopeKind,scopeId,entryCount,unavailableCount,unclassifiedCount,reviewObservationCount) VALUES (?,?,?,?,?,?,?)",
            listOf(s.buildId,s.scopeKind,s.scopeId,s.entryCount,s.unavailableCount,s.unclassifiedCount,s.reviewObservationCount))
        else LibraryProjectionQueries.execute(db,
            "UPDATE library_projection_count SET entryCount=?,unavailableCount=?,unclassifiedCount=?,reviewObservationCount=? WHERE buildId=? AND scopeKind=? AND scopeId=?",
            listOf(s.entryCount,s.unavailableCount,s.unclassifiedCount,s.reviewObservationCount,s.buildId,s.scopeKind,s.scopeId))
        exact(db,s)
    }

    suspend fun exact(db: PooledConnection, s: LibraryProjectionCountRow) {
        if(read(db,s.buildId,s.scopeKind,s.scopeId)!=s) refuse(LibraryProjectionResult.ConstraintRefused)
    }

    /**
     * Entries of [build] that Needs review lists, by the same rule ([NeedsReview.from]): a file that needs a system,
     * a header disagreement or a folder mismatch. A scan's "Review" figure is this, so it never says 0 while Needs
     * review lists files (found on the Flip 2, IMPLEMENTATION-BASELINE-46).
     */
    suspend fun needsReview(db: PooledConnection, build: String, includeRetained: Boolean = false): Long {
        // Partial partition publications reuse the original entries for unavailable roots. Count only
        // those actually selected by this head and explicitly eligible for NeedsReview.from.
        val entries = if (includeRetained) PartitionedEntries.SELECTED else PartitionedEntries.CURRENT
        return db.usePrepared("SELECT COUNT(*) " + entries.from + entries.whereBuild +
            " AND e.disposition IN ('visible','review')" +
            " AND (e.platformId IS NULL OR e.classification IN ('MappingDisputed','FolderMismatch'))") {
            it.bindText(1,build); check(it.step()); it.getLong(0)
        }
    }
}
