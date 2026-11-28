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

/** Same-writer bounded retained merge. It selects pinned evidence, never mutates it or grants live provider authority. */
internal object LibraryProjectionRetention {
    data class Page(val state: LibraryProjectionBuildRow, val selections: List<LibraryProjectionSelections.Change> = emptyList(),
        val edges: List<LibraryProjectionSelectedCoverageRow> = emptyList())
    private enum class Availability { Present, SourceMissing, SourceUnavailable, Unknown }

    suspend fun page(db: PooledConnection, s: LibraryProjectionBuildRow, live: () -> Unit): Page {
        if(s.projectionVersion!=2L) refuse()
        val previous=LibraryProjectionSelections.previous(db,s)
        if(s.entryCount>sum(s.inputCount,previous?.entryCount ?: 0)) refuse()
        return when(s.phase) {
            "retained" -> Page(s.copy(phase="select_seed"))
            "select_seed" -> ProjectionTrace.time("selection.seed") { seed(db,s,previous,live) }
            "select_expand" -> ProjectionTrace.time("selection.expand") { expand(db,s,previous,live) }
            "select_graph" -> ProjectionTrace.graph {
                ProjectionTrace.time("graph.construct") { graph(db,s,previous,live) }
            }
            "select_validate" -> {
                val size=LibraryProjectionStages.PAGE
                val page=LibraryProjectionSelections.page(db,s,size+1)
                // One read per kind for the page, with every per-game check kept (IMPLEMENTATION-BASELINE-51).
                LibraryProjectionSelections.effectivePage(db,s,page.take(size),live)
                val processed=sum(s.processedCount,minOf(page.size,size).toLong())
                if(processed>s.entryCount || page.size<=size && processed!=s.entryCount) refuse()
                Page(s.copy(phase=if(page.size<=size) "counts" else s.phase,processedCount=if(page.size<=size) 0 else processed,
                    afterGameId=if(page.size<=size) null else page[size-1].gameId))
            }
            else -> refuse()
        }
    }

    private suspend fun seed(db: PooledConnection,s: LibraryProjectionBuildRow,previous: LibraryProjectionBuildRow?,live: () -> Unit): Page {
        val games=LibraryProjectionSelections.games(db,s,previous)
        val changes=mutableListOf<LibraryProjectionSelections.Change>(); var extra=0L
        val size=LibraryProjectionStages.PAGE
        for(game in games.take(size)) {
            live()
            val seed=selectSeed(db,s,previous,game)
            changes+=LibraryProjectionSelections.Change(null,seed.selection)
            if(seed.priorOnly) extra++
        }
        val count=sum(s.entryCount,extra); val processed=sum(s.processedCount,changes.size.toLong())
        if(processed>count || games.size<=size && processed!=count) refuse()
        return Page(s.copy(entryCount=count,phase=if(games.size<=size) "select_expand" else s.phase,
            processedCount=if(games.size<=size) 0 else processed,afterGameId=if(games.size<=size) null else games[size-1]),changes)
    }

    private data class Seed(val selection: LibraryProjectionSelectionRow, val priorOnly: Boolean)

    /** Choose original evidence once; a metadata failure is distinct from confirmed source absence. */
    private suspend fun selectSeed(db: PooledConnection, s: LibraryProjectionBuildRow,
        previous: LibraryProjectionBuildRow?, game: String): Seed {
        if(LibraryProjectionSelections.read(db,s.buildId,game)!=null) refuse()
        val fresh=LibraryProjectionQueries.entry(db,s.buildId,game)
        val old=previous?.let { LibraryProjectionSelections.base(db,it,game) }
        if(fresh==null && old==null) refuse()
        val incomplete=fresh==null || fresh.reason!=null || LibraryProjectionQueries.hasUnqualified(db,s.buildId,game)
        val chosen=if(incomplete) old ?: fresh ?: refuse() else fresh
        validateBase(db,chosen)
        val availability=if(incomplete) availability(db,s,chosen,chosen.documentId) else Availability.Present
        val reason=seedReason(incomplete,fresh,availability)
        val mode=when {
            !incomplete -> "current"
            old!=null -> "retained"
            else -> "review"
        }
        val row=LibraryProjectionSelectionRow(s.buildId,game,chosen.buildId,mode,reason,
            availabilityBit(availability,priorUnavailable(db,previous,game)),if(incomplete) 1 else 0,null)
        return Seed(row,fresh==null)
    }

