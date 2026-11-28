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
import com.goldenageretro.persistence.LibraryProjectionQueries.uuid
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.number
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.text
import kotlinx.coroutines.currentCoroutineContext

/** Typed immutable selection reads and bounded queue/graph indexes; historical evidence never grants current access. */
internal object LibraryProjectionSelections {
    data class Change(val previous: LibraryProjectionSelectionRow?, val next: LibraryProjectionSelectionRow)
    data class Effective(val base: LibraryProjectionEntryRow, val selection: LibraryProjectionSelectionRow?,
        val disposition: String, val unavailable: Long)
    private val columns=listOf(text("buildId",36),text("gameId",36),text("originBuildId",36),text("mode",32),text("reason",64,true),
        number("unavailable"),number("pending"),text("afterNeighborId",36,true))
    private val edgeColumns=listOf(text("buildId",36),text("parentGameId",36),number("ordinal"),text("originBuildId",36),text("targetGameId",36,true))

    private fun selection(r: ObservedOutcomeRows.Row)=LibraryProjectionSelectionRow(r.text(0),r.text(1),r.text(2),r.text(3),r.optionalText(4),
        r.number(5),r.number(6),r.optionalText(7)).also(::validate)
    private fun validate(s: LibraryProjectionSelectionRow) {
        listOfNotNull(s.buildId,s.gameId,s.originBuildId,s.afterNeighborId).forEach(::uuid)
        if(s.mode !in setOf("current","retained","review") || s.unavailable !in 0..1 || s.pending !in 0..1 ||
            s.pending==0L && s.afterNeighborId!=null) refuse()
        if(s.mode=="current") {
            if(s.originBuildId!=s.buildId || s.reason!=null || s.pending!=0L || s.unavailable!=0L) refuse()
        } else {
            if(s.reason !in setOf("SourceMissing","SourceUnavailable","ReplacementIncomplete","DependencyRetained") ||
                (s.mode=="retained")!=(s.originBuildId!=s.buildId)) refuse()
        }
    }
    private fun edge(r: ObservedOutcomeRows.Row)=LibraryProjectionSelectedCoverageRow(r.text(0),r.text(1),r.number(2),r.text(3),r.optionalText(4)).also {
        listOfNotNull(it.buildId,it.parentGameId,it.originBuildId,it.targetGameId).forEach(::uuid)
        if(it.ordinal !in 0 until DescriptorClosurePlans.MAX_OBSERVATIONS.toLong() || it.targetGameId==null || it.targetGameId==it.parentGameId) refuse()
    }
    suspend fun read(db: PooledConnection, build: String, game: String): LibraryProjectionSelectionRow? =
        ObservedOutcomeRows(db,currentCoroutineContext()).read("library_projection_selection",columns,"buildId=? AND gameId=?",listOf(build,game),1)
            .singleOrNull()?.let(::selection)

    suspend fun page(db: PooledConnection, s: LibraryProjectionBuildRow, limit: Int=33): List<LibraryProjectionSelectionRow> =
        page(db,s.buildId,s.afterGameId,limit)

    suspend fun page(db: PooledConnection, build: String, after: String?, limit: Int=33): List<LibraryProjectionSelectionRow> {
        require(limit in 1..LibraryProjectionStages.PAGE+1)
        return LibraryProjectionQueries.page(db,"library_projection_selection",columns,
            "buildId=?"+if(after==null) "" else " AND gameId>?",listOfNotNull(build,after),"gameId",limit).map(::selection)
    }
    suspend fun pending(db: PooledConnection, build: String): LibraryProjectionSelectionRow? =
        LibraryProjectionQueries.page(db,"library_projection_selection",columns,"buildId=? AND pending=1",listOf(build),"gameId",1)
            .singleOrNull()?.let(::selection)

    suspend fun previous(db: PooledConnection, s: LibraryProjectionBuildRow): LibraryProjectionBuildRow? {
        val id=s.priorBuildId ?: return null
        return (LibraryProjectionQueries.read(db,uuid(id)) ?: refuse()).also {
            if(it.phase!="published" || it.buildId==s.buildId || it.activeSlot!=null) refuse()
        }
    }

