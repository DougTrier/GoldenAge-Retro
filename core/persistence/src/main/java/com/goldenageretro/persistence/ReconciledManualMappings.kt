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
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.number
import com.goldenageretro.persistence.ObservedOutcomeRows.Companion.text
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal sealed interface ReconciledManualMapping {
    data class Selected(val platformId: String, val evidence: List<ManualMappingRecord>) : ReconciledManualMapping
    data class Conflict(val evidence: List<ManualMappingRecord>) : ReconciledManualMapping
    data class SourceRefused(val reason: CurrentReconciliationOutcomeResult) : ReconciledManualMapping
    data object None : ReconciledManualMapping
    data object Unavailable : ReconciledManualMapping
}

/** Exact current scopes already validated by the enclosing source/publication writer. */
internal data class ReconciledMappingSource(val rootId: String, val generationId: UUID, val treeDocumentId: String)

/** Read-only source association. It neither copies a mapping nor grants classification/publication authority. */
internal class ReconciledManualMappings private constructor(private val store: DurableStore, private val generation: UUID) {
    companion object {
        suspend fun forStore(store: DurableStore) = ReconciledManualMappings(store, store.snapshot().generation)
    }
    private class Unavailable : RuntimeException()

    suspend fun resolve(candidate: UUID): ReconciledManualMapping = guarded {
        val caller = currentCoroutineContext(); caller.ensureActive()
        store.assetTransaction { meta ->
            val projection = CurrentReconciliationOutcomes(store, generation).readProjectionInTransaction(this, meta, candidate, caller)
            if (projection !is DescriptorProjectionReadResult.Ready) return@assetTransaction ReconciledManualMapping.SourceRefused(
                (projection as DescriptorProjectionReadResult.Refused).reason)
            resolveInTransaction(this,projection,caller)
        }
    }

    /** The caller supplies the actual current shape from this same writer, not a saved permission. */
    internal suspend fun resolveInTransaction(db: PooledConnection, projection: DescriptorProjectionReadResult.Ready,
        caller: CoroutineContext): ReconciledManualMapping = guarded {
        val rows=ObservedOutcomeRows(db,caller)
        val folders=folders(rows,projection)
        val records=ManualMappings(store,generation).reconciliationRecords(db,folders.map { it.root }.toSet(),
            projection.shape.descriptorDocumentIds()) ?: throw Unavailable()
        val content=linkedMapOf<String,MutableList<ManualMappingRecord>>()
        for(record in records) {
            caller.ensureActive()
            if(record.scope==ManualMappingScope.ContentSet) {
                val descriptor=historicalDescriptor(rows,projection,record) ?: continue
                content.getOrPut(descriptor) { mutableListOf() }.add(record)
            }
        }
        val relevant=content.values.flatten()
        if(content.values.any { group -> group.any { it.cleared } && group.any { !it.cleared } })
            ReconciledManualMapping.Conflict(relevant.toList())
        else choose(relevant.filterNot { it.cleared }) ?: inherited(folders,records,caller)
    }

    /** Ordinary/unresolved entries have no qualified content-set graph; only exact ancestor/root rules apply. */
    internal suspend fun resolveSourceInTransaction(db: PooledConnection, sources: List<ReconciledMappingSource>, documentId: String,
        caller: CoroutineContext): ReconciledManualMapping = guarded {
        if(sources.size !in 1..17 || sources.map { it.rootId }.distinct().size!=sources.size) throw Unavailable()
        val rows=ObservedOutcomeRows(db,caller)
        val links=mutableMapOf<String,String>()
        val folders=sources.flatMap { ancestors(rows,it.rootId,it.generationId.toString(),it.treeDocumentId,documentId,links) }
        val records=ManualMappings(store,generation).reconciliationRecords(db,sources.map { it.rootId }.toSet(),setOf(documentId))
            ?: throw Unavailable()
        // A choice for this exact file outranks every folder and root rule (IMPLEMENTATION-BASELINE-23).
        val roots=sources.map { it.rootId }.toSet()
        choose(records.filter { it.scope==ManualMappingScope.Source && it.ancestorDocumentId==documentId && it.sourceRootId.toString() in roots })
            ?: inherited(folders,records,caller,extension(rows,sources.first(),documentId))
    }

    /** The file's lower-case extension from its exact observation, or null. */
    private suspend fun extension(rows: ObservedOutcomeRows, source: ReconciledMappingSource, documentId: String): String? =
        rows.read("scan_observation",listOf(text("displayName",nullable=true,allowEmpty=true)),"generationId=? AND documentId=?",
            listOf(source.generationId.toString(),documentId),1).singleOrNull()?.optionalText(0)?.let(PlatformRecognition::extensionOf)

