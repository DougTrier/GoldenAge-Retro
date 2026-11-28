/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.provider.DocumentsContract
import androidx.room.PooledConnection
import com.goldenageretro.persistence.LibraryProjectionQueries.refuse
import com.goldenageretro.persistence.LibraryProjectionQueries.sum
import com.goldenageretro.persistence.LibraryProjectionQueries.uuid
import kotlin.coroutines.CoroutineContext

/** Read-only phase derivation inside Progress's transaction; only its checked commit writes proposed pages. */
internal class LibraryProjectionStages(
    private val entryWriter: LibraryProjectionEntries,
    private val coverageWriter: LibraryProjectionCoverage,
    /** Monotonic nanoseconds; a test supplies its own to force the page time limit ([PAGE_NANOS]). */
    private val clock: () -> Long = System::nanoTime,
) {
    data class Page(
        val state: LibraryProjectionBuildRow,
        val roots: List<LibraryProjectionRootRow> = emptyList(),
        val inputs: List<LibraryProjectionInputRow> = emptyList(),
        val newEntries: List<LibraryProjectionEntryRow> = emptyList(),
        val stamps: List<LibraryProjectionEntryEvidenceRow> = emptyList(),
        val entries: List<LibraryProjectionEntryRow> = emptyList(),
        val coverage: List<LibraryProjectionCoverageRow> = emptyList(),
        val suppressed: List<LibraryProjectionEntryRow> = emptyList(),
        val counts: List<LibraryProjectionCounts.Change> = emptyList(),
        val selected: List<LibraryProjectionSelections.Change> = emptyList(),
        val selectedEdges: List<LibraryProjectionSelectedCoverageRow> = emptyList(),
        val head: LibraryProjectionHeadRow? = null,
    )

    suspend fun page(db: PooledConnection, meta: StoreMeta, caller: CoroutineContext,
        action: ScanActionSnapshot, preparation: LibraryPreparationRow, prior: LibraryProjectionBuildRow,
        live: () -> Unit): Page = when(prior.phase) {
        "roots" -> roots(db,action,preparation,prior)
        "inputs" -> inputs(db,action,preparation,prior,live)
        "entries" -> entries(db,meta,caller,action,prior,live)
        "coverage" -> coverage(db,meta,caller,action,prior,live)
        "suppress" -> ProjectionTrace.time("suppression.checks") { suppress(db,prior,live) }
        "retained","select_seed","select_expand","select_graph","select_validate" -> retained(db,prior,live)
        "counts" -> counts(db,prior,live)
        "ready" -> Page(prior.copy(phase="published",activeSlot=null),
            head=LibraryProjectionHeadRow("local_library",prior.buildId,sum(prior.priorHeadRevision,1)))
        else -> refuse()
    }

    private suspend fun roots(db: PooledConnection, action: ScanActionSnapshot, preparation: LibraryPreparationRow, prior: LibraryProjectionBuildRow): Page {
        val members=ScanActionScopeQueries.page(db,action,prior.afterRootId,129)
        val roots=members.take(128).map { entry ->
            val r=entry.receipt
            LibraryProjectionRootRow(prior.buildId,entry.rootId,r?.generationId?.toString(),entry.member.availabilityRevision,
                r?.receiptRevision,entry.member.availability,if(r==null) "retain" else "replace")
        }
        val count=sum(prior.rootCount,roots.size.toLong())
        if(count>preparation.capturedRootCount || members.size<=128 && count!=preparation.capturedRootCount) refuse()
        val next=prior.copy(rootCount=count,phase=if(members.size>128) "roots" else "inputs",
            afterRootId=if(members.size>128) roots.last().rootId else null)
        return Page(next,roots=roots)
    }

    private suspend fun inputs(db: PooledConnection, action: ScanActionSnapshot, preparation: LibraryPreparationRow, prior: LibraryProjectionBuildRow, live: () -> Unit): Page {
        var inputs=emptyList<LibraryProjectionInputRow>()
        val root=LibraryProjectionQueries.nextRoot(db,prior)
        val next=if(root==null) {
            val p=preparation
            if(prior.afterDocumentId!=null || prior.rootCount!=p.capturedRootCount || prior.inputCount!=p.observationCount ||
                prior.reviewCount!=p.unresolvedCount || prior.processedCount!=p.directoryCount ||
                prior.inputCount-prior.reviewCount-prior.processedCount!=p.boundCount) refuse()
            prior.copy(phase="entries",afterRootId=null,afterDocumentId=null,processedCount=0)
        } else if(root.disposition=="retain") {
            requireRetainedRoot(db,action,prior,root)
            prior.copy(afterRootId=root.rootId,afterDocumentId=null)
        } else {
            val receipt=ScanPublicationReceipt(root.rootId,uuid(requireNotNull(root.generationId)),root.availabilityRevision,requireNotNull(root.receiptRevision))
            DescriptorBatchTransactions.fence(db,action,receipt)
            CompletedScanObservationQueries.root(db,receipt)
            val source=CompletedScanObservationQueries.page(db,receipt,prior.afterDocumentId)
            val prepared=LibraryProjectionQueries.preparedInputs(db,prior,receipt)
            if(source.size!=prepared.size) refuse()
            source.zip(prepared).forEach { (observation,item) ->
                live()
                if(observation.metadata.documentId!=item.documentId ||
                    (observation.metadata.mimeType==DocumentsContract.Document.MIME_TYPE_DIR)!=(item.kind=="directory")) refuse()
            }
            // Inputs follow the observation page they are checked against, one-for-one.
            val size=CompletedScanObservationPages.PAGE_SIZE
            inputs=prepared.take(size)
            prior.copy(inputCount=sum(prior.inputCount,inputs.size.toLong()),
                reviewCount=sum(prior.reviewCount,inputs.count { it.kind=="unresolved" }.toLong()),
                processedCount=sum(prior.processedCount,inputs.count { it.kind=="directory" }.toLong()),
                afterRootId=if(prepared.size<=size) root.rootId else prior.afterRootId,
                afterDocumentId=if(prepared.size<=size) null else inputs.last().documentId)
        }
        return Page(next,inputs=inputs)
    }

    private suspend fun requireRetainedRoot(db: PooledConnection, action: ScanActionSnapshot,
        prior: LibraryProjectionBuildRow, root: LibraryProjectionRootRow) {
        if(prior.projectionVersion!=2L || prior.completeScope!=0L || prior.afterDocumentId!=null) refuse()
        val actual=ScanActionScopeQueries.exact(db,action,root.rootId)
        if(actual.receipt!=null || root.availabilityRevision!=actual.member.availabilityRevision ||
            root.availability!=actual.member.availability) refuse()
        LibraryProjectionQueries.requireNoRetainedInputs(db,prior,root.rootId)
    }

    private suspend fun entries(db: PooledConnection, meta: StoreMeta, caller: CoroutineContext, action: ScanActionSnapshot, prior: LibraryProjectionBuildRow, live: () -> Unit): Page {
        val entries=linkedMapOf<String,LibraryProjectionEntryRow>()
        val newEntries=mutableListOf<LibraryProjectionEntryRow>()
        val stamps=mutableListOf<LibraryProjectionEntryEvidenceRow>()
        val root=LibraryProjectionQueries.nextRoot(db,prior)
        val next=if(root==null) {
            if(prior.afterDocumentId!=null || prior.processedCount!=prior.inputCount) refuse()
            prior.copy(phase="coverage",afterRootId=null,afterDocumentId=null,processedCount=0)
        } else {
            if(root.disposition=="retain") requireRetainedRoot(db,action,prior,root)
            val page=LibraryProjectionQueries.inputs(db,prior,root.rootId)
            val items=page.take(64)
            // Entries a small change did not touch are copied from the previous build (IMPLEMENTATION-BASELINE-48).
            val reusable=ScanTrace.time("e.reusable") { entryWriter.reusable(db,prior) }
            val reusedPage=if(reusable) ScanTrace.time("e.reuse") { entryWriter.reusePage(db,prior,items) } else emptyMap()
            // A page also ends once its work has taken [PAGE_NANOS]: its commit holds the write lock a user's own edit
            // waits behind (INV-173). 64 derived files took 782 ms on the Odin; the first file always goes in.
            val started=clock()
            val done=mutableListOf<LibraryProjectionInputRow>()
            for(item in items) {
                if(done.isNotEmpty() && clock()-started>=PAGE_NANOS) break
                done+=item
                live()
                val reused=reusedPage[item.documentId]
                if(reused!=null) ScanTrace.count("e.reused")
                val entry=reused?.entry ?: entryWriter.derive(db,meta,caller,action,item,live) ?: continue
                val existing=entries[entry.gameId] ?: LibraryProjectionQueries.entry(db,prior.buildId,entry.gameId)
                if(existing!=null && existing!=entry) refuse()
                if(existing==null) {
                    newEntries+=entry
                    val stamp=reused?.stamp ?: if(entry.candidateGameId==null) ScanTrace.time("e.stamp") { entryWriter.stamp(db,item) } else null
                    if(stamp!=null) stamps+=LibraryProjectionEntryEvidenceRow(entry.buildId,entry.gameId,stamp)
                }
                entries[entry.gameId]=entry
            }
            val processed=sum(prior.processedCount,done.size.toLong())
            if(processed>prior.inputCount) refuse()
            val rootDone=done.size==items.size && page.size<=64
            prior.copy(entryCount=sum(prior.entryCount,newEntries.size.toLong()),processedCount=processed,
                afterRootId=if(rootDone) root.rootId else prior.afterRootId,
                afterDocumentId=if(rootDone) null else done.last().documentId)
        }
        return Page(next,newEntries=newEntries,stamps=stamps,entries=entries.values.toList())
    }

    /**
     * Up to [BATCH_PARENTS] parents without coverage per commit (IMP-06.09 page-sized commits): one transaction per game
     * made a 5,000-game publication take minutes on the Odin. Each parent is derived exactly as before, and a parent with
     * coverage (a disc set or playlist) still commits alone, page by page.
     */
    private suspend fun coverage(db: PooledConnection, meta: StoreMeta, caller: CoroutineContext, action: ScanActionSnapshot, prior: LibraryProjectionBuildRow, live: () -> Unit): Page {
        val coverage=mutableListOf<LibraryProjectionCoverageRow>()
        var state=prior
        repeat(BATCH_PARENTS) {
            live()
            val parent=LibraryProjectionQueries.entryPage(db,state,1).singleOrNull()
            if(parent==null) {
                if(state.currentGameId!=null || state.processedCount!=state.entryCount) refuse()
                return Page(state.copy(phase="suppress",afterGameId=null,processedCount=0),coverage=coverage)
            }
            if(state.currentGameId!=null && state.currentGameId!=parent.gameId) refuse()
            // Only parents without coverage share a commit; a disc set or playlist keeps a commit of its own.
            if(parent.candidateGameId!=null && state!==prior) return Page(state,coverage=coverage)
            val page=coverageWriter.page(db,meta,caller,action,parent,state.afterOrdinal,live)
            coverage+=page.rows
            state=state.copy(coverageCount=sum(state.coverageCount,page.rows.size.toLong()),
                processedCount=if(page.finished) sum(state.processedCount,1) else state.processedCount,
                afterGameId=if(page.finished) parent.gameId else state.afterGameId,
                currentGameId=if(page.finished) null else parent.gameId,afterOrdinal=if(page.finished) null else page.rows.last().ordinal)
            if(parent.candidateGameId!=null || !page.finished || coverage.size>=BATCH_ROWS) return Page(state,coverage=coverage)
        }
        return Page(state,coverage=coverage)
    }

    companion object {
        /** Games or rows per publication commit (IMP-06.09): larger pages spread each transaction's fixed checks. */
        internal const val PAGE = 128
        internal const val BATCH_PARENTS = PAGE
        internal const val BATCH_ROWS = PAGE
        /** Work per entries page before it ends early (INV-173, IMPLEMENTATION-BASELINE-49). */
        internal const val PAGE_NANOS = 200_000_000L
    }

    private suspend fun suppress(db: PooledConnection, prior: LibraryProjectionBuildRow, live: () -> Unit): Page {
        val entries=linkedMapOf<String,LibraryProjectionEntryRow>()
        val suppressed=mutableListOf<LibraryProjectionEntryRow>()
        val page=LibraryProjectionQueries.entryPage(db,prior,65)
        for(entry in page.take(64)) {
            live()
            if(entry.disposition=="suppressed") refuse()
            val incoming=LibraryProjectionQueries.incomingCoverage(db,prior.buildId,entry.gameId)
            val nextEntry=if(incoming==null) entry else {
                val parent=LibraryProjectionQueries.entry(db,prior.buildId,incoming.parentGameId) ?: refuse()
                if(parent.candidateGameId==null || parent.reason!=null || incoming.documentId!=entry.documentId || entry.reason!=null ||
                    incoming.childCandidateGameId!=entry.candidateGameId || (incoming.role=="descriptor")!=(entry.candidateGameId!=null)) refuse()
                entry.copy(disposition="suppressed").also { suppressed+=it }
            }
            entries[entry.gameId]=nextEntry
        }
        val processed=sum(prior.processedCount,entries.size.toLong())
        if(processed>prior.entryCount || page.size<=64 && processed!=prior.entryCount) refuse()
        val next=prior.copy(phase=if(page.size<=64) "retained" else "suppress",processedCount=if(page.size<=64) 0 else processed,
            afterGameId=if(page.size<=64) null else entries.keys.last())
        return Page(next,entries=entries.values.toList(),suppressed=suppressed)
    }

    private suspend fun retained(db: PooledConnection, prior: LibraryProjectionBuildRow, live: () -> Unit): Page {
        var counts=emptyList<LibraryProjectionCounts.Change>()
        var selected=emptyList<LibraryProjectionSelections.Change>()
        var selectedEdges=emptyList<LibraryProjectionSelectedCoverageRow>()
        val next=if(prior.projectionVersion==1L) {
            if(prior.phase!="retained") refuse()
            counts=LibraryProjectionCounts.initialize(db,prior)
            prior.copy(phase="counts")
        } else {
            val page=LibraryProjectionRetention.page(db,prior,live)
            selected=page.selections; selectedEdges=page.edges
            if(page.state.phase=="counts") counts=LibraryProjectionCounts.initialize(db,page.state)
            page.state
        }
        return Page(next,counts=counts,selected=selected,selectedEdges=selectedEdges)
    }

    private suspend fun counts(db: PooledConnection, prior: LibraryProjectionBuildRow, live: () -> Unit): Page {
        val page=if(prior.projectionVersion==1L) LibraryProjectionQueries.entryPage(db,prior,PAGE+1).map {
            LibraryProjectionCounts.Entry(prior.buildId,it.gameId,it.disposition,it.platformId,it.unavailable)
        } else LibraryProjectionSelections.page(db,prior,PAGE+1).map {
            live()
            val effective=LibraryProjectionSelections.effective(db,prior,it.gameId) ?: refuse()
            LibraryProjectionCounts.Entry(prior.buildId,it.gameId,effective.disposition,effective.base.platformId,effective.unavailable)
        }
        val items=page.take(PAGE)
        val counts=LibraryProjectionCounts.page(db,prior,items)
        val processed=sum(prior.processedCount,items.size.toLong())
        if(processed>prior.entryCount || page.size<=PAGE && processed!=prior.entryCount) refuse()
        val next=prior.copy(phase=if(page.size<=PAGE) "ready" else "counts",processedCount=processed,
            afterGameId=if(page.size<=PAGE) null else items.last().gameId)
        return Page(next,counts=counts)
    }
}
