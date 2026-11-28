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
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID

/** One immutable, non-projection row retained for a candidate-wide reconciliation attempt. */
internal data class DurableReconciliationOutcome(
    val candidateGameId: UUID,
    val rootId: String,
    val generationId: UUID,
    val rootAvailabilityRevision: Long,
    val receiptRevision: Long,
    val provenanceRevision: Long,
    val planDigest: String,
    val assemblyFingerprint: String,
    val kind: RetainedReconciliationOutcomeKind,
    val outcomeRevision: Long,
    val provenanceDescriptorDocumentId: String? = null,
    val evidenceVersion: Long = 1,
)

internal sealed interface ReconciliationOutcomeResult {
    data class Recorded(val value: DurableReconciliationOutcome) : ReconciliationOutcomeResult
    data class AlreadyRecorded(val value: DurableReconciliationOutcome) : ReconciliationOutcomeResult
    data class Conflict(val existing: DurableReconciliationOutcome?) : ReconciliationOutcomeResult
    data object EvidenceIneligible : ReconciliationOutcomeResult
    data object ProvenanceChanged : ReconciliationOutcomeResult
    data object ConstraintRefused : ReconciliationOutcomeResult
    data object CapacityRefused : ReconciliationOutcomeResult
    data object StoreChanged : ReconciliationOutcomeResult
}

/**
 * Store-owned immutable outcome CAS. It records evidence only and never projects, links, counts, or
 * modifies a candidate. A row's outcome revision is always one because a candidate row is never replaced.
 */