    suspend fun base(db: PooledConnection, build: LibraryProjectionBuildRow, game: String): LibraryProjectionEntryRow? {
        if(build.projectionVersion==1L) return LibraryProjectionQueries.entry(db,build.buildId,game)?.also { originalInput(db,it) }
        val selected=read(db,build.buildId,game) ?: return null
        if(build.phase=="published" && (selected.pending!=0L || selected.afterNeighborId!=null)) refuse()
        return base(db,selected)
    }
    suspend fun base(db: PooledConnection, selected: LibraryProjectionSelectionRow): LibraryProjectionEntryRow {
        val entry=LibraryProjectionQueries.entry(db,selected.originBuildId,selected.gameId) ?: refuse()
        if(selected.originBuildId!=selected.buildId) {
            val origin=LibraryProjectionQueries.read(db,uuid(selected.originBuildId)) ?: refuse()
            if(origin.phase!="published" || origin.activeSlot!=null) refuse()
        }
        originalInput(db,entry)
        return entry
    }

    private suspend fun originalInput(db: PooledConnection, entry: LibraryProjectionEntryRow) {
        val input=LibraryProjectionQueries.input(db,entry.buildId,entry.rootId,entry.documentId)
        if(input.kind!="bound" || input.gameId!=entry.gameId || input.ownerRootId!=entry.rootId || input.generationId!=entry.generationId) refuse()
    }

    /**
     * Test-only cross-check, set by the persistence test runner: every [effectivePage] is also computed game by game with
     * [effective] and must be identical, so the whole instrumented suite proves the batched read equivalent (baseline 51).
     */
    @Volatile internal var crossCheck = false

    /**
     * [effective] for one page of selection rows (from [page], in order), with the entries, their original inputs and the
     * incoming coverage read in one query each instead of per game. Every check and refusal is [effective]'s own, in the
     * same order; a coverage-suppressed game and a retained game's origin build still take the per-game path.
     */
    suspend fun effectivePage(db: PooledConnection, build: LibraryProjectionBuildRow, selected: List<LibraryProjectionSelectionRow>,
        live: () -> Unit = {}): List<Effective> {
        if(build.projectionVersion==1L) return selected.map { live(); legacy(db,build,it.gameId) ?: refuse() }
        selected.forEach { if(it.buildId!=build.buildId || it.pending!=0L || it.afterNeighborId!=null) refuse() }
        val entries=LibraryProjectionQueries.entries(db,selected.map { it.originBuildId to it.gameId })
        val inputs=LibraryProjectionQueries.inputs(db,entries.values.map { Triple(it.buildId,it.rootId,it.documentId) })
        val incoming=incomingPage(db,build.buildId,selected.map { it.gameId })
        val origins=HashMap<String, Boolean>()
        val result=selected.map { s ->
            live()
            val entry=entries[s.originBuildId to s.gameId] ?: refuse()
            if(s.originBuildId!=s.buildId && !origins.getOrPut(s.originBuildId) {
                    val origin=LibraryProjectionQueries.read(db,uuid(s.originBuildId)) ?: refuse()
                    origin.phase=="published" && origin.activeSlot==null
                }) refuse()
            val input=inputs[Triple(entry.buildId,entry.rootId,entry.documentId)] ?: refuse()
            if(input.kind!="bound" || input.gameId!=entry.gameId || input.ownerRootId!=entry.rootId || input.generationId!=entry.generationId) refuse()
            val edge=if(incoming==null) incoming(db,build.buildId,s.gameId) else incoming[s.gameId]
            disposition(db,build,s,entry,edge)
        }
        if(crossCheck) {
            val single=selected.map { effective(db,build,it.gameId) }
            if(single!=result) throw AssertionError("effectivePage differs from effective for ${selected.map { it.gameId }}")
        }
        return result
    }

    /** The first incoming edge per game, as [incoming] picks it; null when the page is too large to read at once. */
    private suspend fun incomingPage(db: PooledConnection, build: String, games: List<String>): Map<String, LibraryProjectionSelectedCoverageRow>? {
        if(games.isEmpty()) return emptyMap()
        val bound=4_096
        val rows=LibraryProjectionQueries.page(db,"library_projection_selected_coverage",edgeColumns,
            "buildId=? AND targetGameId IN (${games.joinToString(",") { "?" }})",listOf(build)+games,
            "targetGameId,parentGameId,ordinal",bound).map(::edge)
        if(rows.size>=bound) return null
        return rows.groupBy { requireNotNull(it.targetGameId) }.mapValues { it.value.first() }
    }

