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
import androidx.room.Transactor
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.security.VaultResultAccess.cryptoValue
import com.goldenageretro.security.VaultResultAccess.fileValue
import java.util.UUID

/**
 * Single journal writer owns this bounded maintenance protocol. Expiry always precedes deletion.
 * A saved draft is the person's kept text, not in-flight work: it never blocks rotation or key-loss
 * restoration and is carried across the fence rather than expired (INV-383).
 */
internal class VaultEpochs(private val files: VaultFiles, private val mac: KeystoreRequestMac, private val cipher: KeystoreRecords) {
    suspend fun rotate(writer: Transactor, meta: VaultSql.Meta, expected: UUID): VaultJournalStatus {
        return rotateValidated(writer, meta, expected, recovery = false)
    }

    /** Explicit actual key-loss recovery; never expires pending work or replaces the lost alias. */
    suspend fun restore(writer: Transactor, meta: VaultSql.Meta, expected: UUID): VaultJournalStatus {
        VaultLostAdmission.requireMissing(writer, meta, expected, mac)
        return rotateValidated(writer, meta, expected, recovery = true)
    }

    private suspend fun rotateValidated(writer: Transactor, meta: VaultSql.Meta, expected: UUID,
        recovery: Boolean): VaultJournalStatus {
        if (meta.epoch != expected) VaultAdmission.reject(VaultJournalFailure.Expired)
        val old = VaultSql.epoch(writer, meta.epoch)
        VaultSql.requireState(old.state == VaultSql.OPEN && old.ordinal > meta.retiredThrough)
        if (VaultSql.scalar(writer, "SELECT COUNT(*) FROM secret_operations WHERE ${VaultSql.IN_FLIGHT}") != 0L ||
            onlyEpoch(writer, RETIRING) != null || onlyEpoch(writer, REPAIRING) != null) VaultAdmission.reject(VaultJournalFailure.Busy)
        // Validated before anything is reserved, so a malformed saved draft refuses with nothing written.
        val drafts = savedDrafts(writer, old.id)
        if (!recovery) cryptoValue(mac.inspect(old.key), VaultJournalFailure.EpochKeyUnavailable)
        var next = onlyEpoch(writer, VaultSql.PREPARING)
        VaultSql.requireState(VaultSql.scalar(writer, "SELECT COUNT(*) FROM admission_epochs") == if (next == null) 1L else 2L)
        if (next == null) {
            if (meta.revision >= Long.MAX_VALUE - 1 || meta.nextOrdinal == Long.MAX_VALUE) {
                VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
            }
            if (!recovery && !fileValue(files.hasJournalHeadroom())) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
            val reservation = EpochKeyReservation.fresh()
            next = VaultSql.Epoch(UUID.randomUUID(), meta.nextOrdinal, reservation.key, VaultSql.PREPARING)
            val reserved = next
            writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                VaultSql.execute(this, "INSERT INTO admission_epochs(epoch,ordinal,keyId,state) VALUES(?,?,?,1)") {
                    bindBlob(1, VaultSql.bytes(reserved.id)); bindLong(2, reserved.ordinal); bindBlob(3, VaultSql.bytes(reserved.key.id))
                }
                VaultSql.execute(this, "UPDATE vault_meta SET revision=revision+1,nextOrdinal=nextOrdinal+1 WHERE id=1")
                VaultJournalProbe.reached(VaultJournalStep.BeforeEpochReservationCommit)
            }
            VaultJournalProbe.reached(VaultJournalStep.EpochReserved)
            cryptoValue(mac.provision(reservation), VaultJournalFailure.EpochKeyUnavailable)
        } else {
            validatePreparation(writer, meta, old, next)
            cryptoValue(mac.inspect(next.key), VaultJournalFailure.EpochKeyUnavailable)
        }
        VaultJournalProbe.reached(VaultJournalStep.RotationKeyReady)
        val successor = next
        VaultSql.requireState(successor.ordinal > old.ordinal && successor.ordinal < metadata(writer).nextOrdinal)
        writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
            incrementable(metadata(this))
            VaultSql.execute(this, "UPDATE admission_epochs SET state=3 WHERE epoch=? AND state=2") { bindBlob(1, VaultSql.bytes(old.id)) }
            changedOne(this)
            VaultSql.execute(this, "UPDATE admission_epochs SET state=2 WHERE epoch=? AND state=1") { bindBlob(1, VaultSql.bytes(successor.id)) }
            changedOne(this)
            carryDrafts(this, old.id, successor.id, drafts)
            VaultSql.execute(this, "UPDATE vault_meta SET admissionEpoch=?,retiredThrough=?,revision=revision+1 WHERE id=1") {
                bindBlob(1, VaultSql.bytes(successor.id)); bindLong(2, old.ordinal)
            }
            VaultJournalProbe.reached(VaultJournalStep.BeforeEpochFenceCommit)
        }
        VaultJournalProbe.reached(VaultJournalStep.EpochFenced)
        val current = metadata(writer)
        return VaultJournalStatus(current.vault, current.epoch, current.revision)
    }

    suspend fun reclaim(writer: Transactor, meta: VaultSql.Meta, ordinary: ProviderStore?): VaultEpochReclamation {
        val retired = onlyEpoch(writer, RETIRING) ?: return VaultEpochReclamation(0, false)
        VaultSql.requireState(retired.id != meta.epoch && retired.ordinal <= meta.retiredThrough &&
            VaultSql.epoch(writer, meta.epoch).state == VaultSql.OPEN)
        VaultSql.requireState(VaultSql.scalar(writer, "SELECT COUNT(*) FROM secret_operations WHERE epoch=? AND terminalResult IS NULL") {
            bindBlob(1, VaultSql.bytes(retired.id))
        } == 0L)
        incrementable(meta)
        return VaultReceiptReclamation(files, mac, cipher).reclaim(writer, meta, retired, ordinary)
    }

    suspend fun preparation(db: PooledConnection, meta: VaultSql.Meta): VaultEpochPreparation {
        val candidate = preparationRow(db)
        return VaultEpochPreparation(meta.epoch, candidate?.id, candidate?.state == REPAIRING)
    }

    /** Fence a never-admitted alias before cleanup; never infer Missing from provider failure. */
    suspend fun repair(writer: Transactor, meta: VaultSql.Meta, expectedCurrent: UUID, expectedPreparation: UUID): VaultEpochRepair {
        return repairValidated(writer, meta, expectedCurrent, expectedPreparation, recovery = false)
    }

    /** The current key and successor are independently checked; missing current never implies missing successor. */
    suspend fun repairAfterLoss(writer: Transactor, meta: VaultSql.Meta, expectedCurrent: UUID,
        expectedPreparation: UUID): VaultEpochRepair {
        VaultLostAdmission.requireMissing(writer, meta, expectedCurrent, mac)
        return repairValidated(writer, meta, expectedCurrent, expectedPreparation, recovery = true)
    }

    private suspend fun repairValidated(writer: Transactor, meta: VaultSql.Meta, expectedCurrent: UUID,
        expectedPreparation: UUID, recovery: Boolean): VaultEpochRepair {
        if (meta.epoch != expectedCurrent) VaultAdmission.reject(VaultJournalFailure.Expired)
        if (expectedPreparation == meta.epoch) VaultAdmission.reject(VaultJournalFailure.Invalid)
        val candidate = preparationRow(writer) ?: return VaultEpochRepair.NoPreparation
        if (candidate.id != expectedPreparation) VaultAdmission.reject(VaultJournalFailure.Conflict)
        val current = VaultSql.epoch(writer, meta.epoch)
        VaultSql.requireState(current.state == VaultSql.OPEN && current.ordinal > meta.retiredThrough)
        validatePreparation(writer, meta, current, candidate)
        VaultSql.requireState(VaultSql.scalar(writer, "SELECT COUNT(*) FROM admission_epochs") == 2L &&
            VaultSql.scalar(writer, "SELECT COUNT(*) FROM secret_operations WHERE ${VaultSql.IN_FLIGHT}") == 0L)
        if (!recovery) cryptoValue(mac.inspect(current.key), VaultJournalFailure.EpochKeyUnavailable)
        if (candidate.state == VaultSql.PREPARING) {
            val inspected = mac.inspect(candidate.key)
            if (inspected is VaultCryptoResult.Success) return VaultEpochRepair.ReadyToResume
            if (inspected !is VaultCryptoResult.Failure || inspected.reason != CryptoFailure.MissingKey) {
                cryptoValue(inspected, VaultJournalFailure.EpochKeyUnavailable)
            }
            if (meta.revision >= Long.MAX_VALUE - 1) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
            writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                VaultSql.execute(this, "UPDATE admission_epochs SET state=4 WHERE epoch=? AND state=1") {
                    bindBlob(1, VaultSql.bytes(candidate.id))
                }
                changedOne(this)
                VaultSql.execute(this, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
                VaultJournalProbe.reached(VaultJournalStep.BeforeEpochRepairFenceCommit)
            }
        }
        VaultJournalProbe.reached(VaultJournalStep.EpochRepairFenced)
        incrementable(metadata(writer))
        cryptoValue(mac.deleteRetired(candidate.key), VaultJournalFailure.EpochKeyUnavailable)
        VaultJournalProbe.reached(VaultJournalStep.EpochRepairKeyDeleted)
        writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
            VaultSql.execute(this, "DELETE FROM admission_epochs WHERE epoch=? AND state=4") { bindBlob(1, VaultSql.bytes(candidate.id)) }
            changedOne(this)
            VaultSql.execute(this, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
            VaultJournalProbe.reached(VaultJournalStep.BeforeEpochRepairCommit)
        }
        VaultJournalProbe.reached(VaultJournalStep.EpochRepairCommitted)
        return VaultEpochRepair.Repaired
    }

    private suspend fun validatePreparation(db: PooledConnection, meta: VaultSql.Meta,
        current: VaultSql.Epoch, candidate: VaultSql.Epoch) {
        VaultSql.requireState(candidate.id != current.id && candidate.ordinal > current.ordinal && candidate.ordinal < meta.nextOrdinal)
        VaultSql.requireState(VaultSql.scalar(db,
            "SELECT COUNT(*) FROM admission_epochs WHERE epoch=? AND typeof(ordinal)='integer' AND typeof(state)='integer'",
        ) { bindBlob(1, VaultSql.bytes(candidate.id)) } == 1L)
        VaultSql.requireState(VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_operations WHERE epoch=?") {
            bindBlob(1, VaultSql.bytes(candidate.id))
        } == 0L)
    }

    /**
     * The current epoch's saved drafts, each validated as the finished save of its draft (INV-383).
     *
     * A draft never activates, so its open receipt is what names which save is current: discard and
     * save-again refuse a stale decision by it (baseline 494). Expiring that receipt would strand the
     * person's text with no way to discard it or save it again, so rotation carries it to the
     * successor instead. One per draft binding at most, so never more than the32-draft budget.
     */
    private suspend fun savedDrafts(db: PooledConnection, epoch: UUID): List<UUID> {
        val ids = db.usePrepared("SELECT operation FROM secret_operations WHERE epoch=? AND ${VaultSql.SAVED_DRAFT} " +
            "ORDER BY ordinal LIMIT ${MAX_DRAFTS + 1}") {
            it.bindBlob(1, VaultSql.bytes(epoch))
            buildList { while (it.step()) add(VaultSql.id(it.getBlob(0))) }
        }
        VaultSql.requireState(ids.size <= MAX_DRAFTS)
        for (id in ids) {
            val op = VaultSql.operation(db, epoch, id) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
            val generation = VaultSql.generation(db, op.generation)
            val binding = VaultSql.binding(db, op.binding) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
            VaultSql.requireState(binding.purpose == SecretPurpose.SecretDraft.wire.toInt() && binding.currentGeneration == null &&
                generation.binding == op.binding && generation.state == VaultSql.STAGED && generation.lastError == null &&
                generation.originEpoch == epoch && generation.originOperation == id &&
                op.expectedSecret < Long.MAX_VALUE && generation.revision == op.expectedSecret + 1)
        }
        return ids
    }

    /**
     * Moves each saved draft's receipt, and its generation's provenance with it, into [to] inside the
     * fence transaction, so a cut leaves every draft wholly in the old epoch or wholly in the new one.
     * The receipt keeps its operation identity and ordinal. Its request MAC was made under the expired
     * key, so it never matches a request again: retrying the old save is Expired by its epoch, and
     * reusing the operation under the new epoch is Conflict. Nothing is decrypted, deleted or re-keyed.
     */
    private suspend fun carryDrafts(db: PooledConnection, from: UUID, to: UUID, operations: List<UUID>) {
        for (id in operations) {
            VaultSql.execute(db, "UPDATE secret_operations SET epoch=? WHERE epoch=? AND operation=? AND ${VaultSql.SAVED_DRAFT}") {
                bindBlob(1, VaultSql.bytes(to)); bindBlob(2, VaultSql.bytes(from)); bindBlob(3, VaultSql.bytes(id))
            }
            changedOne(db)
            // Provenance follows its receipt; the deferred foreign key is checked at commit.
            VaultSql.execute(db, "UPDATE secret_generations SET originEpoch=? WHERE originEpoch=? AND originOperation=? " +
                "AND state=${VaultSql.STAGED} AND lastError IS NULL") {
                bindBlob(1, VaultSql.bytes(to)); bindBlob(2, VaultSql.bytes(from)); bindBlob(3, VaultSql.bytes(id))
            }
            changedOne(db)
        }
        VaultSql.requireState(VaultSql.scalar(db, "SELECT COUNT(*) FROM secret_operations WHERE epoch=? AND ${VaultSql.SAVED_DRAFT}") {
            bindBlob(1, VaultSql.bytes(from))
        } == 0L)
    }

    private suspend fun preparationRow(db: PooledConnection): VaultSql.Epoch? {
        val id = db.usePrepared("SELECT epoch FROM admission_epochs WHERE state IN (1,4) LIMIT 2") {
            if (!it.step()) null else VaultSql.id(it.getBlob(0)).also { _ -> VaultSql.requireState(!it.step()) }
        }
        return id?.let { VaultSql.epoch(db, it) }
    }

    private suspend fun onlyEpoch(db: PooledConnection, state: Int): VaultSql.Epoch? {
        val id = db.usePrepared("SELECT epoch FROM admission_epochs WHERE state=? LIMIT 2") {
            it.bindLong(1, state.toLong())
            if (!it.step()) null else VaultSql.id(it.getBlob(0)).also { _ -> VaultSql.requireState(!it.step()) }
        }
        return id?.let { VaultSql.epoch(db, it) }
    }

    private suspend fun metadata(db: PooledConnection) = VaultSql.meta(db) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
    private suspend fun changedOne(db: PooledConnection) = VaultSql.requireState(VaultSql.scalar(db, "SELECT changes()") == 1L)
    private fun incrementable(meta: VaultSql.Meta) {
        if (meta.revision == Long.MAX_VALUE) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
    }

    companion object {
        private const val RETIRING = 3
        private const val REPAIRING = 4
        private const val MAX_DRAFTS = 32 // The draft-binding budget in VaultAdmission.
    }
}