internal class ReconciliationOutcomes internal constructor(
    private val store: DurableStore,
    internal val ownerGeneration: UUID,
    private val growthBudget: ReconciliationGrowthBudget = ReconciliationGrowthBudget.forStore(store),
) {
    suspend fun record(
        retained: RetainedReconciliationOutcome,
        expectedRevision: Long?,
    ): ReconciliationOutcomeResult {
        val allowance = prepareGrowth(null)
        return try { store.assetTransaction { meta -> recordInTransaction(this, meta, retained, expectedRevision, allowance) } }
            catch (_: android.database.SQLException) { ReconciliationOutcomeResult.ConstraintRefused }
    }

    internal suspend fun prepareGrowth(layout: UnclassifiedContentLayoutResult.Layout?, additionalPeakBytes: Long = 0): ReconciliationGrowthAllowance =
        growthBudget.capture(layout, additionalPeakBytes)

    internal suspend fun recordInTransaction(
        db: PooledConnection,
        meta: StoreMeta,
        retained: RetainedReconciliationOutcome,
        expectedRevision: Long?,
        allowance: ReconciliationGrowthAllowance,
    ): ReconciliationOutcomeResult = with(db) transaction@{
        if (meta.generation != ownerGeneration.toString()) return@transaction ReconciliationOutcomeResult.StoreChanged
        val fingerprint = ReconciliationOutcomeFingerprint.of(retained)
            ?: return@transaction ReconciliationOutcomeResult.EvidenceIneligible
        if (!currentReceipt(retained.receipt)) return@transaction ReconciliationOutcomeResult.EvidenceIneligible
        val provenance = ReconciliationProvenanceQueries.current(this, retained.provenance.rootId, retained.provenance.descriptorDocumentId)
        if (provenance != retained.provenance) return@transaction ReconciliationOutcomeResult.ProvenanceChanged
        if (!currentCandidate(retained.candidate.gameId)) return@transaction ReconciliationOutcomeResult.EvidenceIneligible

        val current = currentOutcome(retained.candidate.gameId)
        if (current != null && current.evidenceVersion != 1L) return@transaction ReconciliationOutcomeResult.EvidenceIneligible
        val proposed = DurableReconciliationOutcome(
            candidateGameId = retained.candidate.gameId,
            rootId = retained.receipt.rootId,
            generationId = retained.receipt.generationId,
            rootAvailabilityRevision = retained.receipt.rootAvailabilityRevision,
            receiptRevision = retained.receipt.receiptRevision,
            provenanceRevision = retained.provenance.provenanceRevision,
            planDigest = retained.candidate.planDigest,
            assemblyFingerprint = fingerprint,
            kind = retained.kind,
            outcomeRevision = 1,
            provenanceDescriptorDocumentId = retained.provenance.descriptorDocumentId,
        )
        if (current != null) return@transaction if (current == proposed) {
            ReconciliationOutcomeResult.AlreadyRecorded(current)
        } else {
            ReconciliationOutcomeResult.Conflict(current)
        }
        if (expectedRevision != null) return@transaction ReconciliationOutcomeResult.Conflict(null)
        if (!allowance.allowsGrowth()) return@transaction ReconciliationOutcomeResult.CapacityRefused
        usePrepared("INSERT INTO reconciliation_outcome(candidateGameId, rootId, generationId, rootAvailabilityRevision, receiptRevision, provenanceRevision, planDigest, assemblyFingerprint, outcomeKind, outcomeRevision, provenanceDescriptorDocumentId) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)") {
            it.bindText(1, proposed.candidateGameId.toString()); it.bindText(2, proposed.rootId)
            it.bindText(3, proposed.generationId.toString()); it.bindLong(4, proposed.rootAvailabilityRevision)
            it.bindLong(5, proposed.receiptRevision); it.bindLong(6, proposed.provenanceRevision)
            it.bindText(7, proposed.planDigest); it.bindText(8, proposed.assemblyFingerprint)
            it.bindText(9, proposed.kind.name); it.bindLong(10, proposed.outcomeRevision)
            if (proposed.provenanceDescriptorDocumentId == null) it.bindNull(11) else it.bindText(11, proposed.provenanceDescriptorDocumentId)
            it.step()
        }
        val inserted = usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) }
        if (inserted != 1L) throw android.database.sqlite.SQLiteConstraintException("Reconciliation outcome was not inserted")
        requireExactInTransaction(this, proposed)
        ReconciliationOutcomeResult.Recorded(proposed)
    }

    internal suspend fun requireExactInTransaction(db: PooledConnection, expected: DurableReconciliationOutcome) {
        val exact = try { with(db) { currentOutcome(expected.candidateGameId) } == expected }
            catch (_: IllegalArgumentException) { false }
        if (!exact) throw android.database.sqlite.SQLiteConstraintException("Outcome write did not retain the intended row")
    }

    /** Reads outcome presence and capacity under the caller's already-owned transaction. */
    internal suspend fun preflightInTransaction(db: PooledConnection, candidateGameId: UUID,
        allowance: ReconciliationGrowthAllowance): OutcomePreflight = with(db) {
        if (currentOutcome(candidateGameId) != null) OutcomePreflight.Exists
        else if (!allowance.allowsGrowth()) {
            OutcomePreflight.CapacityRefused
        } else OutcomePreflight.Available
    }

    private suspend fun PooledConnection.currentReceipt(receipt: ScanPublicationReceipt): Boolean {
        val receiptCurrent = usePrepared("SELECT COUNT(*) FROM scan_publication_receipt r JOIN library_root root ON root.rootId=r.rootId JOIN scan_generation g ON g.generationId=r.generationId WHERE r.rootId=? AND r.generationId=? AND r.rootAvailabilityRevision=? AND r.receiptRevision=? AND root.availability='available' AND root.availabilityRevision=r.rootAvailabilityRevision AND g.state='complete_staged'") {
            it.bindText(1, receipt.rootId); it.bindText(2, receipt.generationId.toString())
            it.bindLong(3, receipt.rootAvailabilityRevision); it.bindLong(4, receipt.receiptRevision)
            check(it.step()); it.getLong(0) == 1L
        }
        if (!receiptCurrent) return false
        val noUnfinishedFrontier = usePrepared("SELECT COUNT(*) FROM scan_frontier WHERE generationId=? AND state IN ('pending', 'leased')") {
            it.bindText(1, receipt.generationId.toString()); check(it.step()); it.getLong(0) == 0L
        }
        return noUnfinishedFrontier && usePrepared("SELECT COUNT(*) FROM scan_admission_checkpoint WHERE rootId=? AND generationId=? AND phase='terminal' AND terminalReason='completed_frontier'") {
            it.bindText(1, receipt.rootId); it.bindText(2, receipt.generationId.toString())
            check(it.step()); it.getLong(0) == 1L
        }
    }

    private suspend fun PooledConnection.currentCandidate(id: UUID): Boolean = usePrepared(
        "SELECT COUNT(*) FROM game_identity WHERE gameId=? AND kind='local_unclassified' AND canonicalGameId IS NULL AND linkRevision=1 AND tombstoned=0",
    ) { it.bindText(1, id.toString()); check(it.step()); it.getLong(0) == 1L }

    private suspend fun PooledConnection.currentOutcome(id: UUID): DurableReconciliationOutcome? = usePrepared(
        "SELECT rootId, generationId, rootAvailabilityRevision, receiptRevision, provenanceRevision, planDigest, assemblyFingerprint, outcomeKind, outcomeRevision, provenanceDescriptorDocumentId, CASE WHEN typeof(evidenceVersion)='integer' THEN evidenceVersion ELSE 0 END FROM reconciliation_outcome WHERE candidateGameId=?",
    ) {
        it.bindText(1, id.toString())
        if (!it.step()) null else DurableReconciliationOutcome(id, it.getText(0), UUID.fromString(it.getText(1)),
            it.getLong(2), it.getLong(3), it.getLong(4), it.getText(5), it.getText(6),
            RetainedReconciliationOutcomeKind.valueOf(it.getText(7)), it.getLong(8), if (it.isNull(9)) null else it.getText(9), it.getLong(10))
    }

}

