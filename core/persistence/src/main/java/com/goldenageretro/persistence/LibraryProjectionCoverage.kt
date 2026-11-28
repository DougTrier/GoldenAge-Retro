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
import java.util.UUID
import kotlin.coroutines.CoroutineContext

/** Actual current graph/owner evidence only; enclosing writer owns clocks, cancellation and atomic progress. */
internal class LibraryProjectionCoverage(private val store: DurableStore, private val generation: UUID) {
    data class Page(val rows: List<LibraryProjectionCoverageRow>, val finished: Boolean)

    suspend fun page(db: PooledConnection, meta: StoreMeta, caller: CoroutineContext, action: ScanActionSnapshot,
        parent: LibraryProjectionEntryRow, after: Long?, live: () -> Unit): Page {
        live()
        if(parent.disposition=="suppressed") refuse()
        if(parent.candidateGameId==null) {
            if(after!=null) refuse()
            return Page(emptyList(),true)
        }
        val shape=shape(db,meta,caller,action,parent)
        val documents=(shape.coveredDocumentIds()-shape.key.documentId).sorted()
        if(documents.isEmpty() || after!=null && after !in 0 until documents.lastIndex.toLong()) refuse()
        val start=after?.toInt()?.plus(1) ?: 0
        val selected=documents.drop(start).take(64)
        val descriptors=shape.descriptorDocumentIds()
        val rows=selected.mapIndexed { offset,document ->
            live()
            val ordinal=(start+offset).toLong()
            val role=if(document in descriptors) "descriptor" else "member"
            val source=shape.observation(document) ?: refuse()
            val input=LibraryProjectionQueries.input(db,parent.buildId,parent.rootId,document)
            if(input.generationId!=parent.generationId || input.rootAvailabilityRevision!=shape.receipt.rootAvailabilityRevision ||
                input.receiptRevision!=shape.receipt.receiptRevision) refuse()
            val actual=CompletedScanObservationQueries.current(db,shape.receipt,document) ?: refuse()
            if(!matches(source,actual.metadata) || (actual.descriptorGrammar!=null)!=(role=="descriptor")) refuse()
            if(input.kind=="unresolved") {
                LibraryProjectionCoverageRow(parent.buildId,parent.gameId,ordinal,document,null,null,role,0)
            } else {
                if(input.kind!="bound") refuse()
                val target=LibraryProjectionQueries.entry(db,parent.buildId,input.gameId ?: refuse()) ?: refuse()
                if(target.gameId==parent.gameId || target.rootId!=input.ownerRootId || target.documentId!=document || target.disposition=="suppressed") refuse()
                val targetInput=LibraryProjectionQueries.input(db,parent.buildId,target.rootId,document)
                if(targetInput.kind!="bound" || targetInput.gameId!=target.gameId || targetInput.ownerRootId!=target.rootId ||
                    targetInput.generationId!=target.generationId) refuse()
                val receipt=receipt(db,action,target)
                if(targetInput.rootAvailabilityRevision!=receipt.rootAvailabilityRevision || targetInput.receiptRevision!=receipt.receiptRevision) refuse()
                val root=CompletedScanObservationQueries.root(db,receipt)
                if(root.descriptor.androidProfile!=shape.key.androidProfile || root.descriptor.providerAuthority!=shape.key.providerAuthority) refuse()
                val observed=CompletedScanObservationQueries.current(db,receipt,document) ?: refuse()
                if(actual!=observed) refuse()
                if(receipt.rootId!=shape.receipt.rootId) {
                    val proof=RootScopeRelationTransactions.currentProof(db,receipt.rootId,shape.receipt.rootId)
                    val consumed=RootScopeProofConsumer.consume(RootScopeProofCandidate(receipt,source.copy(generationId=receipt.generationId.toString()),
                        shape.receipt,source),proof,emptySet())
                    if(consumed !is RootScopeProofConsumerResult.Reusable || consumed.proof.proof.proofKind!=RootScopeProofKind.ProviderValidated ||
                        RootScopeOwnerSelector.owner(consumed.proof)!=target.rootId) refuse()
                }
                val qualified=if(role=="member") {
                    if(target.candidateGameId!=null || target.reason!=null) refuse()
                    true
                } else if(target.candidateGameId==null) {
                    if(target.reason==null) refuse()
                    false
                } else {
                    val child=shape(db,meta,caller,action,target)
                    if(shape.structuralRelationTo(child)!=DescriptorProjectionRelation.Subordinate) refuse()
                    true
                }
                LibraryProjectionCoverageRow(parent.buildId,parent.gameId,ordinal,document,target.gameId,target.candidateGameId,role,if(qualified) 1 else 0)
            }
        }
        live()
        return Page(rows,start+selected.size==documents.size)
    }

    private suspend fun shape(db: PooledConnection, meta: StoreMeta, caller: CoroutineContext,
        action: ScanActionSnapshot, entry: LibraryProjectionEntryRow): DescriptorProjectionShape {
        if(entry.reason!=null) refuse()
        val receipt=receipt(db,action,entry)
        val root=CompletedScanObservationQueries.root(db,receipt)
        val current=CurrentReconciliationOutcomes(store,generation).readProjectionInTransaction(db,meta,uuid(entry.candidateGameId ?: refuse()),caller)
        if(current !is DescriptorProjectionReadResult.Ready || current.shape.receipt!=receipt ||
            current.shape.key!=LocalLibrarySourceKey(root.descriptor.androidProfile ?: refuse(),root.descriptor.providerAuthority ?: refuse(),entry.documentId) ||
            current.outcome.evidenceVersion!=2L || current.outcome.kind!=RetainedReconciliationOutcomeKind.Recorded) refuse()
        return current.shape
    }

    private suspend fun receipt(db: PooledConnection, action: ScanActionSnapshot, entry: LibraryProjectionEntryRow): ScanPublicationReceipt {
        val root=LibraryProjectionQueries.root(db,entry.buildId,entry.rootId)
        if(root.generationId!=entry.generationId) refuse()
        val receipt=ScanPublicationReceipt(root.rootId,uuid(entry.generationId),root.availabilityRevision,root.receiptRevision ?: refuse())
        DescriptorBatchTransactions.fence(db,action,receipt)
        return receipt
    }

    private fun matches(row: ScanObservationRow, actual: ScanObservation)=row.documentId==actual.documentId &&
        row.parentDocumentId==actual.parentDocumentId && row.mimeType==actual.mimeType && row.displayName==actual.displayName &&
        row.sizeBytes==actual.sizeBytes && row.lastModifiedMillis==actual.lastModifiedMillis && row.flags==actual.flags
}
