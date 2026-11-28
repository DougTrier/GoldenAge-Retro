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

internal data class RootReconciliationProvenance(val rootId: String, val generationId: UUID,
    val rootAvailabilityRevision: Long, val receiptRevision: Long, val planDigest: String, val provenanceRevision: Long, val descriptorDocumentId: String? = null) {
    // Pure closure plans are not admission authority until their complete ownership chain is wired.
    fun matchesPlanScope(plan: DescriptorRelationshipPlan): Boolean = plan.entryDescriptorDocumentId == null &&
        (descriptorDocumentId == null ||
            (plan.relationships.size == 1 && plan.relationships.single().descriptorDocumentId == descriptorDocumentId))

    /** Independently current rows are insufficient when a receipt has advanced ahead of provenance. */
    fun isBoundTo(receipt: ScanPublicationReceipt): Boolean = rootId == receipt.rootId &&
        generationId == receipt.generationId && rootAvailabilityRevision == receipt.rootAvailabilityRevision &&
        receiptRevision == receipt.receiptRevision && provenanceRevision > 0L && planDigest.isNotBlank()
}
internal sealed interface RootReconciliationProvenanceResult {
    data class Recorded(val value: RootReconciliationProvenance) : RootReconciliationProvenanceResult
    data class Changed(val value: RootReconciliationProvenance?) : RootReconciliationProvenanceResult
    data object ConstraintRefused : RootReconciliationProvenanceResult
    data object Ineligible : RootReconciliationProvenanceResult
    data object StoreChanged : RootReconciliationProvenanceResult
}

/** Receipt/plan provenance only. It does not access any content table. */
internal class RootReconciliationProvenances internal constructor(private val store: DurableStore, internal val ownerGeneration: UUID) {
    /** CAS applies only to the exact descriptor; legacy root-wide provenance is never modified. */
    suspend fun recordDescriptor(plan: DescriptorRelationshipPlan, expectedRevision: Long?): RootReconciliationProvenanceResult =
        try { store.assetTransaction { meta ->
            if (meta.generation != ownerGeneration.toString()) return@assetTransaction RootReconciliationProvenanceResult.StoreChanged
            val relationship = plan.relationships.singleOrNull() ?: return@assetTransaction RootReconciliationProvenanceResult.Ineligible
            if (relationship.descriptorDocumentId.isBlank() || relationship.descriptorDocumentId.length > 4_096 ||
                relationship.members.size !in 1..64 || relationship.tracks.size > 4_096) return@assetTransaction RootReconciliationProvenanceResult.Ineligible
            recordScopedInTransaction(this, plan, relationship.descriptorDocumentId, expectedRevision)
        } } catch (_: android.database.SQLException) { RootReconciliationProvenanceResult.ConstraintRefused }

    /** Called only after original discovery/source/ownership validation by the observed writer. */
    internal suspend fun recordObservedInTransaction(db: androidx.room.PooledConnection, meta: StoreMeta,
        plan: DescriptorRelationshipPlan, expectedRevision: Long?): RootReconciliationProvenanceResult {
        if (meta.generation != ownerGeneration.toString()) return RootReconciliationProvenanceResult.StoreChanged
        val entry = plan.entryDescriptorDocumentId ?: plan.relationships.singleOrNull()?.descriptorDocumentId
            ?: return RootReconciliationProvenanceResult.Ineligible
        if (DescriptorClosurePlans.validate(plan.copy(entryDescriptorDocumentId = entry), allowSingleton = true) != null) {
            return RootReconciliationProvenanceResult.Ineligible
        }
        return recordScopedInTransaction(db, plan, entry, expectedRevision)
    }

    private suspend fun recordScopedInTransaction(db: androidx.room.PooledConnection, plan: DescriptorRelationshipPlan,
        descriptorDocumentId: String, expectedRevision: Long?): RootReconciliationProvenanceResult = with(db) {
            val candidate = UnclassifiedLocalGameIdentity.candidate(plan, 1) as? UnclassifiedLocalGameIdentityResult.Candidate
                ?: return@with RootReconciliationProvenanceResult.Ineligible
            val receipt = plan.receipt
            val eligible = usePrepared("SELECT 1 FROM scan_publication_receipt r JOIN library_root root ON root.rootId=r.rootId JOIN scan_generation g ON g.generationId=r.generationId WHERE r.rootId=? AND r.generationId=? AND r.rootAvailabilityRevision=? AND r.receiptRevision=? AND root.availability='available' AND root.availabilityRevision=r.rootAvailabilityRevision AND g.state='complete_staged' AND NOT EXISTS (SELECT 1 FROM scan_frontier f WHERE f.generationId=g.generationId AND f.state IN ('pending','leased')) AND EXISTS (SELECT 1 FROM scan_admission_checkpoint c WHERE c.rootId=r.rootId AND c.generationId=g.generationId AND c.phase='terminal' AND c.terminalReason='completed_frontier')") {
                it.bindText(1, receipt.rootId); it.bindText(2, receipt.generationId.toString()); it.bindLong(3, receipt.rootAvailabilityRevision); it.bindLong(4, receipt.receiptRevision); it.step()
            }
            if (!eligible) return@with RootReconciliationProvenanceResult.Ineligible
            val current = ReconciliationProvenanceQueries.current(this, receipt.rootId, descriptorDocumentId)
            if (current != null && current.provenanceRevision <= 0) return@with RootReconciliationProvenanceResult.Ineligible
            if (current?.isBoundTo(receipt) == true && current.planDigest == candidate.value.planDigest) {
                return@with RootReconciliationProvenanceResult.Recorded(current)
            }
            if (current?.provenanceRevision != expectedRevision) return@with RootReconciliationProvenanceResult.Changed(current)
            if (current?.provenanceRevision == Long.MAX_VALUE) return@with RootReconciliationProvenanceResult.Ineligible
            val next = RootReconciliationProvenance(receipt.rootId, receipt.generationId, receipt.rootAvailabilityRevision,
                receipt.receiptRevision, candidate.value.planDigest, (current?.provenanceRevision ?: 0) + 1, descriptorDocumentId)
            usePrepared("INSERT INTO descriptor_reconciliation_provenance(rootId,descriptorDocumentId,generationId,rootAvailabilityRevision,receiptRevision,planDigest,provenanceRevision) VALUES (?,?,?,?,?,?,?) ON CONFLICT(rootId,descriptorDocumentId) DO UPDATE SET generationId=excluded.generationId,rootAvailabilityRevision=excluded.rootAvailabilityRevision,receiptRevision=excluded.receiptRevision,planDigest=excluded.planDigest,provenanceRevision=excluded.provenanceRevision") {
                it.bindText(1, next.rootId); it.bindText(2, descriptorDocumentId); it.bindText(3, next.generationId.toString())
                it.bindLong(4, next.rootAvailabilityRevision); it.bindLong(5, next.receiptRevision); it.bindText(6, next.planDigest); it.bindLong(7, next.provenanceRevision); it.step()
            }
            requireStored(this, next)
            RootReconciliationProvenanceResult.Recorded(next)
    }