internal enum class OutcomePreflight { Available, Exists, CapacityRefused }

/** Canonical bounded digest of complete owner evidence. It contains no source locator or UI metadata. */
internal object ReconciliationOutcomeFingerprint {
    fun of(retained: RetainedReconciliationOutcome): String? {
        if (retained.candidate.planDigest != retained.provenance.planDigest ||
            retained.receipt.rootId != retained.provenance.rootId ||
            retained.receipt.generationId != retained.provenance.generationId ||
            retained.receipt.rootAvailabilityRevision != retained.provenance.rootAvailabilityRevision ||
            retained.receipt.receiptRevision != retained.provenance.receiptRevision ||
            retained.provenance.provenanceRevision <= 0 || retained.competitorSets.isEmpty() ||
            retained.competitorSets.size > RelationshipCompetitorAggregation.MAX_RELATIONSHIPS) return null
        if (retained.provenance.descriptorDocumentId != null &&
            retained.competitorSets.singleOrNull()?.descriptorDocumentId != retained.provenance.descriptorDocumentId) return null
        val ordered = retained.competitorSets.sortedBy { it.descriptorDocumentId }
        if (ordered != retained.competitorSets || ordered.map { it.descriptorDocumentId }.distinct().size != ordered.size) return null
        val canonical = bytes { output ->
            output.writeText("goldenage-retro/reconciliation-outcome-assembly/v1")
            ordered.forEach { set ->
                if (set.candidateReceipt != retained.receipt || !set.coverageComplete || set.descriptorDocumentId.isBlank() ||
                    !hex(set.relationshipFingerprint) || set.competitors.size > RelationshipCompetitorAggregation.MAX_COMPETITORS_PER_RELATIONSHIP) {
                    throw IllegalArgumentException()
                }
                output.writeText(set.descriptorDocumentId); output.writeText(set.relationshipFingerprint)
                val competitors = set.competitors.sortedBy { it.receipt.rootId }
                if (competitors != set.competitors || competitors.map { it.receipt.rootId }.distinct().size != competitors.size) throw IllegalArgumentException()
                output.writeInt(competitors.size)
                competitors.forEach { competitor ->
                    if (competitor.receipt.rootId == retained.receipt.rootId || competitor.descriptorDocumentId.isBlank() ||
                        !hex(competitor.relationshipFingerprint)) throw IllegalArgumentException()
                    output.writeText(competitor.receipt.rootId); output.writeText(competitor.receipt.generationId.toString())
                    output.writeLong(competitor.receipt.rootAvailabilityRevision); output.writeLong(competitor.receipt.receiptRevision)
                    output.writeText(competitor.descriptorDocumentId); output.writeText(competitor.relationshipFingerprint)
                    val proof = competitor.proof
                    output.writeBoolean(proof != null)
                    if (proof != null) {
                        output.writeText(proof.proof.firstRootId); output.writeText(proof.proof.secondRootId)
                        output.writeText(proof.proof.relation.name); output.writeText(proof.proof.proofKind.name)
                        output.writeLong(proof.proof.proofRevision); output.writeLong(proof.firstAvailabilityRevision)
                        output.writeLong(proof.secondAvailabilityRevision)
                    }
                }
            }
        } ?: return null
        return MessageDigest.getInstance("SHA-256").digest(canonical).joinToString("") { byte -> "%02x".format(byte.toInt() and 255) }
    }

    private fun bytes(write: (DataOutputStream) -> Unit): ByteArray? = try {
        ByteArrayOutputStream().use { buffer -> DataOutputStream(buffer).use(write); buffer.toByteArray() }
    } catch (_: IllegalArgumentException) { null }
    private fun DataOutputStream.writeText(value: String) { val valueBytes = value.toByteArray(Charsets.UTF_8); writeInt(valueBytes.size); write(valueBytes) }
    private fun hex(value: String): Boolean = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
}