    private fun inherited(folders: List<Folder>, records: List<ManualMappingRecord>, caller: CoroutineContext,
        extension: String? = null): ReconciledManualMapping {
        // A folder-and-extension choice ("Apply to all") is more specific than a whole-folder one (baseline 23).
        if(extension!=null) for(distance in folders.map { it.distance }.distinct().sorted()) {
            caller.ensureActive()
            val claims=folders.filter { it.distance==distance }
            choose(records.filter { record -> record.scope==ManualMappingScope.AncestorExtension && record.extension==extension && claims.any {
                record.sourceRootId.toString()==it.root && record.ancestorDocumentId==it.document
            } })?.let { return it }
        }
        // Scope specificity precedes distance: an overlapping root rule cannot override a mapped ancestor.
        for(distance in folders.map { it.distance }.distinct().sorted()) {
            caller.ensureActive()
            val claims=folders.filter { it.distance==distance }
            choose(records.filter { record -> record.scope==ManualMappingScope.Ancestor && claims.any {
                record.sourceRootId.toString()==it.root && record.ancestorDocumentId==it.document
            } })?.let { return it }
        }
        for(distance in folders.map { it.distance }.distinct().sorted()) {
            caller.ensureActive()
            val claims=folders.filter { it.isRoot && it.distance==distance }
            choose(records.filter { record -> record.scope==ManualMappingScope.Root && claims.any {
                record.sourceRootId.toString()==it.root
            } })?.let { return it }
        }
        return ReconciledManualMapping.None
    }

    private suspend fun guarded(block: suspend () -> ReconciledManualMapping): ReconciledManualMapping = try { block() }
        catch (_: Unavailable) { ReconciledManualMapping.Unavailable }
        catch (_: ObservedOutcomeInvalid) { ReconciledManualMapping.Unavailable }
        catch (_: android.database.SQLException) { ReconciledManualMapping.Unavailable }

    private fun choose(records: List<ManualMappingRecord>): ReconciledManualMapping? {
        val active = records.filterNot { it.cleared }
        if (active.isEmpty()) return null
        if (records.any { it.cleared } || active.map { it.selectedPlatformId }.toSet().size != 1)
            return ReconciledManualMapping.Conflict(records.toList())
        return ReconciledManualMapping.Selected(requireNotNull(active.first().selectedPlatformId), active.toList())
    }

    private data class Folder(val root: String, val document: String, val distance: Int, val isRoot: Boolean)

    /** Exact current entry scopes only; a root boundary does not invent a parent outside its grant. */
    private suspend fun folders(rows: ObservedOutcomeRows, projection: DescriptorProjectionReadResult.Ready): List<Folder> {
        val scopes = rows.read("reconciliation_observed_root r JOIN reconciliation_observed_descriptor d ON d.candidateGameId=r.candidateGameId AND d.rootId=r.rootId",
            listOf(text("r.rootId",36),text("r.generationId",36),text("r.treeDocumentId")),
            "r.candidateGameId=? AND d.documentId=?",listOf(projection.outcome.candidateGameId.toString(),projection.shape.key.documentId),17)
        if (scopes.none { it.text(0) == projection.outcome.rootId }) throw Unavailable()
        val links = mutableMapOf<String,String>()
        val result = mutableListOf<Folder>()
        for (scope in scopes) result += ancestors(rows,scope.text(0),canonical(scope.text(1)).toString(),scope.text(2),projection.shape.key.documentId,links)
        return result
    }

    private suspend fun ancestors(rows: ObservedOutcomeRows, root: String, generationId: String, tree: String,
        descriptor: String, links: MutableMap<String,String>): List<Folder> {
        val entry = rows.read("scan_observation",listOf(text("parentDocumentId",nullable=true)),
            "generationId=? AND documentId=?",listOf(generationId,descriptor),1).singleOrNull() ?: throw Unavailable()
        var parent = entry.optionalText(0) ?: throw Unavailable()
        var previousDepth: Long? = null
        val seen = hashSetOf<String>()
        val result = mutableListOf<Folder>()
        repeat(128) { distance ->
            if (!seen.add(parent)) throw Unavailable()
            val frontier = rows.read("scan_frontier",listOf(text("parentDocumentId",nullable=true),number("depth"),text("state",32)),
                "generationId=? AND documentId=?",listOf(generationId,parent),1).singleOrNull() ?: throw Unavailable()
            val depth = frontier.number(1)
            if (frontier.text(2) != "complete" || depth < 0 || previousDepth?.let { it != depth + 1 } == true) throw Unavailable()
            result += Folder(root,parent,distance,parent == tree)
            if (parent == tree) {
                if (depth != 0L || frontier.optionalText(0) != null) throw Unavailable()
                return result
            }
            val directory = rows.read("scan_observation",listOf(text("parentDocumentId",nullable=true),text("mimeType",256,true)),
                "generationId=? AND documentId=?",listOf(generationId,parent),1).singleOrNull() ?: throw Unavailable()
            if (directory.optionalText(1) != "vnd.android.document/directory" || directory.optionalText(0) != frontier.optionalText(0)) throw Unavailable()
            val next = directory.optionalText(0) ?: throw Unavailable()
            val prior = links.put(parent,next)
            if (prior != null && prior != next) throw Unavailable()
            parent = next
            previousDepth = depth
        }
        throw Unavailable()
    }

