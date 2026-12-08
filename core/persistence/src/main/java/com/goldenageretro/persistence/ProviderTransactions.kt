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
import androidx.room.execSQL
import java.util.UUID

/** Provider lane only, under the actual store's qualified IMMEDIATE transaction. No vault/key I/O here. */
internal object ProviderTransactions {
    const val MAX_PROVIDERS = 128
    private const val MAX_RECEIPTS = 10_000L
    private const val MAX_RECEIPT_BYTES = 8L * 1024 * 1024
    private const val RECEIPT_BYTES = 124L

    suspend fun metadata(db: PooledConnection): ProviderMeta =
        metadata(db, initializeIfAbsent = true)

    /** Read-only metadata check for fixed WAL reader snapshots; never writes `provider_meta`. */
    suspend fun observedMetadata(db: PooledConnection): ProviderMeta =
        metadata(db, initializeIfAbsent = false)

    private suspend fun metadata(db: PooledConnection, initializeIfAbsent: Boolean): ProviderMeta {
        val existing = db.usePrepared("SELECT revision,epoch,retiredThrough,receiptCount,receiptBytes," +
            "typeof(revision),typeof(epoch),typeof(retiredThrough),typeof(receiptCount),typeof(receiptBytes) FROM provider_meta WHERE id=1") {
            if (!it.step()) null else {
                check((5..9).all { column -> it.getText(column) == "integer" })
                ProviderMeta(revision = it.getLong(0), epoch = it.getLong(1), retiredThrough = it.getLong(2),
                    receiptCount = it.getLong(3), receiptBytes = it.getLong(4))
            }
        }
        if (existing != null) {
            check(existing.revision >= 0 && existing.epoch > 0 && existing.retiredThrough in 0 until existing.epoch)
            check(existing.receiptCount in 0..MAX_RECEIPTS && existing.receiptBytes == existing.receiptCount * RECEIPT_BYTES)
            return existing
        }
        db.usePrepared("SELECT (SELECT COUNT(*) FROM provider_connection)+(SELECT COUNT(*) FROM provider_receipt)") {
            check(it.step() && it.getLong(0) == 0L)
        }
        if (initializeIfAbsent) {
            db.execSQL("INSERT INTO provider_meta VALUES(1,0,1,0,0,0)")
        }
        return ProviderMeta(revision = 0, epoch = 1, retiredThrough = 0, receiptCount = 0, receiptBytes = 0)
    }

    suspend fun status(db: PooledConnection, store: StoreMeta): ProviderStatus = metadata(db).status(store)
    private fun ProviderMeta.status(store: StoreMeta) = ProviderStatus(UUID.fromString(store.generation), revision, epoch)

    suspend fun read(db: PooledConnection, store: StoreMeta, id: UUID): ProviderRead {
        val meta = metadata(db)
        return ProviderRead(meta.status(store), readRecord(db, store, meta, id))
    }

    /** Read-only provider observation for fixed WAL reader snapshots; never writes `provider_meta`. */
    suspend fun observedRead(db: PooledConnection, store: StoreMeta, id: UUID): ProviderRead {
        val meta = observedMetadata(db)
        return ProviderRead(meta.status(store), readRecord(db, store, meta, id))
    }

    /** Exact revoked-handle cleanup preserves current configuration and historical ordinary receipts. */
    suspend fun clearReference(db: PooledConnection, store: StoreMeta, id: UUID,
        expected: ProviderCredentialReference, invalidate: (UUID) -> Unit): ProviderReferenceClear {
        val meta = metadata(db)
        val prior = readRecord(db, store, meta, id)
        if (prior?.reference != expected) return ProviderReferenceClear.NotCurrent
        if (meta.revision == Long.MAX_VALUE) return ProviderReferenceClear.Capacity
        if (!SourceGenreRows.canRevoke(db, id)) return ProviderReferenceClear.Capacity
        invalidate(id)
        TransactionProbe.reached(TransactionStep.AfterPreconditions)
        SourceGenreRows.revoke(db, id)
        val revision = meta.revision + 1
        db.usePrepared("UPDATE provider_connection SET revision=?,vaultId=NULL,secretGeneration=NULL,secretRevision=NULL," +
            "referenceStoreGeneration=NULL,referenceOperation=NULL,referenceRevision=NULL,referenceExpectedRevision=NULL " +
            "WHERE providerId=? AND revision=? AND vaultId=? AND secretGeneration=? AND secretRevision=?") {
            it.bindLong(1, revision); it.bindText(2, id.toString()); it.bindLong(3, prior.revision)
            it.bindText(4, expected.vault.toString()); it.bindText(5, expected.generation.toString())
            it.bindLong(6, expected.secretRevision); it.step()
        }
        db.usePrepared("SELECT changes()") { check(it.step() && it.getLong(0) == 1L) }
        db.usePrepared("UPDATE provider_meta SET revision=? WHERE id=1") { it.bindLong(1, revision); it.step() }
        TransactionProbe.reached(TransactionStep.AfterRecordWrite)
        return ProviderReferenceClear.Cleared
    }

