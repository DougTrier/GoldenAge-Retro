/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class ClassificationEvidenceSource { ExplicitMapping, ValidatedReader, LocalIdentity, RuleHint }
internal enum class ClassificationProposalOutcome { Resolved, NeedsPlatform, Conflict, Unsupported, Invalid, LimitReached }
internal enum class ClassificationMappingScope { None, ContentSet, Ancestor, Root, Source, AncestorExtension }

/** Immutable evidence proposal; selectedPlatformId records a conclusion but never assigns it. */
internal data class ClassificationProposal(
    val proposalId: UUID,
    val candidateGameId: UUID,
    val outcomeRevision: Long,
    val outcomeFingerprint: String,
    val source: ClassificationEvidenceSource,
    val sourceVersion: String,
    val evidenceDigest: String,
    val variantScope: String?,
    val mappingScope: ClassificationMappingScope,
    val expectedMappingRevision: Long?,
    val outcome: ClassificationProposalOutcome,
    val selectedPlatformId: String?,
    val platformIds: List<String>,
    val mappingId: UUID? = null,
)

internal sealed interface ClassificationProposalResult {
    data class Recorded(val value: ClassificationProposal) : ClassificationProposalResult
    data class AlreadyRecorded(val value: ClassificationProposal) : ClassificationProposalResult
    data class Conflict(val existing: ClassificationProposal?) : ClassificationProposalResult
    data object EvidenceIneligible : ClassificationProposalResult
    data object MappingChanged : ClassificationProposalResult
    data object CapacityRefused : ClassificationProposalResult
    data object ConstraintRefused : ClassificationProposalResult
    data object StoreChanged : ClassificationProposalResult
}

/**
 * The structural contract every proposal must satisfy, shared rather than duplicated.
 *
 * It lives here, outside the store, because a producer needs to be held to the same rule the
 * store enforces. Restating these conditions in a writer would let the two drift, and the drift
 * would surface as `EvidenceIneligible` at runtime -- a refusal with no explanation of which
 * condition failed, which is the expensive way to discover a contract mismatch.
 *
 * Note that platformIds is never empty. A proposal is a statement about candidate platforms, so
 * a candidate with no candidates at all is an observation rather than a proposal; see
 * [ClassificationProposalDraft].
 */
internal fun ClassificationProposal.structurallyValid(): Boolean {
    val platforms = platformIds
    if (outcomeRevision <= 0 || !hexDigest(outcomeFingerprint) || sourceVersion.isBlank() || !hexDigest(evidenceDigest) ||
        platforms.size !in 1..16 || platforms != platforms.sorted() || platforms.distinct().size != platforms.size ||
        platforms.any { it.isBlank() }
    ) return false
    if ((mappingId == null) != (mappingScope == ClassificationMappingScope.None) ||
        (mappingId == null) != (expectedMappingRevision == null)
    ) return false
    return when (outcome) {
        ClassificationProposalOutcome.Resolved -> selectedPlatformId != null && platforms == listOf(selectedPlatformId)
        else -> selectedPlatformId == null
    }
}

internal fun hexDigest(value: String) = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