    private suspend fun disposition(db: PooledConnection, build: LibraryProjectionBuildRow, selected: LibraryProjectionSelectionRow,
        entry: LibraryProjectionEntryRow, incoming: LibraryProjectionSelectedCoverageRow?): Effective {
        val disposition=if(incoming!=null) {
            val relation=baseEdge(db,incoming)
            val parent=read(db,build.buildId,incoming.parentGameId) ?: refuse()
            if(parent.mode=="review" || selected.mode=="review" || parent.originBuildId!=selected.originBuildId ||
                incoming.originBuildId!=parent.originBuildId || relation.documentId!=entry.documentId ||
                relation.childCandidateGameId!=entry.candidateGameId || entry.reason!=null) refuse()
            val parentEntry=base(db,parent)
            if(parentEntry.candidateGameId==null || parentEntry.reason!=null) refuse()
            "suppressed"
        } else if(selected.mode!="current" || entry.reason!=null || entry.classification in setOf("MappingConflict","MappingUnavailable","MappingDisputed")) "review"
            else if(entry.classification=="NonGameFile") "ignored" else "visible"
        return Effective(entry,selected,disposition,selected.unavailable)
    }

    suspend fun effective(db: PooledConnection, build: LibraryProjectionBuildRow, game: String): Effective? {
        if(build.projectionVersion==1L) return legacy(db,build,game)
        val selected=read(db,build.buildId,game) ?: return null
        if(selected.pending!=0L || selected.afterNeighborId!=null) refuse()
        val entry=base(db,selected)
        val incoming=incoming(db,build.buildId,game)
        val disposition=if(incoming!=null) {
            val relation=baseEdge(db,incoming)
            val parent=read(db,build.buildId,incoming.parentGameId) ?: refuse()
            if(parent.mode=="review" || selected.mode=="review" || parent.originBuildId!=selected.originBuildId ||
                incoming.originBuildId!=parent.originBuildId || relation.documentId!=entry.documentId ||
                relation.childCandidateGameId!=entry.candidateGameId || entry.reason!=null) refuse()
            val parentEntry=base(db,parent)
            if(parentEntry.candidateGameId==null || parentEntry.reason!=null) refuse()
            "suppressed"
        } else if(selected.mode!="current" || entry.reason!=null || entry.classification in setOf("MappingConflict","MappingUnavailable","MappingDisputed")) "review"
            else if(entry.classification=="NonGameFile") "ignored" else "visible"
        return Effective(entry,selected,disposition,selected.unavailable)
    }

    private suspend fun legacy(db: PooledConnection, build: LibraryProjectionBuildRow, game: String): Effective? {
        val entry=base(db,build,game) ?: return null
        val relation=LibraryProjectionQueries.incomingCoverage(db,build.buildId,game)
        if((entry.disposition=="suppressed")!=(relation!=null)) refuse()
        if(relation!=null) {
            val parent=base(db,build,relation.parentGameId) ?: refuse()
            if(parent.candidateGameId==null || parent.reason!=null || entry.reason!=null) refuse()
            if(relation.documentId!=entry.documentId || relation.childCandidateGameId!=entry.candidateGameId ||
                (relation.role=="descriptor")!=(entry.candidateGameId!=null)) refuse()
        }
        return Effective(entry,null,entry.disposition,entry.unavailable)
    }

    suspend fun baseEdge(db: PooledConnection, reference: LibraryProjectionSelectedCoverageRow): LibraryProjectionCoverageRow {
        val row=LibraryProjectionQueries.coverage(db,reference.originBuildId,reference.parentGameId,reference.ordinal) ?: refuse()
        if(row.qualified!=1L || row.targetGameId!=reference.targetGameId) refuse()
        return row
    }
    suspend fun edges(db: PooledConnection, build: String, parent: String, after: Long?): List<LibraryProjectionSelectedCoverageRow> =
        LibraryProjectionQueries.page(db,"library_projection_selected_coverage",edgeColumns,
            "buildId=? AND parentGameId=?"+if(after==null) "" else " AND ordinal>?",
            listOfNotNull(build,parent,after?.toString()),"ordinal",33).map(::edge)
    private suspend fun incoming(db: PooledConnection, build: String, game: String): LibraryProjectionSelectedCoverageRow? =
        LibraryProjectionQueries.page(db,"library_projection_selected_coverage",edgeColumns,"buildId=? AND targetGameId=?",
            listOf(build,game),"parentGameId,ordinal",1).singleOrNull()?.let(::edge)