    /** Validate the bounded complete namespace; corrupt rows cannot justify key deletion. */
    suspend fun inventory(db: PooledConnection, store: StoreMeta): ProviderCredentialInventory {
        val meta = metadata(db)
        val ids = db.usePrepared("SELECT substr(providerId,1,37),typeof(providerId) FROM provider_connection LIMIT 129") {
            buildList {
                while (it.step()) { check(it.getText(1) == "text"); add(uuid(it.getText(0))) }
            }
        }
        check(ids.size <= MAX_PROVIDERS)
        val entries = buildMap {
            for (id in ids) put(id, checkNotNull(readRecord(db, store, meta, id)).reference)
        }
        return ProviderCredentialInventory(entries)
    }

    private suspend fun readRecord(db: PooledConnection, store: StoreMeta, meta: ProviderMeta, id: UUID): ProviderRecord? =
        db.usePrepared("SELECT revision,typeof(revision),typeof(configuration),length(configuration),substr(configuration,1,1025)," +
            "substr(vaultId,1,37),substr(secretGeneration,1,37),secretRevision,substr(referenceStoreGeneration,1,37)," +
            "substr(referenceOperation,1,37),referenceRevision,typeof(secretRevision),typeof(referenceRevision)," +
            "typeof(vaultId),typeof(secretGeneration),typeof(referenceStoreGeneration),typeof(referenceOperation)," +
            "referenceExpectedRevision,typeof(referenceExpectedRevision) " +
            "FROM provider_connection WHERE providerId=?") {
            it.bindText(1, id.toString())
            if (!it.step()) null else {
                check(it.getText(1) == "integer" && it.getLong(0) in 1..meta.revision)
                check(it.getText(2) == "blob" && it.getLong(3) in 1..ProviderConnectionCodec.MAX_BYTES)
                val configuration = checkNotNull(ProviderConnectionCodec.decode(it.getBlob(4)))
                check(configuration.providerId == id)
                val nulls = (5..10).count(it::isNull)
                check(nulls == 0 || (nulls == 6 && it.isNull(17)))
                val reference = if (nulls == 6) null else {
                    check((13..16).all { column -> it.getText(column) == "text" })
                    check(it.getText(11) == "integer" && it.getLong(7) > 0)
                    check(configuration.authentication != ProviderAuthentication.None)
                    ProviderCredentialReference(uuid(it.getText(5)), uuid(it.getText(6)), it.getLong(7))
                }
                val proof = if (reference == null) null else {
                    check(it.getText(12) == "integer" && it.getLong(10) in 1..it.getLong(0))
                    val generation = uuid(it.getText(8)); check(generation.toString() == store.generation)
                    val expected = if (it.isNull(17)) null else {
                        check(it.getText(18) == "integer" && it.getLong(17) in 0 until it.getLong(10)); it.getLong(17)
                    }
                    ProviderReferenceProof(generation, uuid(it.getText(9)), it.getLong(10), expected)
                }
                ProviderRecord(it.getLong(0), configuration, reference, proof)
            }
        }

    suspend fun mutate(db: PooledConnection, store: StoreMeta, command: ProviderCommand, digest: String,
        invalidate: (UUID) -> Unit): ProviderResult {
        if (command.generation.toString() != store.generation) return ProviderResult.WrongGeneration
        val meta = metadata(db)
        val known = db.usePrepared("SELECT substr(digest,1,65),epoch,revision,typeof(epoch),typeof(revision),typeof(digest) FROM provider_receipt WHERE operationId=?") {
            it.bindText(1, command.operationId.toString())
            if (!it.step()) null else {
                check(it.getText(3) == "integer" && it.getText(4) == "integer" && it.getText(5) == "text")
                check(it.getLong(1) in 1..meta.epoch && it.getLong(2) in 1..meta.revision)
                KnownReceipt(it.getText(0), it.getLong(1), it.getLong(2))
            }
        }
        if (known != null) return if (known.digest == digest && known.epoch == command.epoch)
            ProviderResult.Durable(command.operationId, known.revision) else ProviderResult.OperationIdReused
        if (command.epoch != meta.epoch || command.epoch <= meta.retiredThrough) return ProviderResult.OutcomeExpired
        if (meta.receiptCount >= MAX_RECEIPTS || meta.receiptBytes + RECEIPT_BYTES > MAX_RECEIPT_BYTES) {
            if (meta.epoch == Long.MAX_VALUE) return ProviderResult.Capacity
            rotate(db, meta)
            db.execSQL("DELETE FROM provider_receipt")
            db.execSQL("UPDATE provider_meta SET receiptCount=0,receiptBytes=0 WHERE id=1")
            return ProviderResult.OutcomeExpired
        }
        val prior = readRecord(db, store, meta, command.mutation.providerId)
        if ((prior?.revision ?: 0L) != command.expectedRevision) return ProviderResult.Conflict(prior?.revision ?: 0)
        if (meta.revision == Long.MAX_VALUE || (command.mutation is ProviderMutation.Remove && meta.epoch == Long.MAX_VALUE)) {
            return ProviderResult.Capacity
        }
        if (command.mutation is ProviderMutation.Remove && prior?.reference != null) return ProviderResult.ReferencePresent
        if (command.mutation is ProviderMutation.Put && !validReplacement(prior, command.mutation)) return ProviderResult.Invalid
        if (prior == null) {
            val count = db.usePrepared("SELECT COUNT(*) FROM provider_connection") { check(it.step()); it.getLong(0) }
            if (count >= MAX_PROVIDERS) return ProviderResult.Capacity
        }
        val revision = meta.revision + 1
        val revoked = authorityChanges(prior, command.mutation)
        if (revoked && !SourceGenreRows.canRevoke(db, command.mutation.providerId)) return ProviderResult.Capacity
        if (revoked) invalidate(command.mutation.providerId)
        TransactionProbe.reached(TransactionStep.AfterPreconditions)
        if (revoked) SourceGenreRows.revoke(db, command.mutation.providerId)
        when (val mutation = command.mutation) {
            is ProviderMutation.Put -> write(db, command, mutation, prior, revision)
            is ProviderMutation.Remove -> {
                rotate(db, meta) // Fence stale absent-row commands before deleting; no unbounded tombstones.
                db.usePrepared("DELETE FROM provider_connection WHERE providerId=?") { it.bindText(1, mutation.providerId.toString()); it.step() }
            }
        }
        TransactionProbe.reached(TransactionStep.AfterRecordWrite)
        db.usePrepared("INSERT INTO provider_receipt VALUES(?,?,?,?,?)") {
            it.bindText(1, command.operationId.toString()); it.bindText(2, digest); it.bindLong(3, command.epoch)
            it.bindLong(4, revision); it.bindLong(5, RECEIPT_BYTES); it.step()
        }
        TransactionProbe.reached(TransactionStep.AfterReceiptWrite)
        db.usePrepared("UPDATE provider_meta SET revision=?,receiptCount=receiptCount+1,receiptBytes=receiptBytes+? WHERE id=1") {
            it.bindLong(1, revision); it.bindLong(2, RECEIPT_BYTES); it.step()
        }
        return ProviderResult.Durable(command.operationId, revision)
    }

