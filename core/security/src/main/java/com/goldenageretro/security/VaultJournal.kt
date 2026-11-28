/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import android.content.Context
import com.goldenageretro.persistence.ProviderStore
import com.goldenageretro.persistence.OwnedSqliteDriver
import com.goldenageretro.persistence.ProviderConnection
import com.goldenageretro.persistence.ProviderCredentialReference
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transactor
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import com.goldenageretro.security.VaultResultAccess.cryptoValue
import com.goldenageretro.security.VaultResultAccess.fileValue
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * Single-owner journal, bounded provider-secret use and durable exact-target Forget.
 * Consumers remain gated pending full lifecycle qualification and transport integration.
 * Cancellation before admission propagates without side effects. Admitted writes finish
 * independently; a caller that loses its result must reconcile the same operation identity.
 */
internal class VaultJournal private constructor(
    private val context: Context,
    private val files: VaultFiles,
    private val location: VaultFiles.JournalLocation,
    private val database: VaultDatabase,
    private val driver: OwnedSqliteDriver,
    private val ownerPath: String,
    private val startup: VaultStartupSnapshot? = null,
) {
    private val admission = Mutex()
    private val mac = KeystoreRequestMac(context)
    private val cipher = KeystoreRecords(context)
    private var closed = false
    private var closing = false
    private val leases = ProviderSecretLeases()

    /** Current admission identity only, never secret-use authority. */
    suspend fun status(): VaultJournalResult<VaultJournalStatus> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            val meta = metadata(writer)
            val epoch = VaultSql.epoch(writer, meta.epoch)
            VaultSql.requireState(epoch.state == VaultSql.OPEN)
            cryptoValue(mac.inspect(epoch.key), VaultJournalFailure.EpochKeyUnavailable)
            VaultJournalResult.Success(VaultJournalStatus(meta.vault, meta.epoch, meta.revision))
        }
    }

    /**
     * Reserves before provisioning and publishing; exact retry compares the protected MAC.
     * Staged means encrypted bytes/journal agree, not that ordinary settings committed.
     * One active call is admitted; the later consumer queue must remain bounded by baseline07.
     */
    suspend fun stage(request: SecretRequest): VaultJournalResult<StagedCredential> = serialized {
        val frozen = request.frozenCopy() ?: VaultAdmission.reject(VaultJournalFailure.Invalid)
        frozen.use { owned ->
            if (owned.identity.kind == SecretOperationKind.Forget) VaultAdmission.reject(VaultJournalFailure.UnsupportedState)
            val payload = owned.copyPayload() ?: VaultAdmission.reject(VaultJournalFailure.Invalid)
            try { stageOwned(owned, payload) } finally { payload.fill(0) }
        }
    }

    private suspend fun stageOwned(request: SecretRequest, payload: ByteArray): VaultJournalResult<StagedCredential> {
        fileValue(files.checkJournal(location.vault))
        return database.useWriterConnection { writer ->
            qualify(writer)
            val meta = metadata(writer)
            val identity = request.identity
            if (identity.vault != meta.vault) VaultAdmission.reject(VaultJournalFailure.Invalid)
            if (identity.epoch != meta.epoch) VaultAdmission.reject(VaultJournalFailure.Expired)
            val epoch = VaultSql.epoch(writer, meta.epoch)
            VaultSql.requireState(epoch.state == VaultSql.OPEN && epoch.ordinal > meta.retiredThrough)
            val digest = cryptoValue(mac.digest(epoch.key, request), VaultJournalFailure.EpochKeyUnavailable)
            val known = VaultSql.operation(writer, identity.epoch, identity.operation)
            if (known == null && VaultSql.scalar(writer, "SELECT COUNT(*) FROM admission_epochs WHERE state IN (1,4)") != 0L) {
                VaultAdmission.reject(VaultJournalFailure.Busy)
            }
            if (known == null && !fileValue(files.hasJournalHeadroom())) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
            val reserved = writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                val result = VaultAdmission.reserve(this, meta, request, digest, payload.size.toLong() + 38)
                VaultJournalProbe.reached(VaultJournalStep.BeforeReservationCommit)
                result
            }
            VaultJournalProbe.reached(VaultJournalStep.OperationReserved)
            val generation = reserved.generation
            if (reserved.provision != null) {
                cryptoValue(cipher.provision(reserved.provision), VaultJournalFailure.ReauthenticationRequired)
                VaultJournalProbe.reached(VaultJournalStep.GenerationKeyCreated)
            } else cryptoValue(cipher.inspect(generation.key), VaultJournalFailure.ReauthenticationRequired)
            val bound = VaultContext(meta.vault, identity.binding, generation.id, generation.revision, identity.purpose)
            val existing = if (generation.state == VaultSql.STAGED) files.read(generation.record)
                else files.readForReconciliation(generation.record)
            val envelope = when (existing) {
                is VaultFileResult.Success -> {
                    val decoded = cryptoValue(cipher.decrypt(generation.key, bound, existing.value),
                        VaultJournalFailure.ReauthenticationRequired)
                    try {
                        if (!MessageDigest.isEqual(decoded, payload)) VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
                    } finally { decoded.fill(0) }
                    existing.value
                }
                is VaultFileResult.Failure -> {
                    if (existing.reason != VaultFileFailure.Missing || generation.state == VaultSql.STAGED) {
                        fileValue(existing)
                        error("Unreachable file failure")
                    }
                    cryptoValue(cipher.encrypt(generation.key, bound, payload), VaultJournalFailure.ReauthenticationRequired)
                }
            }
            fileValue(files.publish(generation.record, envelope))
            VaultJournalProbe.reached(VaultJournalStep.RecordPublished)
            if (generation.state == VaultSql.RESERVED) {
                if (meta.revision >= Long.MAX_VALUE - 1) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
                writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                    VaultSql.execute(this, "UPDATE secret_generations SET state=2 WHERE generation=? AND state=1") {
                        bindBlob(1, VaultSql.bytes(generation.id))
                    }
                    VaultSql.requireState(VaultSql.scalar(this, "SELECT changes()") == 1L)
                    VaultSql.execute(this, "UPDATE secret_operations SET phase=2 WHERE epoch=? AND operation=? AND phase=1") {
                        bindBlob(1, VaultSql.bytes(identity.epoch)); bindBlob(2, VaultSql.bytes(identity.operation))
                    }
                    VaultSql.requireState(VaultSql.scalar(this, "SELECT changes()") == 1L)
                    VaultSql.execute(this, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
                    VaultJournalProbe.reached(VaultJournalStep.BeforeStageCommit)
                }
            }
            VaultJournalProbe.reached(VaultJournalStep.StageCommitted)
            VaultJournalResult.Success(StagedCredential(bound, identity.operation))
        }
    }

    /** Explicit cleanup of an inactive provider generation proven unreferenced in its bound store. */
    suspend fun abandonProvider(epoch: UUID, operation: UUID, ordinary: ProviderStore): VaultJournalResult<Unit> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            val meta = metadata(writer)
            VaultProviderOwnership.requireOwner(writer, ordinary)
            if (epoch != meta.epoch) VaultAdmission.reject(VaultJournalFailure.Expired)
            val current = VaultSql.epoch(writer, epoch)
            VaultSql.requireState(current.state == VaultSql.OPEN && current.ordinal > meta.retiredThrough)
            cryptoValue(mac.inspect(current.key), VaultJournalFailure.EpochKeyUnavailable)
            VaultProviderAbandonment(files, cipher).abandon(writer, meta, epoch, operation, ordinary)
            VaultJournalResult.Success(Unit)
        }
    }

    /** Observes exact current revocation intent without decrypting or authorizing external use. */
    suspend fun observeProviderForget(provider: UUID, ordinary: ProviderStore): VaultJournalResult<ProviderForgetTarget?> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultJournalResult.Success(VaultProviderForget(files, mac, cipher, leases)
                .observe(writer, metadata(writer), provider, ordinary))
        }
    }

    /** Admits only the frozen exact target; a lost result resumes this same epoch/operation. */
    suspend fun forgetProvider(request: SecretRequest, ordinary: ProviderStore): VaultJournalResult<ProviderForgetReceipt> = serialized {
        val frozen = request.frozenCopy() ?: VaultAdmission.reject(VaultJournalFailure.Invalid)
        frozen.use {
            fileValue(files.checkJournal(location.vault))
            database.useWriterConnection { writer ->
                qualify(writer)
                VaultJournalResult.Success(VaultProviderForget(files, mac, cipher, leases).forget(writer, metadata(writer), it, ordinary))
            }
        }
    }

    /** Finishes only existing durable intent, including after equality-key loss; never creates a request. */
    suspend fun resumeProviderForget(epoch: UUID, operation: UUID, ordinary: ProviderStore): VaultJournalResult<ProviderForgetReceipt> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultJournalResult.Success(VaultProviderForget(files, mac, cipher, leases).resume(writer, metadata(writer), epoch, operation, ordinary))
        }
    }

    /** Nonsecret coherent revision observation for the actual provider owner. */
    suspend fun observeProvider(
        provider: UUID, ordinary: ProviderStore,
    ): VaultJournalResult<VaultProviderObservation> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultProviderOwnership.requireOwner(writer, ordinary)
            val meta = metadata(writer)
            val binding = VaultSql.binding(writer, provider)
            VaultSql.requireState(binding == null || binding.purpose == SecretPurpose.ProviderCredential.wire.toInt())
            val read = ordinary.read(provider)
            VaultJournalResult.Success(VaultProviderObservation(
                meta.vault, meta.epoch, read, binding?.secretRevision ?: 0,
            ))
        }
    }

    /** One bounded, fully validated pending intent for the actual provider owner. */
    suspend fun pendingProvider(
        provider: UUID, ordinary: ProviderStore,
    ): VaultJournalResult<VaultAdmissionRecovery> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultProviderOwnership.requireOwner(writer, ordinary)
            val meta = metadata(writer)
            val operations = writer.usePrepared(
                "SELECT epoch,operation FROM secret_operations WHERE binding=? AND terminalResult IS NULL LIMIT 2",
            ) { statement ->
                statement.bindBlob(1, VaultSql.bytes(provider))
                buildList {
                    while (statement.step()) {
                        VaultSql.requireState(VaultSql.id(statement.getBlob(0)) == meta.epoch)
                        add(VaultSql.id(statement.getBlob(1)))
                    }
                }
            }
            VaultSql.requireState(operations.size <= 1)
            val pending = operations.map { VaultLostAdmission.pending(writer, meta, it) }
            VaultSql.requireState(pending.all {
                it.context.purpose == SecretPurpose.ProviderCredential && it.context.binding == provider
            })
            VaultJournalResult.Success(VaultAdmissionRecovery(meta.vault, meta.epoch, meta.revision, pending))
        }
    }

    /** Distinguishes the two existing durable cleanup fences; this observation grants no deletion. */
    suspend fun providerReservationPending(provider: UUID, epoch: UUID, operation: UUID,
        ordinary: ProviderStore): VaultJournalResult<Boolean> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultProviderOwnership.requireOwner(writer, ordinary)
            val op = VaultSql.operation(writer, epoch, operation) ?: VaultAdmission.reject(VaultJournalFailure.Invalid)
            VaultSql.requireState(op.binding == provider && op.kind == SecretOperationKind.Put.wire.toInt())
            val generation = VaultSql.generation(writer, op.generation)
            VaultJournalResult.Success(generation.lastError == VaultSql.ABANDONED_RESERVATION)
        }
    }

    /** Deliberate retry cleanup for an exact never-staged provider reservation, never a draft. */
    suspend fun abandonProviderReservation(provider: UUID, epoch: UUID, operation: UUID,
        ordinary: ProviderStore): VaultJournalResult<Unit> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultProviderOwnership.requireOwner(writer, ordinary)
            val meta = metadata(writer)
            if (epoch != meta.epoch) VaultAdmission.reject(VaultJournalFailure.Expired)
            val current = VaultSql.epoch(writer, epoch)
            VaultSql.requireState(current.state == VaultSql.OPEN && current.ordinal > meta.retiredThrough)
            cryptoValue(mac.inspect(current.key), VaultJournalFailure.EpochKeyUnavailable)
            val op = VaultSql.operation(writer, epoch, operation) ?: VaultAdmission.reject(VaultJournalFailure.Invalid)
            VaultSql.requireState(op.binding == provider && op.kind == SecretOperationKind.Put.wire.toInt())
            val binding = VaultSql.binding(writer, provider)
                ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
            VaultSql.requireState(binding.purpose == SecretPurpose.ProviderCredential.wire.toInt())
            val abandonment = VaultAbandonment(files, cipher)
            val generation = abandonment.inspectStored(writer, epoch, operation)
            val reference = ProviderCredentialReference(meta.vault, generation.id, generation.revision)
            ordinary.withCredentialReferences(reference) { present ->
                if (present) VaultAdmission.reject(VaultJournalFailure.Conflict)
                abandonment.cleanup(writer, epoch, operation, generation)
            }
            VaultJournalResult.Success(Unit)
        }
    }

    /** Establishes the actual ordinary owner before staging; never guesses legacy ownership. */
    suspend fun bindProviderStore(ordinary: ProviderStore): VaultJournalResult<Unit> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            val meta = metadata(writer)
            val epoch = VaultSql.epoch(writer, meta.epoch)
            VaultSql.requireState(epoch.state == VaultSql.OPEN)
            cryptoValue(mac.inspect(epoch.key), VaultJournalFailure.EpochKeyUnavailable)
            VaultProviderOwnership.bind(writer, ordinary)
            VaultJournalResult.Success(Unit)
        }
    }

    /**
     * Reconciles only a real already-committed provider reference. Success is a historical
     * activation receipt, never a lease or permission to start provider/network work.
     */
    suspend fun reconcileProvider(epoch: UUID, operation: UUID, ordinary: ProviderStore): VaultJournalResult<ProviderActivationReceipt> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultJournalResult.Success(VaultReferenceActivation(files, mac, cipher, leases)
                .reconcile(writer, metadata(writer), epoch, operation, ordinary))
        }
    }

    /** Finishes a durable replacement fence only after every affected lease and ordinary reference releases it. */
    suspend fun retireReplacedProvider(generation: UUID, ordinary: ProviderStore): VaultJournalResult<Unit> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultProviderOwnership.requireOwner(writer, ordinary)
            VaultReplacedRetirement(files, cipher, leases).retire(writer, metadata(writer), generation, ordinary)
            VaultJournalResult.Success(Unit)
        }
    }

    /** Removes at most32 completed replacement tombstones with detached provenance and no remaining authority. */
    suspend fun reclaimReplacedGenerations(ordinary: ProviderStore): VaultJournalResult<VaultGenerationReclamation> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultProviderOwnership.requireOwner(writer, ordinary)
            VaultJournalResult.Success(VaultReplacedRetirement(files, cipher, leases).reclaim(writer, metadata(writer), ordinary))
        }
    }

    /**
     * Uses only the expected actual active provider credential. The trusted callback must keep
     * all secret users structured within its scope and release any copies before returning.
     * Both store admissions end before callback work. Cancellation/errors propagate; owned
     * bytes are cleared after callback children finish. This grants no transport authority.
     */
    suspend fun withProviderSecret(ordinary: ProviderStore, provider: UUID, expected: ProviderCredentialReference,
        action: suspend (ProviderConnection, ByteArray) -> Unit): VaultJournalResult<Unit> = coroutineScope {
        val client = currentCoroutineContext().job
        var acquired: ProviderSecretLease? = null
        try {
            val result = serialized {
                fileValue(files.checkJournal(location.vault))
                database.useWriterConnection { writer ->
                    qualify(writer)
                    VaultJournalResult.Success(VaultProviderUse(files, cipher)
                        .acquire(writer, metadata(writer), ordinary, provider, expected, client, leases) { acquired = it })
                }
            }
            client.ensureActive()
            when (result) {
                is VaultJournalResult.Failure -> result
                is VaultJournalResult.Success -> {
                    val lease = result.value
                    lease.ensureCurrent()
                    VaultJournalProbe.reached(VaultJournalStep.ProviderLeaseReady)
                    try {
                        withContext(Dispatchers.IO) {
                            requireCurrentRoute()
                            fileValue(files.checkJournal(location.vault))
                        }
                    } catch (error: VaultJournalProblem) {
                        leases.cancelAll()
                        return@coroutineScope failure(error.reason)
                    }
                    coroutineScope {
                        lease.ensureCurrent()
                        action(lease.configuration, lease.secret)
                    }
                    client.ensureActive()
                    VaultJournalResult.Success(Unit)
                }
            }
        } finally { acquired?.close() }
    }

    /**
     * Leases one decrypted secret draft to one action, or releases nothing at all.
     *
     * A draft's scope carries its owner and base revision, so an exactly matching scope is the
     * whole of its authority. A draft whose base revision has moved is **stale, not merely old**:
     * restoring it would put text back onto a record it was never written against, so a mismatch
     * releases nothing rather than returning the newest bytes available.
     *
     * Unlike the provider lease this holds the admission lane for the duration, because a second
     * lease shape would need its own proof of the same release, cancellation and drain properties.
     * The consumer contract is therefore narrow: copy what is needed and return promptly.
     *
     * The plaintext and the caller's copy are both cleared on every path, including failure.
     */
    suspend fun withSecretDraft(draft: UUID, expectedScope: ByteArray,
        action: suspend (ByteArray) -> Unit): VaultJournalResult<Unit> = serialized {
        fileValue(files.checkJournal(location.vault))
        val secret = database.useWriterConnection { writer ->
            qualify(writer)
            val meta = metadata(writer)
            val binding = VaultSql.binding(writer, draft) ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
            if (binding.purpose != SecretPurpose.SecretDraft.wire.toInt()) {
                VaultAdmission.reject(VaultJournalFailure.Conflict)
            }
            // A draft has no activation step, so its binding keeps no current pointer and the
            // staged generation is the draft. Ambiguity is refused rather than resolved: two
            // staged generations mean the product does not know which text is current.
            val generation = VaultSql.soleStagedGeneration(writer, draft)
                ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
            VaultSql.requireState(generation.binding == draft && generation.lastError == null)
            val bound = VaultContext(meta.vault, draft, generation.id, generation.revision, SecretPurpose.SecretDraft)
            val envelope = fileValue(files.read(generation.record))
            val plain = cryptoValue(cipher.decrypt(generation.key, bound, envelope),
                VaultJournalFailure.ReauthenticationRequired)
            try {
                val payload = SecretPayload.decode(plain) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
                payload.use { it.copySecretForScope(expectedScope) }
                    ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
            } finally { plain.fill(0) }
        }
        try {
            action(secret)
            VaultJournalResult.Success(Unit)
        } finally { secret.fill(0) }
    }

    /**
     * Discards the exact save [operation] of [draft]; afterwards its key and record are gone and the
     * draft reads as absent. Resumable after a lost reply. A discard decided before a newer save of
     * the same draft is stale and refused with Conflict, leaving the newer text untouched.
     */
    suspend fun discardSecretDraft(draft: UUID, operation: UUID): VaultJournalResult<Unit> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultDraftDiscard(files, cipher).discard(writer, draft, operation)
            VaultJournalResult.Success(Unit)
        }
    }

    /**
     * Saves a draft again — one binding, one generation (IMP-17.01 decision): the exact previous save
     * is discarded and the new text staged within one admission, so [VaultSql.soleStagedGeneration]
     * never sees two. Predictable refusals are checked before the discard. If the discard completes
     * but staging then fails, the result is a failure — the draft is unsaved, never pretended saved.
     * An exact retry after a lost reply finds its own save current and only revalidates it.
     */
    suspend fun restageSecretDraft(previous: UUID, request: SecretRequest): VaultJournalResult<StagedCredential> = serialized {
        val frozen = request.frozenCopy() ?: VaultAdmission.reject(VaultJournalFailure.Invalid)
        frozen.use { owned ->
            val identity = owned.identity
            if (identity.kind != SecretOperationKind.Draft || identity.purpose != SecretPurpose.SecretDraft ||
                identity.operation == previous) VaultAdmission.reject(VaultJournalFailure.Invalid)
            fileValue(files.checkJournal(location.vault))
            database.useWriterConnection { writer ->
                qualify(writer)
                val meta = metadata(writer)
                if (identity.vault != meta.vault) VaultAdmission.reject(VaultJournalFailure.Invalid)
                if (identity.epoch != meta.epoch) VaultAdmission.reject(VaultJournalFailure.Expired)
                val epoch = VaultSql.epoch(writer, meta.epoch)
                VaultSql.requireState(epoch.state == VaultSql.OPEN && epoch.ordinal > meta.retiredThrough)
                cryptoValue(mac.digest(epoch.key, owned), VaultJournalFailure.EpochKeyUnavailable)
                val retry = VaultSql.soleStagedGeneration(writer, identity.binding)?.originOperation == identity.operation
                if (!retry) {
                    if (!fileValue(files.hasJournalHeadroom())) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
                    VaultDraftDiscard(files, cipher).discard(writer, identity.binding, previous)
                }
            }
            val payload = owned.copyPayload() ?: VaultAdmission.reject(VaultJournalFailure.Invalid)
            try { stageOwned(owned, payload) } finally { payload.fill(0) }
        }
    }

    /** Fences new work and cancels clients; Busy retains this owner until their cleanup releases bytes. */
    suspend fun close(): VaultJournalResult<Unit> = serialized(allowClosing = true) {
        closing = true
        leases.cancelAll()
        if (leases.hasOutstanding()) return@serialized failure(VaultJournalFailure.Busy)
        try { database.close() } finally { driver.close() }
        closed = true
        synchronized(owners) { if (owners[ownerPath] === this) owners.remove(ownerPath) }
        VaultJournalResult.Success(Unit)
    }

    /**
     * Explicit recovery for an exact Reserved request only. Staged handles need ordinary
     * reference reconciliation and are refused here. Success means owned cleanup completed;
     * the receipt remains fenced until its epoch is retired. No key/headroom bypass.
     */
    suspend fun abandonReservation(request: SecretRequest): VaultJournalResult<Unit> = serialized {
        val frozen = request.frozenCopy() ?: VaultAdmission.reject(VaultJournalFailure.Invalid)
        frozen.use { owned ->
            fileValue(files.checkJournal(location.vault))
            database.useWriterConnection { writer ->
                qualify(writer)
                val meta = metadata(writer)
                if (owned.identity.vault != meta.vault) VaultAdmission.reject(VaultJournalFailure.Invalid)
                if (owned.identity.epoch != meta.epoch) VaultAdmission.reject(VaultJournalFailure.Expired)
                val epoch = VaultSql.epoch(writer, meta.epoch)
                VaultSql.requireState(epoch.state == VaultSql.OPEN && epoch.ordinal > meta.retiredThrough)
                val digest = cryptoValue(mac.digest(epoch.key, owned), VaultJournalFailure.EpochKeyUnavailable)
                val abandonment = VaultAbandonment(files, cipher)
                val generation = abandonment.inspect(writer, owned, digest)
                abandonment.cleanup(writer, owned.identity.epoch, owned.identity.operation, generation)
                VaultJournalResult.Success(Unit)
            }
        }
    }

    /** Read-only bounded pending identities after actual current-epoch key loss; never infers an empty journal. */
    suspend fun inspectAdmissionRecovery(): VaultJournalResult<VaultAdmissionRecovery> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultJournalResult.Success(VaultLostAdmission.inspect(writer, metadata(writer), mac))
        }
    }

    /** Explicitly abandons an existing never-Staged reservation; no request or replacement payload is admitted. */
    suspend fun abandonReservationAfterKeyLoss(epoch: UUID, operation: UUID): VaultJournalResult<Unit> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultLostAdmission.requireMissing(writer, metadata(writer), epoch, mac)
            val abandonment = VaultAbandonment(files, cipher)
            val generation = abandonment.inspectStored(writer, epoch, operation)
            abandonment.cleanup(writer, epoch, operation, generation)
            VaultJournalResult.Success(Unit)
        }
    }

    /** Reconciles existing intent with the actual original ordinary CAS and AES scope after request-key loss. */
    suspend fun reconcileProviderAfterKeyLoss(epoch: UUID, operation: UUID,
        ordinary: ProviderStore): VaultJournalResult<ProviderActivationReceipt> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultJournalResult.Success(VaultReferenceActivation(files, mac, cipher, leases)
                .recover(writer, metadata(writer), epoch, operation, ordinary))
        }
    }

    /** Explicit inactive discard still requires actual bound-store absence; no ordinary reference is silently cleared. */
    suspend fun abandonProviderAfterKeyLoss(epoch: UUID, operation: UUID, ordinary: ProviderStore): VaultJournalResult<Unit> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            val meta = metadata(writer)
            VaultLostAdmission.requireMissing(writer, meta, epoch, mac)
            VaultProviderOwnership.requireOwner(writer, ordinary)
            VaultProviderAbandonment(files, cipher).abandon(writer, meta, epoch, operation, ordinary)
            VaultJournalResult.Success(Unit)
        }
    }

    private enum class OpenMode { Normal, ExistingRecovery, BootstrapRecovery }

    private suspend fun bootstrap(mode: OpenMode) {
        database.useWriterConnection { writer ->
            qualify(writer)
            var meta = VaultSql.meta(writer)
            if (meta == null) {
                VaultSql.requireState(mode == OpenMode.Normal && location.fresh && VaultSql.scalar(writer, "SELECT COUNT(*) FROM vault_meta") == 0L)
                val epoch = UUID.randomUUID()
                val reservation = EpochKeyReservation.fresh()
                writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                    VaultSql.execute(this, "INSERT INTO admission_epochs(epoch,ordinal,keyId,state) VALUES(?,1,?,1)") {
                        bindBlob(1, VaultSql.bytes(epoch)); bindBlob(2, VaultSql.bytes(reservation.key.id))
                    }
                    VaultSql.execute(this,
                        "INSERT INTO vault_meta(id,schemaVersion,vaultId,admissionEpoch,revision,nextOrdinal,retiredThrough,recoveryState) " +
                            "VALUES(1,3,?,?,0,2,0,0)",
                    ) { bindBlob(1, VaultSql.bytes(location.vault)); bindBlob(2, VaultSql.bytes(epoch)) }
                    VaultJournalProbe.reached(VaultJournalStep.BeforeBootstrapCommit)
                }
                fileValue(files.checkJournal(location.vault, synchronize = true))
                VaultJournalProbe.reached(VaultJournalStep.BootstrapReserved)
                cryptoValue(mac.provision(reservation), VaultJournalFailure.EpochKeyUnavailable)
                VaultJournalProbe.reached(VaultJournalStep.EpochKeyCreated)
                meta = metadata(writer)
            }
            VaultSql.requireState(meta.vault == location.vault && VaultSql.scalar(writer, "SELECT COUNT(*) FROM vault_meta") == 1L)
            if (mode == OpenMode.BootstrapRecovery) {
                VaultBootstrapRecovery(mac).inspect(writer, meta)
                return@useWriterConnection
            }
            val epoch = VaultSql.epoch(writer, meta.epoch)
            VaultSql.requireState(epoch.state in VaultSql.PREPARING..VaultSql.OPEN)
            // A completed generation is existing authority, never an implicit bootstrap reservation.
            if (startup != null && mode == OpenMode.Normal) VaultSql.requireState(epoch.state == VaultSql.OPEN)
            if (mode == OpenMode.ExistingRecovery) VaultSql.requireState(epoch.state == VaultSql.OPEN)
            else cryptoValue(mac.inspect(epoch.key), VaultJournalFailure.EpochKeyUnavailable)
            if (epoch.state == VaultSql.PREPARING) {
                VaultBootstrapRecovery(mac).inspect(writer, meta)
                if (meta.revision == Long.MAX_VALUE) VaultAdmission.reject(VaultJournalFailure.BudgetExceeded)
                writer.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
                    VaultSql.execute(this, "UPDATE admission_epochs SET state=2 WHERE epoch=? AND state=1") {
                        bindBlob(1, VaultSql.bytes(epoch.id))
                    }
                    VaultSql.requireState(VaultSql.scalar(this, "SELECT changes()") == 1L)
                    VaultSql.execute(this, "UPDATE vault_meta SET revision=revision+1 WHERE id=1")
                    VaultJournalProbe.reached(VaultJournalStep.BeforeEpochOpenCommit)
                }
            }
            VaultSql.requireState(VaultSql.scalar(writer, "SELECT COUNT(*) FROM admission_epochs WHERE state=2") == 1L)
            fileValue(files.checkJournal(location.vault, synchronize = true))
            VaultJournalProbe.reached(VaultJournalStep.EpochOpened)
        }
    }

    /** Validates an existing empty Preparing epoch without provisioning, deleting or opening it. */
    suspend fun inspectBootstrapRecovery(): VaultJournalResult<VaultBootstrapPreparation> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultJournalResult.Success(VaultBootstrapRecovery(mac).inspect(writer, metadata(writer)))
        }
    }

    /** Exact explicit initial repair; only confirmed MissingKey permits a fresh epoch/alias reservation. */
    suspend fun repairBootstrap(expectedEpoch: UUID): VaultJournalResult<VaultJournalStatus> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultJournalResult.Success(VaultBootstrapRecovery(mac).repair(writer, metadata(writer), expectedEpoch))
        }
    }

    /** Explicit expected-epoch maintenance; never credential rotation or session authority. */
    suspend fun rotateAdmissionEpoch(expectedEpoch: UUID): VaultJournalResult<VaultJournalStatus> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultJournalResult.Success(VaultEpochs(files, mac, cipher).rotate(writer, metadata(writer), expectedEpoch))
        }
    }

    /** Removes at most32 catalog rows, counting final-proof/binding pairs twice; preserves live providers' latest proof. */
    suspend fun reclaimForgottenGenerations(ordinary: ProviderStore): VaultJournalResult<VaultGenerationReclamation> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer); VaultProviderOwnership.requireOwner(writer, ordinary)
            VaultJournalResult.Success(VaultForgetReclamation(files, cipher, leases).generations(writer, metadata(writer), ordinary))
        }
    }

    /** Restores new admission only after pending work and prior retirement resolve; active credentials are retained. */
    suspend fun restoreAdmissionAfterKeyLoss(expectedEpoch: UUID): VaultJournalResult<VaultJournalStatus> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultJournalResult.Success(VaultEpochs(files, mac, cipher).restore(writer, metadata(writer), expectedEpoch))
        }
    }

    /** Removes at most32 empty provider bindings, only under proven actual ordinary-provider absence. */
    suspend fun reclaimEmptyProviderBindings(ordinary: ProviderStore): VaultJournalResult<VaultBindingReclamation> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer); VaultProviderOwnership.requireOwner(writer, ordinary)
            VaultJournalResult.Success(VaultForgetReclamation(files, cipher, leases).bindings(writer, metadata(writer), ordinary))
        }
    }

    /** One bounded expired receipt batch. Does not reserve/provision another epoch. */
    suspend fun retireAdmissionEpoch(ordinary: ProviderStore? = null): VaultJournalResult<VaultEpochReclamation> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultJournalResult.Success(VaultEpochs(files, mac, cipher).reclaim(writer, metadata(writer), ordinary))
        }
    }

    /** Atomic opaque candidate inspection; does not provision, delete or rotate anything. */
    suspend fun inspectEpochPreparation(): VaultJournalResult<VaultEpochPreparation> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultJournalResult.Success(VaultEpochs(files, mac, cipher).preparation(writer, metadata(writer)))
        }
    }

    /** Explicit exact-target repair only; a provisioned key must resume rotation instead. */
    suspend fun repairEpochPreparation(expectedCurrent: UUID, expectedPreparation: UUID): VaultJournalResult<VaultEpochRepair> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultJournalResult.Success(VaultEpochs(files, mac, cipher).repair(writer, metadata(writer), expectedCurrent, expectedPreparation))
        }
    }

    /** Repairs only an exact never-admitted successor while the current epoch's key is confirmed missing. */
    suspend fun repairEpochPreparationAfterKeyLoss(expectedCurrent: UUID,
        expectedPreparation: UUID): VaultJournalResult<VaultEpochRepair> = serialized {
        fileValue(files.checkJournal(location.vault))
        database.useWriterConnection { writer ->
            qualify(writer)
            VaultJournalResult.Success(VaultEpochs(files, mac, cipher)
                .repairAfterLoss(writer, metadata(writer), expectedCurrent, expectedPreparation))
        }
    }

    private suspend fun qualify(writer: Transactor) {
        val policy = VaultSql.qualify(writer)
        VaultJournalProbe.reached(VaultJournalStep.WriterQualified, policy)
    }

    private suspend fun metadata(writer: Transactor): VaultSql.Meta {
        val meta = VaultSql.meta(writer) ?: VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
        VaultSql.requireState(meta.vault == location.vault)
        return meta
    }

    /** Controls are bounded metadata; validating an owner never traverses retained payloads. */
    private suspend fun requireCurrentRoute() {
        try {
            val valid = if (startup == null) !fileValue(VaultFiles.hasGenerationLayout(context)) else
                startup.sameEvidence(fileValue(VaultStartupInspection.inspect(context)))
            if (!valid) VaultAdmission.reject(VaultJournalFailure.RecoveryRequired)
            if (startup != null) fileValue(files.checkJournal(location.vault))
        } catch (error: VaultJournalProblem) {
            leases.cancelAll()
            throw error
        }
    }

    private suspend fun cachedOwner(): VaultJournalResult<VaultJournal> = serialized {
        fileValue(files.checkJournal(location.vault))
        VaultJournalResult.Success(this)
    }

    private suspend fun <T> serialized(allowClosing: Boolean = false, action: suspend () -> VaultJournalResult<T>): VaultJournalResult<T> {
        currentCoroutineContext().ensureActive()
        if (!admission.tryLock()) return failure(VaultJournalFailure.Busy)
        return try {
            withContext(NonCancellable + Dispatchers.IO) {
                if (closed || closing && !allowClosing) return@withContext failure(VaultJournalFailure.Closed)
                try {
                    if (!allowClosing) requireCurrentRoute()
                    val result = action()
                    if (!allowClosing) {
                        try { requireCurrentRoute() } catch (_: VaultJournalProblem) {
                            // The action may have committed; changed selection cannot acknowledge its outcome.
                            leases.cancelAll()
                            return@withContext failure(VaultJournalFailure.OutcomeUnknown)
                        }
                    }
                    result
                } catch (error: VaultJournalProblem) {
                    failure(error.reason)
                } catch (error: Exception) {
                    // An admitted operation may have committed before a lost reply/exception.
                    // Never infer rollback or retry with a new identity. Debug retains failures.
                    VaultJournalProbe.failed(error)
                    failure(VaultJournalFailure.OutcomeUnknown)
                }
            }
        } finally { admission.unlock() }
    }

    override fun toString(): String = "VaultJournal"

    companion object {
        private val opening = Mutex()
        private val owners = mutableMapOf<String, VaultJournal>()

        /** Opens only the fixed no-backup namespace; unknown/lost state is never reset. */
        suspend fun open(context: Context): VaultJournalResult<VaultJournal> {
            if (!cached(context)) {
                when (val prepared = prepareNewLayout(context)) {
                    is VaultJournalResult.Failure -> return prepared
                    is VaultJournalResult.Success -> Unit
                }
            }
            return openExisting(context, OpenMode.Normal)
        }

        /**
         * Bootstraps a new layout when, and only when, there is nothing that could be adopted.
         *
         * It deliberately decides **only** whether genesis should run. Refusing legacy or
         * inconsistent material is `openExisting`'s job, under the opening lock — deciding it
         * here would pre-empt that lock and turn a contended open into a refusal instead of Busy.
         *
         * Genesis itself must run outside the lock, because it drives its own admitted recovery
         * steps and that lane is not reentrant.
         */
        private suspend fun prepareNewLayout(context: Context): VaultJournalResult<Unit> {
            val snapshot = when (val observed = VaultStartupInspection.inspect(context)) {
                is VaultFileResult.Success -> observed.value
                is VaultFileResult.Failure -> return VaultJournalResult.Failure(startupFailure(observed.reason))
            }
            val fresh = VaultStartupSelection.inspect(snapshot)?.kind == VaultStartupSelection.Kind.Fresh
            return if (fresh || VaultGenesis.resuming(snapshot)) VaultGenesis.ensure(context)
            else VaultJournalResult.Success(Unit)
        }

        private suspend fun cached(context: Context): Boolean = withContext(Dispatchers.IO) {
            val path = runCatching { context.noBackupFilesDir.canonicalPath }.getOrNull()
                ?: return@withContext false
            synchronized(owners) { owners.containsKey(path) }
        }

        /** An unreadable namespace is a recovery entry, never permission to fall back to v1. */
        private fun startupFailure(reason: VaultFileFailure): VaultJournalFailure = when (reason) {
            VaultFileFailure.Busy -> VaultJournalFailure.Busy
            VaultFileFailure.TemporarilyUnavailable -> VaultJournalFailure.TemporarilyUnavailable
            VaultFileFailure.OutcomeUnknown -> VaultJournalFailure.OutcomeUnknown
            else -> VaultJournalFailure.RecoveryRequired
        }


        /** Existing Open-epoch recovery only; never bootstraps or grants missing-MAC admission. */
        suspend fun openForRecovery(context: Context): VaultJournalResult<VaultJournal> = openExisting(context, OpenMode.ExistingRecovery)

        /** Existing empty Preparing epoch only; inspection does not create or open a key/epoch. */
        suspend fun openForBootstrapRecovery(context: Context): VaultJournalResult<VaultJournal> = openExisting(context, OpenMode.BootstrapRecovery)

        /**
         * Read-only recovery evidence under the real opening guard. A cached owner must be
         * explicitly closed and its leases drained; inspection never silently cancels healthy use.
         * The returned snapshot is not a durable authorization and must be reacquired before writing.
         */
        suspend fun inspectRecoveryLayout(context: Context): VaultJournalResult<VaultLayoutSnapshot> =
            recoveryOpening(context, writing = false) {
                VaultJournalResult.Success(fileValue(VaultLayoutInspection.inspect(context)))
            }

        /** Preserves one explicitly observed inert control; never closes a healthy cached owner. */
        suspend fun preserveControl(context: Context, request: VaultControlCapture): VaultJournalResult<Unit> =
            recoveryOpening(context, writing = true) { VaultControlArchives.preserve(context, request) }

        /** Publishes only an independently validated replacement intent; candidate selection remains gated. */
        suspend fun publishReplacementIntent(
            context: Context, request: VaultIntentPublication,
        ): VaultJournalResult<Unit> =
            recoveryOpening(context, writing = true) { VaultIntentPublisher.publish(context, request) }

        /** Existing empty candidate/key evidence only; no bootstrap, migration, selection or cached owner. */
        suspend fun inspectReplacementCandidate(
            context: Context, intent: VaultControlRecord.Replacement,
        ): VaultJournalResult<VaultCandidateReadiness> =
            recoveryOpening(context, writing = false) { VaultCandidateInspection.inspect(context, intent) }

        /** Allocates/resynchronizes only an exactly observed empty candidate; no owner or readiness authority. */
        suspend fun allocateReplacementCandidate(
            context: Context, request: VaultCandidateAllocation,
        ): VaultJournalResult<VaultLayoutSnapshot> =
            recoveryOpening(context, writing = true) { VaultCandidateAllocator.allocate(context, request) }

        /** Prepares one exact unselected candidate; returns post-close evidence, never a consumer owner. */
        suspend fun prepareReplacementCandidate(
            context: Context, request: VaultCandidatePreparation,
        ): VaultJournalResult<VaultCandidateReadiness> =
            recoveryOpening(context, writing = true) { VaultCandidatePreparer.prepare(context, request) }

        /** Exact selection/completion publication only; never exposes a replacement consumer owner. */
        suspend fun publishReplacementPhase(
            context: Context, request: VaultPhasePublication,
        ): VaultJournalResult<Unit> =
            recoveryOpening(context, writing = true) { VaultPhasePublisher.publish(context, request) }

        /** One admission lane for inspection and bounded recovery writes; normal open/close is unchanged. */
        private suspend fun <T> recoveryOpening(
            context: Context, writing: Boolean, action: suspend () -> VaultJournalResult<T>,
        ): VaultJournalResult<T> {
            currentCoroutineContext().ensureActive()
            if (!opening.tryLock()) return failure(VaultJournalFailure.Busy)
            return try {
                val execution = if (writing) NonCancellable + Dispatchers.IO else Dispatchers.IO
                withContext(execution) {
                    try {
                        val path = context.noBackupFilesDir.canonicalPath
                        if (synchronized(owners) { owners.containsKey(path) }) {
                            failure(VaultJournalFailure.Busy)
                        } else action()
                    } catch (error: VaultJournalProblem) {
                        failure(error.reason)
                    } catch (_: java.io.IOException) {
                        failure(VaultJournalFailure.TemporarilyUnavailable)
                    } catch (_: SecurityException) {
                        failure(VaultJournalFailure.TemporarilyUnavailable)
                    }
                }
            } finally { opening.unlock() }
        }

        private suspend fun openExisting(context: Context, mode: OpenMode): VaultJournalResult<VaultJournal> {
            currentCoroutineContext().ensureActive()
            if (!opening.tryLock()) return failure(VaultJournalFailure.Busy)
            return try {
                withContext(NonCancellable + Dispatchers.IO) {
                    var database: VaultDatabase? = null
                    var driver: OwnedSqliteDriver? = null
                    var retained = false
                    try {
                        val path = context.noBackupFilesDir.canonicalPath
                        synchronized(owners) { owners[path] }?.let { return@withContext it.cachedOwner() }
                        val startup = if (fileValue(VaultFiles.hasGenerationLayout(context))) {
                            fileValue(VaultStartupInspection.inspect(context)).also {
                                VaultSql.requireState(VaultStartupSelection.inspect(it)?.kind == VaultStartupSelection.Kind.Selected)
                            }
                        } else null
                        // Bootstrap recovery repairs a half-initialized *initial* epoch, and only
                        // the legacy shape can present one: under genesis the initial epoch is
                        // created during candidate preparation, and an interrupted preparation is
                        // retried rather than repaired. Refusing a generation layout here keeps
                        // the two recovery mechanisms acting on disjoint states instead of both
                        // being able to write to one vault, which is the hazard that matters far
                        // more than the duplication.
                        VaultSql.requireState(startup == null || mode != OpenMode.BootstrapRecovery)
                        // Normal opening never falls back to v1. Losing the v2 container is
                        // indistinguishable from a pre-v2 installation, so retained legacy
                        // material routes to explicit recovery rather than silently becoming
                        // current authority (INV-113). Genesis has already run by this point for
                        // anything that had nothing to adopt, so Normal always has a layout here.
                        // The refusal belongs under the opening lock, so a contended open still
                        // reports Busy rather than being pre-empted by a classification.
                        VaultSql.requireState(startup != null || mode != OpenMode.Normal)
                        val files = fileValue(if (startup == null) VaultFiles.open(context, allowCreate = mode == OpenMode.Normal)
                            else VaultFiles.openSelected(context, startup))
                        val location = fileValue(files.prepareJournal(allowCreate = startup == null && mode == OpenMode.Normal && fileValue(files.hasJournalHeadroom())))
                        val ownedDriver = OwnedSqliteDriver(existingOnly = startup != null)
                        driver = ownedDriver
                        // SQLite NOFOLLOW also rejects Android's aliased data-path components.
                        // The selected adapter binds each private ancestor before resolving this path.
                        val databasePath = if (startup == null) location.file.path else location.file.canonicalPath
                        val db = Room.databaseBuilder<VaultDatabase>(context, databasePath)
                            .addMigrations(VaultSchemaOneToTwo, VaultSchemaTwoToThree)
                            .setDriver(ownedDriver)
                            .addCallback(object : RoomDatabase.Callback() {
                                override fun onCreate(connection: SQLiteConnection) {
                                    VaultSql.requireState(startup == null)
                                }
                                override fun onOpen(connection: SQLiteConnection) {
                                    if (startup != null) fileValue(files.checkJournal(location.vault))
                                }
                            })
                            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
                            .setQueryCoroutineContext(Dispatchers.IO).build()
                        database = db
                        val owner = VaultJournal(context, files, location, db, ownedDriver, path, startup)
                        owner.requireCurrentRoute()
                        owner.bootstrap(mode)
                        owner.requireCurrentRoute()
                        synchronized(owners) { owners[path] = owner }
                        retained = true
                        VaultJournalResult.Success(owner)
                    } catch (error: VaultJournalProblem) {
                        failure(error.reason)
                    } catch (error: Exception) {
                        VaultJournalProbe.failed(error)
                        failure(VaultJournalFailure.OutcomeUnknown)
                    } finally {
                        if (!retained) try { database?.close() } finally { driver?.close() }
                    }
                }
            } finally { opening.unlock() }
        }

        private fun failure(reason: VaultJournalFailure) = VaultJournalResult.Failure(reason)


    }
}