/** Store-owned immutable evidence CAS. It deliberately lacks assignment, link, count and projection authority. */
internal class ClassificationProposals internal constructor(private val store: DurableStore, internal val ownerGeneration: UUID) {
    suspend fun record(value: ClassificationProposal): ClassificationProposalResult {
        val caller = currentCoroutineContext()
        return try { store.assetTransaction { meta ->
        caller.ensureActive()
        if (meta.generation != ownerGeneration.toString()) return@assetTransaction ClassificationProposalResult.StoreChanged
        if (!valid(value)) return@assetTransaction ClassificationProposalResult.EvidenceIneligible
        if (!mappingCurrent(value)) return@assetTransaction ClassificationProposalResult.MappingChanged
        if (!currentReady(value, meta, caller)) return@assetTransaction ClassificationProposalResult.EvidenceIneligible
        val existing = proposal(value.proposalId)
        if (existing != null) return@assetTransaction if (existing == value) ClassificationProposalResult.AlreadyRecorded(existing)
        else ClassificationProposalResult.Conflict(existing)
        val count = usePrepared("SELECT COUNT(*) FROM classification_proposal") { check(it.step()); it.getLong(0) }
        if (count >= MAX_PROPOSALS) return@assetTransaction ClassificationProposalResult.CapacityRefused
        usePrepared("INSERT INTO classification_proposal VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?)") {
            it.bindText(1, value.proposalId.toString()); it.bindText(2, value.candidateGameId.toString()); it.bindLong(3, value.outcomeRevision)
            it.bindText(4, value.outcomeFingerprint); it.bindText(5, value.source.name); it.bindText(6, value.sourceVersion)
            it.bindText(7, value.evidenceDigest); if (value.variantScope == null) it.bindNull(8) else it.bindText(8, value.variantScope)
            it.bindText(9, value.mappingScope.name); if (value.expectedMappingRevision == null) it.bindNull(10) else it.bindLong(10, value.expectedMappingRevision); it.bindText(11, value.outcome.name)
            if (value.selectedPlatformId == null) it.bindNull(12) else it.bindText(12, value.selectedPlatformId)
            if (value.mappingId == null) it.bindNull(13) else it.bindText(13, value.mappingId.toString()); it.step()
        }
        requireOneWrite()
        value.platformIds.forEachIndexed { ordinal, platform -> usePrepared("INSERT INTO classification_proposal_candidate VALUES (?, ?, ?)") {
            it.bindText(1, value.proposalId.toString()); it.bindLong(2, ordinal.toLong()); it.bindText(3, platform); it.step()
        }; requireOneWrite() }
        if (proposal(value.proposalId) != value || !exactCandidates(value))
            throw android.database.sqlite.SQLiteConstraintException("Classification proposal readback mismatch")
        if (!currentReady(value, meta, caller)) throw android.database.sqlite.SQLiteConstraintException("Outcome changed during classification write")
        caller.ensureActive()
        ClassificationProposalResult.Recorded(value)
    } } catch (_: android.database.SQLException) { ClassificationProposalResult.ConstraintRefused }
    }