    private fun seedReason(incomplete: Boolean, fresh: LibraryProjectionEntryRow?, availability: Availability): String? = when {
        !incomplete -> null
        fresh==null && availability in setOf(Availability.SourceMissing,Availability.SourceUnavailable) -> availability.name
        else -> "ReplacementIncomplete"
    }

    private suspend fun expand(db: PooledConnection,s: LibraryProjectionBuildRow,previous: LibraryProjectionBuildRow?,live: () -> Unit): Page {
        val pending=LibraryProjectionSelections.pending(db,s.buildId)
            ?: return Page(s.copy(phase="select_graph",processedCount=0,coverageCount=0))
        val neighbors=LibraryProjectionSelections.neighbors(db,s,previous,pending)
        val changes=mutableListOf<LibraryProjectionSelections.Change>()
        for(game in neighbors.take(32)) {
            live()
            val row=LibraryProjectionSelections.read(db,s.buildId,game) ?: refuse()
            if(row.mode!="current") continue
            val old=previous?.let { LibraryProjectionSelections.base(db,it,game) }
            val chosen=old ?: LibraryProjectionSelections.base(db,row)
            validateBase(db,chosen)
            val status=availability(db,s,chosen,chosen.documentId)
            changes+=LibraryProjectionSelections.Change(row,row.copy(originBuildId=chosen.buildId,mode=if(old==null) "review" else "retained",
                reason="DependencyRetained",unavailable=availabilityBit(status,priorUnavailable(db,previous,game)),pending=1,afterNeighborId=null))
        }
        changes+=LibraryProjectionSelections.Change(pending,pending.copy(pending=if(neighbors.size<=32) 0 else 1,
            afterNeighborId=if(neighbors.size<=32) null else neighbors[31]))
        val processed=if(neighbors.size<=32) sum(s.processedCount,1) else s.processedCount
        if(processed>s.entryCount) refuse()
        return Page(s.copy(processedCount=processed),changes)
    }

    /** Up to [LibraryProjectionStages.BATCH_PARENTS] games without coverage per commit, each derived exactly as one game was (IMP-06.09). */
    private suspend fun graph(db: PooledConnection,s: LibraryProjectionBuildRow,previous: LibraryProjectionBuildRow?,live: () -> Unit): Page {
        var state=s
        val changes=mutableListOf<LibraryProjectionSelections.Change>()
        val references=mutableListOf<LibraryProjectionSelectedCoverageRow>()
        repeat(LibraryProjectionStages.BATCH_PARENTS) {
            live()
            // Only games without coverage share a commit; a disc set or playlist keeps a commit of its own.
            val next=ProjectionTrace.time("graph.select_candidate") { LibraryProjectionSelections.page(db,state,1).singleOrNull() }
            val covered=next!=null && ProjectionTrace.time("graph.ownership") {
                LibraryProjectionSelections.base(db,next).candidateGameId!=null
            }
            if(covered && state!==s) return Page(state,changes,references)
            val one=graphOne(db,state,previous,live)
            changes+=one.selections; references+=one.edges
            val finished=one.state.phase!=state.phase || one.state.currentGameId==null
            state=one.state
            if(covered || state.phase!="select_graph" || !finished || references.size>=LibraryProjectionStages.BATCH_ROWS) return Page(state,changes,references)
        }
        return Page(state,changes,references)
    }

