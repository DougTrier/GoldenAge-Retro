/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import androidx.room.Transactor
import java.util.UUID

/**
 * Discards one exact saved draft (baseline 10 §6a; IMP-17.01 R2).
 *
 * A draft never activates, so its last save stays Staged with an open receipt; that receipt is kept
 * text rather than in-flight work, and epoch rotation carries it forward (INV-383). Discard adds only
 * the missing first step — a durable fence from Staged to the existing abandoned-reservation state —
 * and then hands the generation to [VaultAbandonment.cleanup], the already-qualified receipted
 * sequence: key deletion, record removal, terminal receipt. A lost reply or process death after the
 * fence therefore resumes through the same protocol rather than a second one needing its own proof.
 *
 * The discard names the save it removes. Once a newer save of the same draft exists, an older
 * discard is stale and refused, so a late discard can never remove text written after it was decided.
 * Nothing here decrypts, so no draft plaintext is ever held, logged or returned.
 */
internal class VaultDraftDiscard(private val files: VaultFiles, private val cipher: KeystoreRecords) {
    suspend fun discard(writer: Transactor, draft: UUID, operation: UUID) {
        val epoch = originEpoch(writer, draft, operation) ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
        val op = VaultSql.operation(writer, epoch, operation) ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
        val binding = VaultSql.binding(writer, draft) ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
        if (op.kind != SecretOperationKind.Draft.wire.toInt() || binding.purpose != SecretPurpose.SecretDraft.wire.toInt()) {
            VaultAdmission.reject(VaultJournalFailure.Conflict)
        }
        val generation = VaultSql.generation(writer, op.generation)
        VaultSql.requireState(generation.binding == draft && binding.currentGeneration == null)
        val current = VaultSql.soleStagedGeneration(writer, draft)
        val abandonment = VaultAbandonment(files, cipher)
        when (generation.state) {
            VaultSql.STAGED -> {
                // Only the current save may be discarded; ambiguity is refused, never resolved.
                if (current?.id != generation.id) VaultAdmission.reject(VaultJournalFailure.Conflict)
                VaultSql.requireState(op.phase == VaultSql.STAGED && op.terminal == null && generation.lastError == null &&
                    generation.originEpoch == epoch && generation.originOperation == operation)
                fence(writer, epoch, operation, generation)
                abandonment.cleanup(writer, epoch, operation, abandonment.inspectStored(writer, epoch, operation))
            }
            VaultSql.REVOKING, VaultSql.FORGOTTEN -> {
                // A newer save means this discard was decided against text that is no longer current.
                if (current != null) VaultAdmission.reject(VaultJournalFailure.Conflict)
                abandonment.cleanup(writer, epoch, operation, abandonment.inspectStored(writer, epoch, operation))
            }
            else -> VaultAdmission.reject(VaultJournalFailure.UnsupportedState)
        }
    }

    /** The receipt's own epoch; a draft operation identity belongs to exactly one binding and epoch. */
    private suspend fun originEpoch(writer: Transactor, draft: UUID, operation: UUID): UUID? =
        writer.usePrepared("SELECT epoch FROM secret_operations WHERE operation=? AND binding=? LIMIT 2") {
            it.bindBlob(1, VaultSql.bytes(operation)); it.bindBlob(2, VaultSql.bytes(draft))
            if (!it.step()) null else VaultSql.id(it.getBlob(0)).also { _ -> VaultSql.requireState(!it.step()) }
        }

    /** Staged to the existing abandoned-reservation fence, durable before any deletion. */
    private suspend fun fence(writer: Transactor, epoch: UUID, operation: UUID, generation: VaultSql.Generation) =
        writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
            val meta = VaultSql.meta(this) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
            // Reserve both increments, as the abandonment protocol does, before starting cleanup.
            if (meta.revision >= Long.MAX_VALUE - 1) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
            VaultSql.execute(this, "UPDATE secret_generations SET state=?,lastError=? WHERE generation=? AND state=? AND lastError IS NULL") {
                bindLong(1, VaultSql.REVOKING.toLong()); bindLong(2, VaultSql.ABANDONED_RESERVATION.toLong())
                bindBlob(3, VaultSql.bytes(generation.id)); bindLong(4, VaultSql.STAGED.toLong())
            }
            VaultSql.requireState(VaultSql.scalar(this, "SELECT changes()") == 1L)
            VaultSql.execute(this, "UPDATE secret_operations SET phase=? WHERE epoch=? AND operation=? AND phase=? " +
                "AND kind=? AND terminalResult IS NULL") {
                bindLong(1, VaultSql.REVOKING.toLong()); bindBlob(2, VaultSql.bytes(epoch)); bindBlob(3, VaultSql.bytes(operation))
                bindLong(4, VaultSql.STAGED.toLong()); bindLong(5, SecretOperationKind.Draft.wire.toLong())
            }
            VaultSql.requireState(VaultSql.scalar(this, "SELECT changes()") == 1L)
            VaultSql.execute(this, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
            VaultJournalProbe.reached(VaultJournalStep.BeforeAbandonFenceCommit)
        }
}