    private suspend fun androidx.room.PooledConnection.requireOneWrite() {
        if (usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) } != 1L)
            throw android.database.sqlite.SQLiteConstraintException("Classification proposal write not acknowledged")
    }

    private suspend fun androidx.room.PooledConnection.exactCandidates(value: ClassificationProposal): Boolean =
        usePrepared("SELECT ordinal, platformId FROM classification_proposal_candidate WHERE proposalId=? ORDER BY ordinal") {
            it.bindText(1, value.proposalId.toString())
            var index = 0
            while (it.step()) {
                if (index >= value.platformIds.size || it.getLong(0) != index.toLong() ||
                    it.getText(1) != value.platformIds[index]) return@usePrepared false
                index++
            }
            index == value.platformIds.size
        }

    private suspend fun androidx.room.PooledConnection.currentReady(value: ClassificationProposal, meta: StoreMeta, caller: CoroutineContext): Boolean {
        val observed = usePrepared("SELECT 1 FROM reconciliation_outcome WHERE candidateGameId=? AND typeof(evidenceVersion)='integer' AND evidenceVersion=2") {
            it.bindText(1, value.candidateGameId.toString()); it.step()
        }
        if (observed) {
            val result = CurrentReconciliationOutcomes(store, ownerGeneration).readInTransaction(this, meta, value.candidateGameId, caller)
                as? CurrentReconciliationOutcomeResult.Ready ?: return false
            return result.value.outcome.outcomeRevision == value.outcomeRevision && result.value.outcome.assemblyFingerprint == value.outcomeFingerprint
        }
        return usePrepared(
        "SELECT COUNT(*) FROM reconciliation_outcome o JOIN game_identity game ON game.gameId=o.candidateGameId JOIN scan_publication_receipt r ON r.rootId=o.rootId AND r.generationId=o.generationId AND r.rootAvailabilityRevision=o.rootAvailabilityRevision AND r.receiptRevision=o.receiptRevision JOIN library_root root ON root.rootId=o.rootId AND root.availability='available' AND root.availabilityRevision=o.rootAvailabilityRevision JOIN scan_generation g ON g.generationId=o.generationId AND g.state='complete_staged' WHERE ${ReconciliationProvenanceQueries.CURRENT_OUTCOME} AND o.candidateGameId=? AND o.outcomeRevision=? AND o.assemblyFingerprint=? AND o.outcomeKind IN ('Recorded','AlreadyRecorded') AND game.kind='local_unclassified' AND game.canonicalGameId IS NULL AND game.linkRevision=1 AND game.tombstoned=0 AND NOT EXISTS (SELECT 1 FROM scan_frontier f WHERE f.generationId=o.generationId AND f.state IN ('pending','leased')) AND EXISTS (SELECT 1 FROM scan_admission_checkpoint c WHERE c.rootId=o.rootId AND c.generationId=o.generationId AND c.phase='terminal' AND c.terminalReason='completed_frontier')",
    ) { it.bindText(1, value.candidateGameId.toString()); it.bindLong(2, value.outcomeRevision); it.bindText(3, value.outcomeFingerprint); check(it.step()); it.getLong(0) == 1L }
    }

    private suspend fun androidx.room.PooledConnection.proposal(id: UUID): ClassificationProposal? {
        val head = usePrepared("SELECT candidateGameId, outcomeRevision, outcomeFingerprint, sourceKind, sourceVersion, evidenceDigest, variantScope, mappingScope, expectedMappingRevision, outcomeKind, selectedPlatformId, mappingId FROM classification_proposal WHERE proposalId=?") {
            it.bindText(1, id.toString()); if (!it.step()) null else listOf(it.getText(0), it.getLong(1).toString(), it.getText(2), it.getText(3), it.getText(4), it.getText(5), if (it.isNull(6)) null else it.getText(6), it.getText(7), if (it.isNull(8)) null else it.getLong(8).toString(), it.getText(9), if (it.isNull(10)) null else it.getText(10), if (it.isNull(11)) null else it.getText(11))
        } ?: return null
        val platforms = usePrepared("SELECT platformId FROM classification_proposal_candidate WHERE proposalId=? ORDER BY ordinal") { it.bindText(1, id.toString()); buildList { while (it.step()) add(it.getText(0)) } }
        val candidate = head[0] ?: return null; val revision = head[1]?.toLongOrNull() ?: return null
        val fingerprint = head[2] ?: return null; val source = head[3] ?: return null; val sourceVersion = head[4] ?: return null
        val digest = head[5] ?: return null; val mapping = head[7] ?: return null; val outcome = head[9] ?: return null
        return runCatching { ClassificationProposal(id, UUID.fromString(candidate), revision, fingerprint,
            ClassificationEvidenceSource.valueOf(source), sourceVersion, digest, head[6],
            ClassificationMappingScope.valueOf(mapping), head[8]?.toLong(), ClassificationProposalOutcome.valueOf(outcome), head[10], platforms, head[11]?.let(UUID::fromString)) }.getOrNull()
    }

    private fun valid(value: ClassificationProposal): Boolean = value.structurallyValid()
    private suspend fun androidx.room.PooledConnection.mappingCurrent(value: ClassificationProposal): Boolean {
        if (value.mappingId == null) return value.mappingScope == ClassificationMappingScope.None && value.expectedMappingRevision == null
        return usePrepared("SELECT COUNT(*) FROM manual_mapping m JOIN manual_mapping_revision r ON r.mappingId=m.mappingId JOIN reconciliation_outcome o ON o.rootId=m.sourceRootId WHERE m.mappingId=? AND m.scopeKind=? AND r.mappingRevision=? AND r.mappingRevision=(SELECT MAX(last.mappingRevision) FROM manual_mapping_revision last WHERE last.mappingId=m.mappingId) AND r.cleared=0 AND r.selectedPlatformId=? AND o.candidateGameId=? AND o.outcomeRevision=? AND o.assemblyFingerprint=?") {
            it.bindText(1, value.mappingId.toString()); it.bindText(2, value.mappingScope.name); it.bindLong(3, requireNotNull(value.expectedMappingRevision)); it.bindText(4, requireNotNull(value.selectedPlatformId)); it.bindText(5, value.candidateGameId.toString()); it.bindLong(6, value.outcomeRevision); it.bindText(7, value.outcomeFingerprint); check(it.step()); it.getLong(0) == 1L
        }
    }
    private companion object { const val MAX_PROPOSALS = 1024L }
}
