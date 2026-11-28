/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import androidx.room.PooledConnection
import java.security.MessageDigest
import java.util.UUID

/**
 * Reservation-only SQL under the journal's IMMEDIATE transaction and single writer.
 * Does not certify the ordinary binding revision or create external use authority.
 */
internal object VaultAdmission {
    class Reserved(val generation: VaultSql.Generation, val provision: KeyReservation?)

    suspend fun reserve(
        db: PooledConnection,
        meta: VaultSql.Meta,
        request: SecretRequest,
        mac: ByteArray,
        encodedBytes: Long,
    ): Reserved {
        val identity = request.identity
        val known = VaultSql.operation(db, identity.epoch, identity.operation)
        if (known != null) {
            if (!MessageDigest.isEqual(known.mac, mac)) reject(VaultJournalFailure.Conflict)
            val binding = VaultSql.binding(db, identity.binding)
            VaultSql.requireState(binding != null && binding.purpose == identity.purpose.wire.toInt())
            VaultSql.requireState(known.binding == identity.binding && known.kind == identity.kind.wire.toInt() &&
                known.expectedBinding == identity.expectedBindingRevision && known.expectedSecret == identity.expectedSecretRevision)
            val generation = VaultSql.generation(db, known.generation)
            if (generation.state in VaultSql.REVOKING..VaultSql.FORGOTTEN && generation.lastError in setOf(VaultSql.REPLACED, VaultSql.EXPLICIT_FORGET)) {
                VaultSql.requireState(known.phase == VaultSql.ACTIVE && known.terminal == VaultSql.ACTIVATED &&
                    generation.binding == identity.binding && generation.originEpoch == identity.epoch &&
                    generation.originOperation == identity.operation && generation.revision == identity.expectedSecretRevision + 1)
                reject(VaultJournalFailure.Revoked)
            }
            VaultSql.requireState(generation.binding == identity.binding && generation.state == known.phase &&
                generation.revision == identity.expectedSecretRevision + 1 && generation.bytes == encodedBytes &&
                generation.originEpoch == identity.epoch && generation.originOperation == identity.operation)
            if (generation.state in VaultSql.REVOKING..VaultSql.FORGOTTEN) reject(VaultJournalFailure.Revoked)
            VaultSql.requireState(generation.lastError == null)
            if (known.phase !in VaultSql.RESERVED..VaultSql.STAGED) reject(VaultJournalFailure.UnsupportedState)
            return Reserved(generation, null)
        }
        val binding = VaultSql.binding(db, identity.binding)
        if (binding != null && binding.purpose != identity.purpose.wire.toInt()) reject(VaultJournalFailure.Conflict)
        // Deliberately counts a saved draft too: one open receipt per binding keeps one draft, one generation.
        if (VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_operations WHERE binding=? AND terminalResult IS NULL") {
            bindBlob(1, VaultSql.bytes(identity.binding))
        } != 0L) reject(VaultJournalFailure.Busy)
        val current = binding?.currentGeneration?.let { VaultSql.generation(db, it) }
        val lastRevision = binding?.secretRevision ?: 0L
        if (lastRevision != identity.expectedSecretRevision) reject(VaultJournalFailure.Conflict)
        if (current == null && lastRevision > 0) requireCompletedForget(db, checkNotNull(binding), identity.binding)
        else VaultSql.requireState((current == null) == (lastRevision == 0L))
        if (current != null) VaultSql.requireState(current.binding == identity.binding && current.state == 4 && current.revision == lastRevision)
        checkBudgets(db, meta, request, binding == null, encodedBytes)
        val token = KeyReservation.fresh()
        val generation = VaultSql.Generation(UUID.randomUUID(), identity.binding, identity.expectedSecretRevision + 1,
            token.key, UUID.randomUUID(), VaultSql.RESERVED, encodedBytes, identity.epoch, identity.operation)
        if (binding == null) VaultSql.execute(db,
            "INSERT INTO secret_bindings(binding,purpose,bindingRevision,currentGeneration) VALUES(?,?,0,NULL)",
        ) { bindBlob(1, VaultSql.bytes(identity.binding)); bindLong(2, identity.purpose.wire.toLong()) }
        VaultSql.execute(db,
            "INSERT INTO secret_operations(epoch,operation,ordinal,kind,binding,expectedBindingRevision,expectedSecretRevision," +
                "requestMac,generation,phase,ordinaryReferenceReceipt,terminalResult,encodedBytes) VALUES(?,?,?,?,?,?,?,?,?,1,NULL,NULL,512)",
        ) {
            bindBlob(1, VaultSql.bytes(identity.epoch)); bindBlob(2, VaultSql.bytes(identity.operation))
            bindLong(3, meta.nextOrdinal); bindLong(4, identity.kind.wire.toLong()); bindBlob(5, VaultSql.bytes(identity.binding))
            bindLong(6, identity.expectedBindingRevision); bindLong(7, identity.expectedSecretRevision)
            bindBlob(8, mac); bindBlob(9, VaultSql.bytes(generation.id))
        }
        VaultSql.execute(db,
            "INSERT INTO secret_generations(generation,binding,secretRevision,keyId,recordId,envelopeVersion,state,originEpoch," +
                "originOperation,encodedBytes,lastError) VALUES(?,?,?,?,?,1,1,?,?,?,NULL)",
        ) {
            bindBlob(1, VaultSql.bytes(generation.id)); bindBlob(2, VaultSql.bytes(generation.binding))
            bindLong(3, generation.revision); bindBlob(4, VaultSql.bytes(generation.key.id)); bindBlob(5, VaultSql.bytes(generation.record))
            bindBlob(6, VaultSql.bytes(identity.epoch)); bindBlob(7, VaultSql.bytes(identity.operation)); bindLong(8, encodedBytes)
        }
        VaultSql.execute(db, "UPDATE vault_meta SET revision=revision+1,nextOrdinal=nextOrdinal+1 WHERE id=1")
        return Reserved(generation, token)
    }

    private suspend fun checkBudgets(
        db: PooledConnection, meta: VaultSql.Meta, request: SecretRequest, newBinding: Boolean, encodedBytes: Long,
    ) {
        if (meta.revision >= Long.MAX_VALUE - 1 || meta.nextOrdinal == Long.MAX_VALUE ||
            request.identity.expectedSecretRevision == Long.MAX_VALUE) reject(VaultJournalFailure.BudgetExceeded)
        checkReceiptCapacity(db, meta, request.identity.epoch, revocation = false)
        val generations = VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_generations")
        if (generations >= 352) reject(VaultJournalFailure.BudgetExceeded)
        // Validate every accounting row before aggregation: corruption must not subtract
        // from the budget or overflow SUM. Counts above already bound generation work.
        VaultSql.requireState(VaultSql.scalar(db,
            "SELECT EXISTS(SELECT 1 FROM secret_generations WHERE typeof(encodedBytes)!='integer' " +
                "OR encodedBytes<38 OR encodedBytes>65558)") == 0L)
        val records = VaultSql.scalar(db, "SELECT COALESCE(SUM(encodedBytes),0) FROM secret_generations")
        if (records > 24L * 1024 * 1024 - encodedBytes) reject(VaultJournalFailure.BudgetExceeded)
        if (newBinding) {
            val drafts = request.identity.purpose == SecretPurpose.SecretDraft
            val count = VaultSql.scalar(db, if (drafts) "SELECT COUNT(*) FROM secret_bindings WHERE purpose=3"
                else "SELECT COUNT(*) FROM secret_bindings WHERE purpose IN (1,2)")
            if (count >= if (drafts) 32 else 128) reject(VaultJournalFailure.BudgetExceeded)
        }
    }

    /**
     * Reserve eight pending and160 per-epoch receipt slots for explicit revocation work. The pending
     * budget is for work in flight only: saved drafts, at most one per draft binding and so bounded by
     * the separate32-draft budget, never consume it (INV-383).
     */
    suspend fun checkReceiptCapacity(db: PooledConnection, meta: VaultSql.Meta, epoch: UUID, revocation: Boolean) {
        if (meta.revision >= Long.MAX_VALUE - 1 || meta.nextOrdinal == Long.MAX_VALUE) reject(VaultJournalFailure.BudgetExceeded)
        val pending = VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_operations WHERE ${VaultSql.IN_FLIGHT}")
        if (pending >= if (revocation) 32 else 24) reject(VaultJournalFailure.BudgetExceeded)
        VaultSql.requireState(VaultSql.scalar(db,
            "SELECT EXISTS(SELECT 1 FROM secret_operations WHERE typeof(encodedBytes)!='integer' OR encodedBytes!=512)") == 0L)
        val receipts = VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_operations WHERE epoch=?") {
            bindBlob(1, VaultSql.bytes(epoch))
        }
        val receiptBytes = VaultSql.scalar(db, "SELECT COALESCE(SUM(encodedBytes),0) FROM secret_operations WHERE epoch=?") {
            bindBlob(1, VaultSql.bytes(epoch))
        }
        if (receipts >= (if (revocation) 10_000 else 9_840) ||
            receiptBytes > 8L * 1024 * 1024 - VaultSql.RECEIPT_BYTES) reject(VaultJournalFailure.BudgetExceeded)
    }

    /** Re-entry requires retained completed-generation evidence even after its receipts expire. */
    suspend fun requireCompletedForget(db: PooledConnection, binding: VaultSql.Binding, provider: UUID) =
        VaultForgetCompletion.requireLatest(db, binding, provider)

    fun reject(reason: VaultJournalFailure): Nothing = throw VaultJournalProblem(reason)
}