    private suspend fun graphOne(db: PooledConnection,s: LibraryProjectionBuildRow,previous: LibraryProjectionBuildRow?,live: () -> Unit): Page {
        val selected=ProjectionTrace.time("graph.select_candidate") { LibraryProjectionSelections.page(db,s,1).singleOrNull() }
        if(selected==null) {
            if(s.currentGameId!=null || s.processedCount!=s.entryCount) refuse()
            return Page(s.copy(phase="select_validate",afterGameId=null,processedCount=0))
        }
        if(selected.pending!=0L || selected.afterNeighborId!=null || s.currentGameId!=null && s.currentGameId!=selected.gameId) refuse()
        val base=ProjectionTrace.time("graph.ownership") { LibraryProjectionSelections.base(db,selected).also { validateBase(db,it) } }
        val page=ProjectionTrace.time("graph.coverage") { LibraryProjectionQueries.coveragePage(db,base.buildId,base.gameId,s.afterOrdinal) }
        if(page.isNotEmpty() && (base.candidateGameId==null || base.reason!=null)) refuse()
        val oldReferences=if(selected.mode=="retained" && previous?.projectionVersion==2L)
            LibraryProjectionSelections.edges(db,previous.buildId,base.gameId,s.afterOrdinal) else emptyList()
        val items=page.take(32)
        val references=mutableListOf<LibraryProjectionSelectedCoverageRow>()
        val oldInPage=oldReferences.filter { page.size<=32 || it.ordinal<=(items.lastOrNull()?.ordinal ?: -1) }
        val priorUnavailable=priorUnavailable(db,previous,selected.gameId)
        var unavailable=selected.unavailable
        unavailable=ProjectionTrace.time("graph.availability") {
            maxOf(unavailable,availabilityBit(availability(db,s,base,base.documentId),priorUnavailable))
        }
        for(row in items) {
            live()
            val original=LibraryProjectionQueries.input(db,base.buildId,base.rootId,row.documentId)
            if(original.generationId!=base.generationId) refuse()
            val retained=oldInPage.singleOrNull { it.ordinal==row.ordinal }
            val reference=ProjectionTrace.time("graph.select_edge") { chosenReference(db,s,selected,base,row,retained,previous) }
            // A qualified chosen child keeps its actual owner's availability, even if the parent root also observed it.
            val source=if(reference==null) base else LibraryProjectionSelections.base(db,
                LibraryProjectionSelections.read(db,s.buildId,reference.targetGameId ?: refuse()) ?: refuse())
            unavailable=ProjectionTrace.time("graph.availability") {
                maxOf(unavailable,availabilityBit(availability(db,s,source,row.documentId),priorUnavailable))
            }
            reference?.let { references+=it }
        }
        if(oldInPage.any { old -> items.none { it.ordinal==old.ordinal } }) refuse()
        val finished=page.size<=32
        val next=s.copy(coverageCount=sum(s.coverageCount,references.size.toLong()),
            processedCount=if(finished) sum(s.processedCount,1) else s.processedCount,
            afterGameId=if(finished) selected.gameId else s.afterGameId,currentGameId=if(finished) null else selected.gameId,
            afterOrdinal=if(finished) null else items.last().ordinal)
        val changes=if(unavailable!=selected.unavailable) listOf(LibraryProjectionSelections.Change(selected,selected.copy(unavailable=unavailable))) else emptyList()
        return Page(next,changes,references)
    }

    /** A historical parent may reuse only the previous head's chosen edges, with coherent original targets. */
    private suspend fun chosenReference(db: PooledConnection, s: LibraryProjectionBuildRow,
        selected: LibraryProjectionSelectionRow, base: LibraryProjectionEntryRow, row: LibraryProjectionCoverageRow,
        retained: LibraryProjectionSelectedCoverageRow?, previous: LibraryProjectionBuildRow?): LibraryProjectionSelectedCoverageRow? {
        if(retained!=null && (retained.originBuildId!=base.buildId || retained.targetGameId!=row.targetGameId || row.qualified!=1L)) refuse()
        val choose=selected.mode!="review" && row.qualified==1L &&
            (selected.mode!="retained" || previous?.projectionVersion==1L || retained!=null)
        if(!choose) return null
        val target=LibraryProjectionSelections.read(db,s.buildId,row.targetGameId ?: refuse()) ?: refuse()
        val child=LibraryProjectionSelections.base(db,target)
        if(target.mode=="review" || target.originBuildId!=base.buildId || child.documentId!=row.documentId ||
            child.candidateGameId!=row.childCandidateGameId || child.reason!=null) refuse()
        return LibraryProjectionSelectedCoverageRow(s.buildId,base.gameId,row.ordinal,base.buildId,row.targetGameId)
    }