    /** Each arm is independently bounded before UNION; neither history nor a shared component is materialized. */
    suspend fun games(db: PooledConnection, s: LibraryProjectionBuildRow, prior: LibraryProjectionBuildRow?): List<String> {
        val arms=mutableListOf<String>(); val args=mutableListOf<String>()
        fun arm(table: String,build: String) {
            arms+="SELECT gameId FROM (SELECT gameId FROM $table WHERE buildId=?"+
                (if(s.afterGameId==null) "" else " AND gameId>?")+" ORDER BY gameId LIMIT ${LibraryProjectionStages.PAGE+1})"
            args+=build; s.afterGameId?.let { args+=it }
        }
        arm("library_projection_entry",s.buildId)
        if(prior!=null) arm(if(prior.projectionVersion==1L) "library_projection_entry" else "library_projection_selection",prior.buildId)
        return ids(db,arms,args,LibraryProjectionStages.PAGE+1)
    }

    suspend fun neighbors(db: PooledConnection, s: LibraryProjectionBuildRow, prior: LibraryProjectionBuildRow?, current: LibraryProjectionSelectionRow): List<String> {
        val arms=mutableListOf<String>(); val args=mutableListOf<String>()
        fun arm(table: String,build: String,incoming: Boolean,qualified: Int?=null) {
            val key=if(incoming) "parentGameId" else "targetGameId"
            val source=if(incoming) "targetGameId" else "parentGameId"
            arms+="SELECT $key AS gameId FROM (SELECT DISTINCT $key FROM $table WHERE buildId=? AND $source=? AND $key IS NOT NULL AND $key!=?"+
                (if(qualified==null) "" else " AND qualified=$qualified")+
                (if(current.afterNeighborId==null) "" else " AND $key>?")+" ORDER BY $key LIMIT 33)"
            args+=listOf(build,current.gameId,current.gameId); current.afterNeighborId?.let { args+=it }
        }
        fun graph(table: String,build: String) {
            arm(table,build,false)
            if(table=="library_projection_coverage") { arm(table,build,true,0); arm(table,build,true,1) } else arm(table,build,true)
        }
        graph("library_projection_coverage",s.buildId)
        if(prior!=null) graph(if(prior.projectionVersion==1L) "library_projection_coverage" else "library_projection_selected_coverage",prior.buildId)
        return ids(db,arms,args)
    }
    private suspend fun ids(db: PooledConnection, arms: List<String>, args: List<String>, limit: Int=33): List<String> =
        ObservedOutcomeRows(db,currentCoroutineContext()).read("(${arms.joinToString(" UNION ")} ORDER BY gameId LIMIT $limit)",
            listOf(text("gameId",36)),"1",args,limit,"gameId").map { it.text(0).also(::uuid) }

    suspend fun write(db: PooledConnection, change: Change) {
        val s=change.next; validate(s)
        if(read(db,s.buildId,s.gameId)!=change.previous) refuse(LibraryProjectionResult.Changed)
        if(change.previous==null) LibraryProjectionQueries.execute(db,
            "INSERT INTO library_projection_selection(buildId,gameId,originBuildId,mode,reason,unavailable,pending,afterNeighborId) VALUES (?,?,?,?,?,?,?,?)",
            listOf(s.buildId,s.gameId,s.originBuildId,s.mode,s.reason,s.unavailable,s.pending,s.afterNeighborId))
        else LibraryProjectionQueries.execute(db,
            "UPDATE library_projection_selection SET originBuildId=?,mode=?,reason=?,unavailable=?,pending=?,afterNeighborId=? WHERE buildId=? AND gameId=?",
            listOf(s.originBuildId,s.mode,s.reason,s.unavailable,s.pending,s.afterNeighborId,s.buildId,s.gameId))
        exact(db,s)
    }
    suspend fun exact(db: PooledConnection, s: LibraryProjectionSelectionRow) {
        if(read(db,s.buildId,s.gameId)!=s) refuse(LibraryProjectionResult.ConstraintRefused)
    }
    suspend fun writeEdge(db: PooledConnection, s: LibraryProjectionSelectedCoverageRow) {
        baseEdge(db,s)
        LibraryProjectionQueries.execute(db,"INSERT INTO library_projection_selected_coverage(buildId,parentGameId,ordinal,originBuildId,targetGameId) VALUES (?,?,?,?,?)",
            listOf(s.buildId,s.parentGameId,s.ordinal,s.originBuildId,s.targetGameId))
        exactEdge(db,s)
    }
    suspend fun exactEdge(db: PooledConnection, s: LibraryProjectionSelectedCoverageRow) {
        val row=ObservedOutcomeRows(db,currentCoroutineContext()).read("library_projection_selected_coverage",edgeColumns,
            "buildId=? AND parentGameId=? AND ordinal=?",listOf(s.buildId,s.parentGameId,s.ordinal.toString()),1).singleOrNull()?.let(::edge)
        if(row!=s) refuse(LibraryProjectionResult.ConstraintRefused)
    }
}