    /** Invalidate before a possible commit; rollback never silently resurrects a client token. */
    private fun authorityChanges(prior: ProviderRecord?, mutation: ProviderMutation): Boolean {
        if (mutation is ProviderMutation.Remove) return true
        val next = mutation as ProviderMutation.Put
        if (prior == null || prior.reference != next.reference || prior.configuration.enabled != next.configuration.enabled) return true
        val before = prior.configuration.credentialScope()
        val after = next.configuration.credentialScope()
        return if (before == null) after != null else !before.contentEquals(after)
    }

    private fun validReplacement(prior: ProviderRecord?, mutation: ProviderMutation.Put): Boolean {
        val old = prior?.reference ?: return true
        val next = mutation.reference ?: return true
        if (old == next) {
            val priorScope = prior.configuration.credentialScope()
            return priorScope != null && priorScope.contentEquals(mutation.configuration.credentialScope())
        }
        return old.vault != next.vault || (old.generation != next.generation && next.secretRevision > old.secretRevision)
    }

    private suspend fun write(db: PooledConnection, command: ProviderCommand, mutation: ProviderMutation.Put,
        prior: ProviderRecord?, revision: Long) {
        val reference = mutation.reference
        val proof = if (reference == null) null else if (prior?.reference == reference) checkNotNull(prior.proof)
            else ProviderReferenceProof(command.generation, command.operationId, revision, command.expectedRevision)
        db.usePrepared("INSERT INTO provider_connection VALUES(?,?,?,?,?,?,?,?,?,?) ON CONFLICT(providerId) DO UPDATE SET " +
            "revision=excluded.revision,configuration=excluded.configuration,vaultId=excluded.vaultId," +
            "secretGeneration=excluded.secretGeneration,secretRevision=excluded.secretRevision," +
            "referenceStoreGeneration=excluded.referenceStoreGeneration,referenceOperation=excluded.referenceOperation,referenceRevision=excluded.referenceRevision," +
                "referenceExpectedRevision=excluded.referenceExpectedRevision") {
            it.bindText(1, mutation.providerId.toString()); it.bindLong(2, revision); it.bindBlob(3, mutation.configuration.encode())
            if (reference == null) for (column in 4..10) it.bindNull(column) else {
                it.bindText(4, reference.vault.toString()); it.bindText(5, reference.generation.toString()); it.bindLong(6, reference.secretRevision)
                it.bindText(7, checkNotNull(proof).storeGeneration.toString()); it.bindText(8, proof.operation.toString()); it.bindLong(9, proof.revision)
                val expected = proof.expectedRevision
                if (expected == null) it.bindNull(10) else it.bindLong(10, expected)
            }
            it.step()
        }
    }

    private suspend fun rotate(db: PooledConnection, meta: ProviderMeta) {
        db.usePrepared("UPDATE provider_meta SET epoch=?,retiredThrough=? WHERE id=1") {
            it.bindLong(1, meta.epoch + 1); it.bindLong(2, meta.epoch); it.step()
        }
    }

    private fun uuid(text: String): UUID = UUID.fromString(text).also { check(it.toString() == text) }
}
