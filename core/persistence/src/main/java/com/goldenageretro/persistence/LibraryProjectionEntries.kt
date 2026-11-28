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
import com.goldenageretro.persistence.LibraryProjectionQueries.uuid
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.number
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.text
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.ensureActive

/** Derives one entry from actual staged ownership and current evidence in the enclosing publication writer. */
internal class LibraryProjectionEntries private constructor(private val store: DurableStore, private val generation: UUID,
    private val identities: LocalLibraryIdentities, private val mappings: ReconciledManualMappings) {
    private data class Source(val input: LibraryProjectionInputRow, val receipt: ScanPublicationReceipt,
        val root: RootScopeObservation, val observation: CompletedScanObservation) {
        val key get() = LocalLibrarySourceKey(root.descriptor.androidProfile ?: refuse(),root.descriptor.providerAuthority ?: refuse(),input.documentId)
    }

    suspend fun derive(db: PooledConnection, meta: StoreMeta, caller: CoroutineContext, action: ScanActionSnapshot,
        item: LibraryProjectionInputRow, live: () -> Unit): LibraryProjectionEntryRow? {
        live()
        if(item.kind!="bound") return null
        val game=requireNotNull(item.gameId)
        val peers=ScanTrace.time("e.peers") { LibraryProjectionQueries.peers(db,item.buildId,game) }
        if(item !in peers || peers.isEmpty() || peers.any { it.kind!="bound" || it.ownerRootId!=item.ownerRootId || it.documentId!=item.documentId }) refuse()
        val sources=ScanTrace.time("e.sources") { peers.map { peer ->
            live()
            val root=LibraryProjectionQueries.root(db,item.buildId,peer.rootId)
            val receipt=ScanPublicationReceipt(root.rootId,uuid(requireNotNull(root.generationId)),root.availabilityRevision,requireNotNull(root.receiptRevision))
            if(peer.generationId!=root.generationId || peer.receiptRevision!=root.receiptRevision || peer.rootAvailabilityRevision!=root.availabilityRevision) refuse()
            DescriptorBatchTransactions.fence(db,action,receipt)
            val scope=CompletedScanObservationQueries.root(db,receipt)
            val observation=CompletedScanObservationQueries.current(db,receipt,peer.documentId) ?: refuse()
            if(observation.metadata.mimeType==DocumentsContract.Document.MIME_TYPE_DIR) refuse()
            Source(peer,receipt,scope,observation)
        } }
        val owner=sources.singleOrNull { it.input.rootId==item.ownerRootId } ?: refuse()
        if(sources.any { it.key!=owner.key || it.observation!=owner.observation }) refuse()
        if(ScanTrace.time("e.identity") { identities.findInTransaction(db,owner.key) }?.gameId?.toString()!=game) refuse()

        val descriptor=ScanTrace.time("e.descriptor") { owner.observation.descriptorGrammar?.let { batchItem(db,caller,action,owner,it) } }
        val projection=if(descriptor is DescriptorBatchItem.Admitted) {
            val current=CurrentReconciliationOutcomes(store,generation).readProjectionInTransaction(db,meta,descriptor.candidateGameId,caller)
            if(current !is DescriptorProjectionReadResult.Ready || current.shape.key!=owner.key || current.shape.receipt!=owner.receipt ||
                current.outcome.evidenceVersion!=2L || current.outcome.kind!=RetainedReconciliationOutcomeKind.Recorded ||
                current.outcome.assemblyFingerprint!=descriptor.outcomeFingerprint) refuse()
            current
        } else null
        live()
        val mapping=ScanTrace.time("e.mapping") { if(projection!=null) mappings.resolveInTransaction(db,projection,caller)
            else mappings.resolveSourceInTransaction(db,sources.map {
                ReconciledMappingSource(it.input.rootId,it.receipt.generationId,it.root.descriptor.treeDocumentId ?: refuse())
            },owner.input.documentId,caller) }
        val selected=when(mapping) {
            is ReconciledManualMapping.Selected -> {
                if(mapping.evidence.isEmpty() || mapping.evidence.any { it.cleared || it.selectedPlatformId!=mapping.platformId }) refuse()
                mapping.evidence.minBy { it.mappingId.toString() }
            }
            is ReconciledManualMapping.Conflict,ReconciledManualMapping.None -> null
            else -> refuse(LibraryProjectionResult.Unavailable)
        }
        val reason=(descriptor as? DescriptorBatchItem.Unresolved)?.reason?.name
        val conflict=mapping is ReconciledManualMapping.Conflict
        val platform = selected?.selectedPlatformId?.let { mappedEntryPlatform1201(db, caller, it) }
        val unavailable=selected!=null && platform==null
        // A flat source with no mapping may take a registered platform its reader proved.
        // An assembled cue sheet may take a system its first data track proved (IMP-32.19, INV-791).
        val validated=ScanTrace.time("e.validated") { if((descriptor==null || descriptor is DescriptorBatchItem.Admitted) &&
            mapping==ReconciledManualMapping.None) validatedPlatform(db,owner) else null }
        // Without a mapping or a header proof, the file's system folder or single-system extension may decide
        // (INV-132 as amended, IMPLEMENTATION-BASELINE-18).
        // A file that is not a game is ignored rather than reviewed, and stays listed (INV-155, IMPLEMENTATION-BASELINE-19).
        val nonGame=ScanTrace.time("e.nongame") { descriptor==null && mapping==ReconciledManualMapping.None && validated==null && nonGameFile(db,owner) }
        // An admitted, fully assembled disc game takes the same folder rule from its descriptor's own name and
        // folders; an unresolved descriptor stays in review (IMPLEMENTATION-BASELINE-20).
        val recognised=if(mapping==ReconciledManualMapping.None && (descriptor==null && validated==null && !nonGame ||
            descriptor is DescriptorBatchItem.Admitted)) ScanTrace.time("e.recognised") { recognisedPlatform(db,owner) } else null
        // A user's mapping always stays in effect; evidence that contradicts it only flags the entry for review,
        // so the user is asked rather than overridden (Doug, 2026-09-24).
        val disputed=descriptor==null && selected!=null && platform!=null && contradicted(db,owner,selected,platform)
        live()
        return LibraryProjectionEntryRow(item.buildId,game,owner.input.rootId,owner.input.documentId,owner.input.generationId,
            projection?.outcome?.candidateGameId?.toString(),
            if(reason!=null || conflict || unavailable || disputed) "review" else if(nonGame) "ignored" else "visible",
            if(conflict) "MappingConflict" else if(unavailable) "MappingUnavailable" else if(disputed) "MappingDisputed"
                else if(selected!=null) "ManualMapping" else if(validated!=null) "ValidatedReader"
                else if(nonGame) "NonGameFile" else recognised?.second ?: "NeedsPlatform",
            platform ?: validated ?: recognised?.first,selected?.mappingId?.toString(),selected?.revision,0,reason)
            .let { PendingLibraryEntries1201.project(it, owner.observation.metadata.displayName) }
    }

    /**
     * The registered platform a recognised system folder or a single-system extension gives this file, with the
     * classification it publishes under, or null. A single-system extension inside another system's folder decides
     * but publishes as `FolderMismatch` for the user to confirm (IMPLEMENTATION-BASELINE-22). Header evidence that
     * refused the file, or proved platforms excluding the recognised one, contradicts its name, so the name never
     * decides then.
     */
    private suspend fun recognisedPlatform(db: PooledConnection, owner: Source): Pair<String,String>? {
        val name=owner.observation.metadata.displayName ?: return null
        val held=heldEvidence(db,owner)
        if(held!=null && held.status!=AutomaticClassification.ValidatedEvidence.Status.Validated) return null
        val result=PlatformRecognition.decide(name,ancestorFolders(db,owner)) as? PlatformRecognitionResult.Recognised ?: return null
        if(result.tier==PlatformEvidenceTier.Header) return null
        if(held!=null && result.platformId !in held.platformIds) return null
        val classification=if(result.mismatchFolderPlatform!=null) "FolderMismatch" else result.tier.name
        return (result.platformId to classification).takeIf { PlatformRegistry.registered(db,result.platformId) }
    }

    /** True when the shipped non-game list covers this file where it sits (IMPLEMENTATION-BASELINE-19). */
    private suspend fun nonGameFile(db: PooledConnection, owner: Source): Boolean {
        val name=owner.observation.metadata.displayName ?: return false
        if(PlatformRecognition.nonGame(name,ancestorFolders(db,owner))!=null) return true
        // A CloneCD file beside its own disc's sheet, in the same folder of the same scan (INV-807).
        val parent=owner.observation.metadata.parentDocumentId ?: return false
        val candidates=NonGameFiles.companionSiblings(name)
        if(candidates.isEmpty()) return false
        val present=candidates.filterTo(HashSet()) { sibling ->
            db.usePrepared("SELECT 1 FROM scan_observation WHERE generationId=? AND parentDocumentId=? AND displayName=? COLLATE NOCASE LIMIT 1") {
                it.bindText(1,owner.input.generationId); it.bindText(2,parent); it.bindText(3,sibling); it.step()
            }
        }
        return NonGameFiles.discCompanion(name,present)
    }

    /**
     * Whether [build] may reuse entries from its previous build at all: that build is the published head of a complete
     * scan, its recorded publication basis still matches, and this is not a Start fresh scan, which re-checks everything.
     */
    suspend fun reusable(db: PooledConnection, build: LibraryProjectionBuildRow): Boolean {
        val previous=build.priorBuildId ?: return false
        if(build.projectionVersion!=2L || PreparationCarry.fresh(db,build.actionId)) return false
        val head=db.usePrepared("SELECT h.buildId FROM library_projection_head h JOIN library_projection_build b ON b.buildId=h.buildId " +
            "WHERE h.sourceKind='local_library' AND b.phase='published' AND b.completeScope=1") { if(it.step()) it.getText(0) else null }
        if(head!=previous) return false
        val basis=db.usePrepared("SELECT basisDigest, basisVersion FROM library_publication_basis WHERE buildId=?") {
            it.bindText(1,previous); if(it.step()) it.getText(0) to it.getLong(1) else null
        } ?: return false
        return PublicationBasis.matchesForReuse(db, basis.first, basis.second)
    }

    /** A reused entry and the evidence stamp it carries forward (IMPLEMENTATION-BASELINE-48). */
    data class Reused(val entry: LibraryProjectionEntryRow, val stamp: String)

    /**
     * The evidence stamp for a derived flat file's entry, or null for a descriptor or a file seen in several folders,
     * which are never reused.
     */
    suspend fun stamp(db: PooledConnection, item: LibraryProjectionInputRow): String? {
        if(item.kind!="bound" || item.rootId!=item.ownerRootId) return null
        if(LibraryProjectionQueries.peers(db,item.buildId,requireNotNull(item.gameId)).size!=1) return null
        val observation=observation(db,item)
        if(observation.descriptorGrammar!=null) return null
        return LibraryProjectionEvidenceStamp.of(held(db,item.rootId,observation.metadata))
    }

    /**
     * The previous build's entries for this page's files, copied into this build, only when nothing each was derived
     * from can differ (IMPLEMENTATION-BASELINE-48). The caller has checked that the previous build is the published
     * complete head and that its publication basis (the user's decisions and the shipped rules) still matches. Here, in
     * one query per page: one owner folder now and before, an identical listing row, no descriptor in either generation,
     * and a stamped flat entry. Then, cached per folder: identical folder names up the recognition depth and the same
     * root label. Last, per file: the same evidence stamp. A file missing from the result is derived in full.
     */
    suspend fun reusePage(db: PooledConnection, build: LibraryProjectionBuildRow, items: List<LibraryProjectionInputRow>): Map<String, Reused> {
        val previous=build.priorBuildId ?: return emptyMap()
        val candidates=items.filter { it.kind=="bound" && it.rootId==it.ownerRootId && it.gameId!=null }
        if(candidates.isEmpty()) return emptyMap()
        val rootId=candidates[0].rootId
        if(candidates.any { it.rootId!=rootId }) return emptyMap()
        val fresh=requireNotNull(LibraryProjectionQueries.root(db,build.buildId,rootId).generationId)
        val marks=candidates.indices.joinToString(",") { "?${it+5}" }
        val rows=db.usePrepared("SELECT i.documentId,e.gameId,e.generationId,e.candidateGameId,e.disposition,e.classification,e.platformId," +
            "e.mappingId,e.mappingRevision,e.unavailable,e.reason,s.stamp,n.parentDocumentId,n.mimeType,n.displayName,n.sizeBytes," +
            "n.lastModifiedMillis,n.flags FROM library_projection_input i " +
            "JOIN library_projection_entry e ON e.buildId=?2 AND e.gameId=i.gameId " +
            "JOIN library_projection_entry_evidence s ON s.buildId=e.buildId AND s.gameId=e.gameId " +
            "JOIN scan_observation n ON n.generationId=?3 AND n.documentId=i.documentId " +
            "JOIN scan_observation o ON o.generationId=e.generationId AND o.documentId=i.documentId " +
            "WHERE i.buildId=?1 AND i.rootId=?4 AND i.kind='bound' AND i.ownerRootId=i.rootId AND i.documentId IN ($marks) " +
            "AND e.candidateGameId IS NULL AND e.reason IS NULL AND e.disposition<>'suppressed' AND e.rootId=i.rootId AND e.documentId=i.documentId " +
            "AND n.parentDocumentId IS o.parentDocumentId AND n.mimeType IS o.mimeType AND n.displayName IS o.displayName " +
            "AND n.sizeBytes IS o.sizeBytes AND n.lastModifiedMillis IS o.lastModifiedMillis AND n.flags IS o.flags " +
            "AND NOT EXISTS (SELECT 1 FROM scan_descriptor_observation d WHERE d.generationId IN (n.generationId,o.generationId) AND d.documentId=i.documentId) " +
            "AND (SELECT COUNT(*) FROM library_projection_input p WHERE p.buildId=?1 AND p.gameId=i.gameId)=1 " +
            "AND (SELECT COUNT(*) FROM library_projection_input p WHERE p.buildId=?2 AND p.gameId=i.gameId)=1 " +
            "AND EXISTS (SELECT 1 FROM library_projection_input p WHERE p.buildId=?2 AND p.gameId=i.gameId AND p.kind='bound' " +
            "AND p.rootId=i.rootId AND p.ownerRootId=i.rootId AND p.documentId=i.documentId)") { st ->
            st.bindText(1,build.buildId); st.bindText(2,previous); st.bindText(3,fresh); st.bindText(4,rootId)
            candidates.forEachIndexed { index, item -> st.bindText(index+5,item.documentId) }
            buildList { while(st.step()) add((0..17).map { i -> if(st.isNull(i)) null else st.getText(i) }) }
        }
        val byDocument=candidates.associateBy { it.documentId }
        val labels=HashMap<String,Boolean>()
        val chains=HashMap<Pair<String,String>,Boolean>()
        val reused=HashMap<String,Reused>()
        for(r in rows) {
            val item=byDocument[r[0]] ?: refuse()
            val oldGeneration=requireNotNull(r[2])
            if(requireNotNull(r[1])!=item.gameId) refuse()
            if(!labels.getOrPut(oldGeneration) { ScanRootLabels.read(db,fresh)==ScanRootLabels.read(db,oldGeneration) }) continue
            val parent=r[12]
            if(parent!=null && !chains.getOrPut(oldGeneration to parent) { sameAncestors(db,fresh,oldGeneration,parent) }) continue
            val observation=ScanObservation(item.documentId,parent,r[13],r[14],r[15]?.toLong(),r[16]?.toLong(),r[17]?.toLong())
            val stamp=requireNotNull(r[11])
            if(LibraryProjectionEvidenceStamp.of(held(db,item.rootId,observation))!=stamp) continue
            val entry=LibraryProjectionEntryRow(item.buildId,item.gameId,item.rootId,item.documentId,fresh,r[3],requireNotNull(r[4]),
                requireNotNull(r[5]),r[6],r[7],r[8]?.toLong(),requireNotNull(r[9]).toLong(),r[10])
            reused[item.documentId]=Reused(entry,stamp)
        }
        return reused
    }

    private suspend fun observation(db: PooledConnection, item: LibraryProjectionInputRow): CompletedScanObservation {
        val root=LibraryProjectionQueries.root(db,item.buildId,item.rootId)
        val receipt=ScanPublicationReceipt(root.rootId,uuid(requireNotNull(root.generationId)),root.availabilityRevision,requireNotNull(root.receiptRevision))
        return CompletedScanObservationQueries.current(db,receipt,item.documentId) ?: refuse()
    }

    private suspend fun held(db: PooledConnection, rootId: String, observation: ScanObservation): SourceFormatEvidence? =
        try { SourceFormatEvidenceStore.current(db,rootId,observation) }
        catch(_: SourceFormatEvidenceMalformed) { refuse() }

    /**
     * Every folder from [parent] up keeps its document, parent, type and name in both generations, up to the recognition
     * depth: what the folder rule reads. A folder's size and date change whenever a file is added to it, and must not
     * stop its other files being reused.
     */
    private suspend fun sameAncestors(db: PooledConnection, fresh: String, old: String, parent: String): Boolean {
        suspend fun row(generation: String, id: String): List<String?>? =
            db.usePrepared("SELECT parentDocumentId,mimeType,displayName FROM scan_observation WHERE generationId=? AND documentId=?") {
                it.bindText(1,generation); it.bindText(2,id)
                if(!it.step()) null else (0..2).map { i -> if(it.isNull(i)) null else it.getText(i) }
            }
        var current: String?=parent; var depth=0
        while(current!=null && depth<=PlatformRecognition.MAX_ANCESTOR_DEPTH) {
            val folder=row(fresh,current)
            if(folder!=row(old,current)) return false
            current=folder?.get(0)
            depth++
        }
        return true
    }

    /** Display names of the file's folders within this receipt, nearest first, bounded; stops at the first missing parent. */
    private suspend fun ancestorFolders(db: PooledConnection, owner: Source): List<String> {
        val names=ArrayList<String>(PlatformRecognition.MAX_ANCESTOR_DEPTH)
        var parent=owner.observation.metadata.parentDocumentId
        while(parent!=null && names.size<PlatformRecognition.MAX_ANCESTOR_DEPTH) {
            val folder=CompletedScanObservationQueries.current(db,owner.receipt,parent)?.metadata
            if(folder==null) {
                // The picked folder itself has no observation; its recorded name is the outermost folder (baseline 21).
                if(parent==owner.root.descriptor.treeDocumentId) ScanRootLabels.read(db,owner.receipt.generationId.toString())?.let(names::add)
                break
            }
            if(folder.mimeType!=DocumentsContract.Document.MIME_TYPE_DIR) break
            folder.displayName?.let(names::add)
            parent=folder.parentDocumentId
        }
        return names
    }

    /** Current usable evidence for the owner's exact observation; malformed stored evidence refuses. */
    private suspend fun heldEvidence(db: PooledConnection, owner: Source): SourceFormatEvidence? =
        try { SourceFormatEvidenceStore.current(db,owner.input.rootId,owner.observation.metadata) }
        catch(_: SourceFormatEvidenceMalformed) { refuse() }

    /** True only when a pinned reader validated platforms that exclude the user's mapped one. */
    private suspend fun contradicted(db: PooledConnection, owner: Source, selected: ManualMappingRecord, platform: String): Boolean {
        val name=owner.observation.metadata.displayName ?: return false
        val held=heldEvidence(db,owner) ?: return false
        val decision=AutomaticClassification.classify(AutomaticClassification.Evidence(name,
            AutomaticClassification.ExplicitMapping(platform,ClassificationMappingScope.valueOf(selected.scope.name),selected.revision),
            validated=listOf(held.asValidated())))
        // The user already answered this exact disagreement with "Keep" (baseline 25); new evidence or a new choice asks again.
        return decision.reason==AutomaticClassification.Reason.MappingContradictedByReader &&
            !MappingDisputeAcks.holds(db,owner.input.rootId,owner.input.documentId,selected,held)
    }

    /**
     * The registered platform a pinned reader proved for this exact observation, or null. Evidence for another
     * digest or reader version does not exist here; malformed stored evidence refuses rather than reading as absent.
     */
    private suspend fun validatedPlatform(db: PooledConnection, owner: Source): String? {
        val name=owner.observation.metadata.displayName ?: return null
        val held=heldEvidence(db,owner) ?: return null
        val decision=AutomaticClassification.classify(AutomaticClassification.Evidence(name,validated=listOf(held.asValidated())))
        if(decision.outcome!=ClassificationProposalOutcome.Resolved || decision.source!=ClassificationEvidenceSource.ValidatedReader) return null
        val platform=decision.selectedPlatformId ?: return null
        return platform.takeIf { PlatformRegistry.registered(db,it) }
    }

    /** Strict actual batch rows; no raw saved DTO or filename supplies admitted graph authority. */
    private suspend fun batchItem(db: PooledConnection, caller: CoroutineContext, action: ScanActionSnapshot,
        source: Source, grammar: DescriptorEligibilityFormat): DescriptorBatchItem {
        val rows=ObservedOutcomeRows(db,caller)
        val receipt=source.receipt
        val batch=rows.read("descriptor_batch_root",listOf(text("generationId",36),number("rootAvailabilityRevision"),
            number("receiptRevision"),text("phase",32),number("batchRevision"),text("afterDocumentId",4096,true)),
            "actionId=? AND rootId=?",listOf(action.actionId.toString(),receipt.rootId),1).singleOrNull() ?: refuse()
        if(batch.text(0)!=receipt.generationId.toString() || batch.number(1)!=receipt.rootAvailabilityRevision ||
            batch.number(2)!=receipt.receiptRevision || batch.text(3)!="exhausted" || batch.number(4)<2 || batch.optionalText(5)==null) refuse()
        val item=rows.read("descriptor_batch_item",listOf(text("observationDigest",64),text("grammar",32),text("resultKind",32),
            text("reason",64,true),text("candidateGameId",36,true),text("outcomeFingerprint",64,true),number("itemRevision")),
            "actionId=? AND rootId=? AND documentId=?",listOf(action.actionId.toString(),receipt.rootId,source.input.documentId),1).singleOrNull() ?: refuse()
        val m=source.observation.metadata
        val digest=descriptorObservationEvidenceDigest(m.documentId,m.parentDocumentId,m.mimeType,m.displayName,m.sizeBytes,m.lastModifiedMillis,m.flags)
        if(item.text(0)!=digest || item.text(1)!=grammar.name || item.number(6)!=1L) refuse()
        caller.ensureActive()
        return when(item.text(2)) {
            "Unresolved" -> {
                val reason=DescriptorUnresolvedReason.entries.singleOrNull { it.name==item.optionalText(3) } ?: refuse()
                if(item.optionalText(4)!=null || item.optionalText(5)!=null) refuse()
                DescriptorBatchItem.Unresolved(m.documentId,digest,grammar,reason)
            }
            "Admitted" -> {
                val candidate=item.optionalText(4) ?: refuse()
                val fingerprint=item.optionalText(5) ?: refuse()
                if(item.optionalText(3)!=null || fingerprint.length!=64 || fingerprint.any { it !in '0'..'9' && it !in 'a'..'f' }) refuse()
                DescriptorBatchItem.Admitted(m.documentId,digest,grammar,uuid(candidate),fingerprint)
            }
            else -> refuse()
        }
    }

    companion object {
        suspend fun forStore(store: DurableStore, generation: UUID)=LibraryProjectionEntries(store,generation,
            LocalLibraryIdentities.forStore(store),ReconciledManualMappings.forStore(store))
    }
}

/** The existing strict registered-platform lookup, kept outside the already large entry coordinator. */
private suspend fun mappedEntryPlatform1201(db: PooledConnection, caller: CoroutineContext,
    desired: String): String? {
    val row = ObservedOutcomeRows(db, caller).read("platform",
        listOf(text("platformId", 256), number("registryVersion")),
        "platformId=? OR platformId=CAST(? AS BLOB)", listOf(desired, desired), 1).singleOrNull()
    if (row != null && (row.text(0) != desired || row.number(1) !in 1..Int.MAX_VALUE.toLong())) refuse()
    return row?.text(0)
}