    private fun availabilityBit(status: Availability, previous: Long): Long = when(status) {
        Availability.Present -> 0
        Availability.Unknown -> previous
        Availability.SourceMissing,Availability.SourceUnavailable -> 1
    }

    private suspend fun priorUnavailable(db: PooledConnection, previous: LibraryProjectionBuildRow?, game: String): Long =
        previous?.let { LibraryProjectionSelections.effective(db,it,game)?.unavailable } ?: 0

    /** Retain-root namespace reads stay inside the writer's source fence; historical readers never recompute availability. */
    private suspend fun availability(db: PooledConnection,s: LibraryProjectionBuildRow,base: LibraryProjectionEntryRow,document: String): Availability {
        val root=LibraryProjectionQueries.findRoot(db,s.buildId,base.rootId) ?: return Availability.SourceUnavailable
        if(root.disposition=="retain") return retainedAvailability(db,root,base)
        if(namespace(db,base.generationId,base.rootId)!=namespace(db,root.generationId ?: refuse(),base.rootId)) return Availability.SourceUnavailable
        val input=LibraryProjectionQueries.findInput(db,s.buildId,base.rootId,document) ?: return Availability.SourceMissing
        if(input.generationId!=root.generationId || input.rootAvailabilityRevision!=root.availabilityRevision || input.receiptRevision!=root.receiptRevision) refuse()
        return if(input.kind=="directory") Availability.SourceMissing else Availability.Present
    }

    private suspend fun retainedAvailability(db: PooledConnection, root: LibraryProjectionRootRow, base: LibraryProjectionEntryRow): Availability {
        val row=ObservedOutcomeRows(db,currentCoroutineContext()).read("library_root",
            listOf(number("availabilityRevision"),text("availability",32),text("androidProfile",256,true),text("providerAuthority",256,true)),
            "rootId=?",listOf(root.rootId),1).singleOrNull() ?: refuse()
        if(row.number(0)!=root.availabilityRevision || row.text(1)!=root.availability) refuse()
        if(root.availability!="available") return Availability.SourceUnavailable
        val original=namespace(db,base.generationId,base.rootId)
        val profile=row.optionalText(2); val authority=row.optionalText(3)
        if(profile!=null && profile!=original.first || authority!=null && authority!=original.second) return Availability.SourceUnavailable
        return Availability.Unknown
    }
    private suspend fun namespace(db: PooledConnection,generation: String,root: String): Pair<String,String> {
        val row=ObservedOutcomeRows(db,currentCoroutineContext()).read("scan_generation",
            listOf(text("rootId",256),text("rootAndroidProfile",256),text("rootProviderAuthority",256)),"generationId=?",listOf(generation),1).singleOrNull() ?: refuse()
        if(row.text(0)!=root) refuse()
        return row.text(1) to row.text(2)
    }
    private suspend fun validateBase(db: PooledConnection,entry: LibraryProjectionEntryRow) {
        val input=LibraryProjectionQueries.input(db,entry.buildId,entry.rootId,entry.documentId)
        if(input.kind!="bound" || input.gameId!=entry.gameId || input.ownerRootId!=entry.rootId || input.generationId!=entry.generationId) refuse()
        namespace(db,entry.generationId,entry.rootId)
        val candidate=entry.candidateGameId ?: return
        val r=ObservedOutcomeRows(db,currentCoroutineContext()).read("reconciliation_outcome",
            listOf(text("rootId",256),text("generationId",36),number("rootAvailabilityRevision"),number("receiptRevision"),
                text("provenanceDescriptorDocumentId"),number("evidenceVersion"),text("outcomeKind",32)),"candidateGameId=?",listOf(candidate),1).singleOrNull() ?: refuse()
        if(r.text(0)!=entry.rootId || r.text(1)!=entry.generationId || r.number(2)!=input.rootAvailabilityRevision || r.number(3)!=input.receiptRevision ||
            r.text(4)!=entry.documentId || r.number(5)!=2L || r.text(6)!="Recorded") refuse()
    }
}