    /** Historical association only; current complete graph/ownership still comes from readProjection. */
    private suspend fun historicalDescriptor(rows: ObservedOutcomeRows, current: DescriptorProjectionReadResult.Ready,
        mapping: ManualMappingRecord): String? {
        val set = requireNotNull(mapping.contentSetId)
        val content = rows.read("content_set c JOIN content_member m ON m.setId=c.setId AND m.ordinal=0",
            listOf(text("c.gameId",36),text("c.rootId",36),number("c.relationshipVersion"),text("m.role",32),
                text("m.documentIdentity"),text("m.relativeLocator",nullable=true),text("m.evidenceHash",64,true)),
            "c.setId=?",listOf(set.toString()),1).singleOrNull() ?: throw Unavailable()
        val document = content.text(4)
        if (document !in current.shape.descriptorDocumentIds()) return null
        val oldCandidate = canonical(content.text(0))
        if (canonical(content.text(1)) != mapping.sourceRootId || content.number(2) !in 1L..2L || content.text(3) != "descriptor" ||
            content.optionalText(5) != null || content.optionalText(6) == null) throw Unavailable()
        val source = rows.read("reconciliation_outcome o JOIN reconciliation_observed_root r ON r.candidateGameId=o.candidateGameId AND r.rootId=o.rootId " +
            "JOIN reconciliation_observed_scope s ON s.candidateGameId=o.candidateGameId JOIN game_identity g ON g.gameId=o.candidateGameId " +
            "JOIN scan_generation n ON n.generationId=o.generationId AND n.rootId=o.rootId " +
            "JOIN reconciliation_observed_descriptor d ON d.candidateGameId=o.candidateGameId AND d.rootId=o.rootId",
            listOf(text("o.rootId",36),number("o.evidenceVersion"),text("o.outcomeKind",32),text("r.androidProfile",256),text("r.providerAuthority",256),
                text("o.generationId",36),text("r.generationId",36),number("o.rootAvailabilityRevision"),number("r.rootAvailabilityRevision"),
                number("o.receiptRevision"),number("r.receiptRevision"),text("d.descriptorEvidenceHash",64),text("g.kind",32),
                text("g.canonicalGameId",36,true),number("g.linkRevision"),number("g.tombstoned"),text("n.rootAndroidProfile",256),
                text("n.rootProviderAuthority",256),text("n.rootTreeDocumentId"),text("r.treeDocumentId"),number("n.rootAvailabilityRevision")),
            "o.candidateGameId=? AND d.documentId=?",listOf(oldCandidate.toString(),document),1).singleOrNull() ?: throw Unavailable()
        if (source.text(3) != source.text(16) || source.text(4) != source.text(17) || source.text(18) != source.text(19) ||
            source.number(7) != source.number(20)) throw Unavailable()
        if (source.text(3) != current.shape.key.androidProfile || source.text(4) != current.shape.key.providerAuthority) return null
        if (source.text(0) != mapping.sourceRootId.toString() || source.number(1) != 2L || source.text(2) != "Recorded" ||
            source.text(5) != source.text(6) || source.number(7) <= 0 || source.number(7) != source.number(8) ||
            source.number(9) <= 0 || source.number(9) != source.number(10) || source.text(11) != content.optionalText(6) ||
            source.text(12) != "local_unclassified" || source.optionalText(13) != null || source.number(14) != 1L || source.number(15) != 0L) throw Unavailable()
        canonical(source.text(5))
        if (mapping.sourceRootId.toString() != current.outcome.rootId && rows.read("reconciliation_observed_descriptor",
            listOf(text("documentId")),"candidateGameId=? AND rootId=? AND documentId=?",
            listOf(current.outcome.candidateGameId.toString(),mapping.sourceRootId.toString(),document),1).isEmpty()) throw Unavailable()
        return document
    }

    private fun canonical(raw: String): UUID = try { UUID.fromString(raw).takeIf { it.toString() == raw } ?: throw Unavailable() }
        catch (_: IllegalArgumentException) { throw Unavailable() }
}