    suspend fun record(receipt: ScanPublicationReceipt, planDigest: String, expectedRevision: Long?): RootReconciliationProvenanceResult = try { store.assetTransaction { meta ->
        if (meta.generation != ownerGeneration.toString()) return@assetTransaction RootReconciliationProvenanceResult.StoreChanged
        if (planDigest.isBlank()) return@assetTransaction RootReconciliationProvenanceResult.Ineligible
        val eligible = usePrepared("SELECT 1 FROM scan_publication_receipt r JOIN library_root root ON root.rootId = r.rootId WHERE r.rootId = ? AND r.generationId = ? AND r.rootAvailabilityRevision = ? AND r.receiptRevision = ? AND root.availability = 'available' AND root.availabilityRevision = r.rootAvailabilityRevision") {
            it.bindText(1, receipt.rootId); it.bindText(2, receipt.generationId.toString()); it.bindLong(3, receipt.rootAvailabilityRevision); it.bindLong(4, receipt.receiptRevision); it.step()
        }
        if (!eligible) return@assetTransaction RootReconciliationProvenanceResult.Ineligible
        val current = ReconciliationProvenanceQueries.current(this, receipt.rootId, null)
        if (current != null && current.provenanceRevision <= 0) return@assetTransaction RootReconciliationProvenanceResult.Ineligible
        if (current?.generationId == receipt.generationId && current.rootAvailabilityRevision == receipt.rootAvailabilityRevision && current.receiptRevision == receipt.receiptRevision && current.planDigest == planDigest) return@assetTransaction RootReconciliationProvenanceResult.Recorded(current)
        if (current?.provenanceRevision != expectedRevision) return@assetTransaction RootReconciliationProvenanceResult.Changed(current)
        if (current?.provenanceRevision == Long.MAX_VALUE) return@assetTransaction RootReconciliationProvenanceResult.Ineligible
        val next = RootReconciliationProvenance(receipt.rootId, receipt.generationId, receipt.rootAvailabilityRevision, receipt.receiptRevision, planDigest, (current?.provenanceRevision ?: 0) + 1)
        if (current == null) usePrepared("INSERT INTO root_reconciliation_provenance VALUES (?, ?, ?, ?, ?, ?)") { it.bindText(1,next.rootId); it.bindText(2,next.generationId.toString()); it.bindLong(3,next.rootAvailabilityRevision); it.bindLong(4,next.receiptRevision); it.bindText(5,next.planDigest); it.bindLong(6,next.provenanceRevision); it.step() }
        else usePrepared("UPDATE root_reconciliation_provenance SET generationId=?, rootAvailabilityRevision=?, receiptRevision=?, planDigest=?, provenanceRevision=? WHERE rootId=? AND provenanceRevision=?") { it.bindText(1,next.generationId.toString()); it.bindLong(2,next.rootAvailabilityRevision); it.bindLong(3,next.receiptRevision); it.bindText(4,next.planDigest); it.bindLong(5,next.provenanceRevision); it.bindText(6,next.rootId); it.bindLong(7,current.provenanceRevision); it.step() }
        requireStored(this, next)
        return@assetTransaction RootReconciliationProvenanceResult.Recorded(next)
    } } catch (_: android.database.SQLException) { RootReconciliationProvenanceResult.ConstraintRefused }

    private suspend fun requireStored(db: androidx.room.PooledConnection, expected: RootReconciliationProvenance) {
        val changed = db.usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) }
        val exact = changed == 1L && try { ReconciliationProvenanceQueries.current(db, expected.rootId, expected.descriptorDocumentId) == expected }
            catch (_: IllegalArgumentException) { false }
        if (!exact) throw android.database.sqlite.SQLiteConstraintException("Provenance write did not retain the intended row")
    }
}
