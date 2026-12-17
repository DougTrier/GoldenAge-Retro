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
import com.goldenageretro.persistence.ProviderCommand
import com.goldenageretro.persistence.ProviderConnection
import com.goldenageretro.persistence.ProviderCredentialReference
import com.goldenageretro.persistence.ProviderMutation
import com.goldenageretro.persistence.ProviderRead
import com.goldenageretro.persistence.ProviderReferenceClear
import com.goldenageretro.persistence.ProviderResult
import com.goldenageretro.persistence.ProviderStore
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import com.goldenageretro.persistence.CredentialIo
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/** Bounded codes only. Absence is separately proven; storage/key failure is never signed out. */
enum class CredentialFailure {
    Invalid, Busy, Closed, Conflict, Expired, BudgetExceeded, EpochKeyUnavailable,
    ReauthenticationRequired, RecoveryRequired, TemporarilyUnavailable, OutcomeUnknown, UnsupportedState, Revoked,
}

/** No platform exception text, credential material or use authority in diagnostics. */
sealed interface CredentialResult<out T> {
    /** The named operation succeeded; the value's own contract defines its authority. */
    class Success<T>(val value: T) : CredentialResult<T> { override fun toString() = "CredentialSuccess" }
    /** Actual stores prove no credential; unavailable storage never returns this result. */
    data object Absent : CredentialResult<Nothing>
    /** A bounded failure code, without the platform cause or secret material. */
    class Failure(val reason: CredentialFailure) : CredentialResult<Nothing> {
        override fun toString() = "CredentialFailure(${reason.name})"
    }
}

internal class VaultProviderObservation(
    val vault: UUID, val epoch: UUID, val read: ProviderRead, val secretRevision: Long,
)

/** Frozen nonsecret observation. A later write never rebases this onto newer user choices. */
class ProviderCredentialSnapshot internal constructor(
    internal val authority: String,
    val provider: UUID,
    internal val observed: VaultProviderObservation,
    val pending: Boolean,
) {
    val hasCredential: Boolean get() = observed.read.record?.reference != null
    val revision: Long get() = observed.read.record?.revision ?: 0
    /** Nonsecret owner/version comparison only. Actual access still requires use(snapshot) and a live lease. */
    val observationFingerprint: String get() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeUTF(FINGERPRINT_DOMAIN); out.writeUTF(authority)
            for (id in listOf(observed.vault, observed.epoch, provider, observed.read.status.generation)) {
                writeUuid(out, id)
            }
            out.writeLong(revision); out.writeLong(observed.secretRevision)
            out.writeBoolean(pending); out.writeBoolean(hasCredential)
            val reference = observed.read.record?.reference
            out.writeBoolean(reference != null)
            if (reference != null) {
                writeUuid(out, reference.vault); writeUuid(out, reference.generation)
                out.writeLong(reference.secretRevision)
            }
        }
        return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()).joinToString("") {
            "%02x".format(it.toInt() and FINGERPRINT_BYTE_MASK)
        }
    }

    private fun writeUuid(out: DataOutputStream, value: UUID) {
        out.writeLong(value.mostSignificantBits); out.writeLong(value.leastSignificantBits)
    }

    override fun toString() = "ProviderCredentialSnapshot"

    private companion object {
        const val FINGERPRINT_DOMAIN = "GAR/provider-observation/1"
        const val FINGERPRINT_BYTE_MASK = 255
    }
}

private class CredentialProblem(val reason: CredentialFailure) : Exception()
// One admitted mutation/observation, with no queue retaining copied passwords while waiting.
private val compound = Mutex()
private suspend fun <T> admitted(action: suspend () -> T): T {
    if (!compound.tryLock()) fail(CredentialFailure.Busy)
    return try { action() } finally { compound.unlock() }
}
private fun fail(reason: CredentialFailure): Nothing = throw CredentialProblem(reason)
private fun <T> value(result: VaultJournalResult<T>): T = when (result) {
    is VaultJournalResult.Success -> result.value
    is VaultJournalResult.Failure -> fail(CredentialFailure.valueOf(result.reason.name))
}
private fun requireOrdinaryCommit(result: ProviderResult) {
    when (result) {
        is ProviderResult.Durable -> Unit
        is ProviderResult.Conflict -> fail(CredentialFailure.Conflict)
        ProviderResult.Busy -> fail(CredentialFailure.Busy)
        ProviderResult.Capacity -> fail(CredentialFailure.BudgetExceeded)
        else -> fail(CredentialFailure.OutcomeUnknown)
    }
}
private suspend fun <T> guarded(action: suspend () -> T): CredentialResult<T> =
    guardedResult { CredentialResult.Success(action()) }
private suspend fun <T> guardedResult(action: suspend () -> CredentialResult<T>): CredentialResult<T> =
    withContext(CredentialIo) {
        try { action() } catch (error: CancellationException) { throw error }
        catch (error: CredentialProblem) { CredentialResult.Failure(error.reason) }
        catch (_: IOException) { CredentialResult.Failure(CredentialFailure.OutcomeUnknown) }
        catch (_: android.database.sqlite.SQLiteException) {
            CredentialResult.Failure(CredentialFailure.OutcomeUnknown)
        }
        catch (_: SecurityException) { CredentialResult.Failure(CredentialFailure.TemporarilyUnavailable) }
    }

/**
 * Consumer boundary around the existing two-store protocol. No separate database, raw-key API,
 * transport authority or store close: ordinary storage is shared with the application's library.
 * Freeze an observation before remote validation, then supply it to put/forget. Network work uses
 * [use] and keeps every secret consumer within its structured callback.
 */
class ProviderCredentials internal constructor(private val owner: VaultJournal, private val ordinary: ProviderStore) {
    /** Reconciles existing committed intent, then returns a frozen nonsecret observation. */
    suspend fun observe(provider: UUID): CredentialResult<ProviderCredentialSnapshot> = guarded {
        admitted {
            recover(provider, discard = false)
            val observation = value(owner.observeProvider(provider, ordinary))
            val pending = value(owner.pendingProvider(provider, ordinary)).pending.isNotEmpty()
            ProviderCredentialSnapshot(ordinary.authority, provider, observation, pending)
        }
    }

    /** Caller-owned bytes are copied by stage; caller remains responsible for clearing its input. */
    suspend fun put(configuration: ProviderConnection, expected: ProviderCredentialSnapshot, secret: ByteArray,
        operation: UUID = UUID.randomUUID()): CredentialResult<Unit> =
        write(configuration, expected, secret, operation, migration = false)

    /** Automatic legacy admission never replaces ordinary history or abandons another pending intent. */
    suspend fun migrate(configuration: ProviderConnection, expected: ProviderCredentialSnapshot, secret: ByteArray,
        operation: UUID): CredentialResult<Unit> = write(configuration, expected, secret, operation, migration = true)

    private suspend fun write(configuration: ProviderConnection, expected: ProviderCredentialSnapshot,
        secret: ByteArray, operation: UUID, migration: Boolean): CredentialResult<Unit> {
        val refusal = when {
            secret.size > SecretPayload.MAX_SECRET -> CredentialFailure.Invalid
            !compound.tryLock() -> CredentialFailure.Busy
            else -> null
        }
        if (refusal != null) return CredentialResult.Failure(refusal)
        var owned: ByteArray? = null
        return try {
            val frozen = secret.copyOf().also { owned = it }
            putOwned(configuration, expected, frozen, operation, migration)
        } finally { owned?.fill(0); compound.unlock() }
    }

    private suspend fun putOwned(
        configuration: ProviderConnection, expected: ProviderCredentialSnapshot, secret: ByteArray, operation: UUID,
        migration: Boolean,
    ): CredentialResult<Unit> = guarded {
        requireSnapshot(expected, configuration.providerId)
        if (!configuration.enabled) fail(CredentialFailure.Invalid)
        val scope = configuration.credentialScope() ?: fail(CredentialFailure.Invalid)
        if (migration && expected.revision != 0L) fail(CredentialFailure.Conflict)
        recover(expected.provider, discard = !migration, retry = operation)
        if (migration && value(owner.pendingProvider(expected.provider, ordinary)).pending.any {
                it.operation != operation
            }) fail(CredentialFailure.RecoveryRequired)
        requireUnchanged(expected)
        val status = value(owner.status())
        val request = SecretRequest.create(SecretRequestIdentity(status.vault, status.epoch, operation,
            expected.provider, expected.revision, expected.observed.secretRevision,
            SecretPurpose.ProviderCredential, SecretOperationKind.Put), scope, secret)
            ?: fail(CredentialFailure.Invalid)
        request.use {
            val staged = value(owner.stage(it))
            val reference = ProviderCredentialReference(
                staged.context.vault, staged.context.generation, staged.context.revision,
            )
            val state = expected.observed.read.status
            requireOrdinaryCommit(ordinary.change(ProviderCommand(
                state.generation, state.epoch, operation, expected.revision,
                ProviderMutation.Put(configuration, reference),
            )))
            value(owner.reconcileProvider(status.epoch, operation, ordinary))
            value(owner.withProviderSecret(ordinary, expected.provider, reference) { actual, bytes ->
                if (!MessageDigest.isEqual(actual.credentialScope(), scope) ||
                    !MessageDigest.isEqual(bytes, secret)) {
                    fail(CredentialFailure.Conflict)
                }
            })
        }
        // Retire only detached replaced generations. Busy cleanup never changes write durability.
        val previous = expected.observed.read.record?.reference
        if (previous != null) owner.retireReplacedProvider(previous.generation, ordinary)
    }

    /** Exact scope and active actual row are rechecked by the vault at every acquisition. */
    suspend fun <T> use(expected: ProviderCredentialSnapshot, scope: ByteArray,
        action: suspend (ByteArray) -> T): CredentialResult<T> {
        if (scope.size !in 1..SecretPayload.MAX_SCOPE) return CredentialResult.Failure(CredentialFailure.Invalid)
        val frozen = scope.copyOf()
        return try { useOwned(expected, frozen, action) } finally { frozen.fill(0) }
    }

    private suspend fun <T> useOwned(expected: ProviderCredentialSnapshot, scope: ByteArray,
        action: suspend (ByteArray) -> T): CredentialResult<T> = guardedResult {
        requireSnapshot(expected, expected.provider)
        val reference = expected.observed.read.record?.reference
        if (reference == null) {
            requireUnchanged(expected)
            return@guardedResult if (expected.pending ||
                value(owner.pendingProvider(expected.provider, ordinary)).pending.isNotEmpty())
                CredentialResult.Failure(CredentialFailure.RecoveryRequired)
                else CredentialResult.Absent
        }
        var answer: CredentialResult<T>? = null
        value(owner.withProviderSecret(ordinary, expected.provider, reference) { actual, bytes ->
            if (!MessageDigest.isEqual(actual.credentialScope(), scope)) fail(CredentialFailure.Conflict)
            answer = CredentialResult.Success(action(bytes))
        })
        checkNotNull(answer)
    }

    /**
     * Exact observed login only. A late sign-out cannot revoke a replacement login.
     * Explicit disabled [ifAbsent] records nonsecret sign-out history when no ordinary row exists,
     * so retained legacy ciphertext cannot become authority again. Existing configuration is kept.
     */
    suspend fun forget(expected: ProviderCredentialSnapshot,
        ifAbsent: ProviderConnection? = null): CredentialResult<Unit> = guarded {
        admitted<Unit> {
            requireSnapshot(expected, expected.provider)
            prepareForget(expected, ifAbsent)
            val target = value(owner.observeProviderForget(expected.provider, ordinary))
            if (target != null) {
                if (expected.observed.read.record?.reference?.generation != target.generation) {
                    fail(CredentialFailure.Conflict)
                }
                target.request(UUID.randomUUID()).use { value(owner.forgetProvider(it, ordinary)) }
            } else if (!releaseForeign(expected)) {
                if (ifAbsent != null) rememberAbsent(expected, ifAbsent)
                else if (expected.pending) fail(CredentialFailure.RecoveryRequired)
            }
        }
    }

    /**
     * A reference naming another vault — one retained by an explicit replacement, or never present
     * on this device — has no authority here, and its ciphertext stays wherever it is. Sign-out clears
     * exactly that handle through the ordinary conditional clear, keeping the configuration, so a
     * login this vault can never use cannot survive a sign-out that reported success.
     */
    private suspend fun releaseForeign(expected: ProviderCredentialSnapshot): Boolean {
        val reference = expected.observed.read.record?.reference ?: return false
        if (reference.vault == expected.observed.vault) return false
        when (ordinary.clearCredentialReference(expected.provider, reference)) {
            ProviderReferenceClear.Cleared -> Unit
            ProviderReferenceClear.NotCurrent -> fail(CredentialFailure.Conflict)
            ProviderReferenceClear.Capacity -> fail(CredentialFailure.BudgetExceeded)
        }
        return true
    }

    private suspend fun prepareForget(expected: ProviderCredentialSnapshot, ifAbsent: ProviderConnection?) {
        if (ifAbsent != null && (ifAbsent.providerId != expected.provider || ifAbsent.enabled)) {
            fail(CredentialFailure.Invalid)
        }
        recover(expected.provider, discard = false)
        requireUnchanged(expected)
        if (ifAbsent != null && !expected.hasCredential) {
            recover(expected.provider, discard = true)
            requireUnchanged(expected)
        }
    }

    private suspend fun rememberAbsent(expected: ProviderCredentialSnapshot, configuration: ProviderConnection) {
        if (expected.observed.read.record != null) return
        val state = expected.observed.read.status
        requireOrdinaryCommit(ordinary.change(ProviderCommand(
            state.generation, state.epoch, UUID.randomUUID(), expected.revision,
            ProviderMutation.Put(configuration, null),
        )))
    }

    private suspend fun recover(provider: UUID, discard: Boolean, retry: UUID? = null) {
        val state = value(owner.pendingProvider(provider, ordinary))
        for (pending in state.pending) recoverOne(provider, state, pending, discard, retry)
    }

    private suspend fun recoverOne(
        provider: UUID, state: VaultAdmissionRecovery, pending: VaultPendingRecovery, discard: Boolean, retry: UUID?,
    ) {
        // Exact migration retry retains its encrypted source. Stage compares the full request MAC;
        // changed payload cannot reuse it. Other intents use their existing recovery protocols.
        when {
            pending.kind == SecretOperationKind.Forget -> {
                value(owner.resumeProviderForget(state.epoch, pending.operation, ordinary))
            }
            pending.operation == retry && pending.phase in VaultSql.RESERVED..VaultSql.STAGED -> Unit
            else -> {
                val record = ordinary.read(provider).record
                val reference = ProviderCredentialReference(
                    state.vault, pending.context.generation, pending.context.revision,
                )
                if (record?.reference == reference && record.proof?.operation == pending.operation) {
                    value(owner.reconcileProvider(state.epoch, pending.operation, ordinary))
                } else if (discard) {
                    // Each cleanup revalidates origin, owner and complete actual reference absence.
                    val reserved = pending.phase == VaultSql.RESERVED || pending.phase == VaultSql.REVOKING &&
                        value(owner.providerReservationPending(provider, state.epoch, pending.operation, ordinary))
                    if (reserved) {
                        value(owner.abandonProviderReservation(provider, state.epoch, pending.operation, ordinary))
                    } else value(owner.abandonProvider(state.epoch, pending.operation, ordinary))
                }
            }
        }
    }

    private fun requireSnapshot(snapshot: ProviderCredentialSnapshot, provider: UUID) {
        if (snapshot.authority != ordinary.authority || snapshot.provider != provider) fail(CredentialFailure.Conflict)
    }

    private suspend fun requireUnchanged(expected: ProviderCredentialSnapshot) {
        val current = value(owner.observeProvider(expected.provider, ordinary))
        if (current.vault != expected.observed.vault ||
            current.read.status.generation != expected.observed.read.status.generation ||
            current.secretRevision != expected.observed.secretRevision) fail(CredentialFailure.Conflict)
        if (current.read.record?.revision != expected.observed.read.record?.revision ||
            current.read.record?.reference != expected.observed.read.record?.reference) fail(CredentialFailure.Conflict)
    }

    /** Opens the application-owned vault and shared ordinary namespace; no reset or legacy adoption. */
    companion object {
        // Protect the compound write/recovery gap between the two existing admissions. Secret-use
        // callbacks never hold this lock, so Forget can cancel and drain them through the vault.
        /** Existing-only opening after equality-key loss cannot bind a new ordinary authority. */
        suspend fun open(context: Context): CredentialResult<ProviderCredentials> = withContext(CredentialIo) {
            val app = context.applicationContext
            val opened = when (val normal = VaultJournal.open(app)) {
                is VaultJournalResult.Failure -> if (normal.reason == VaultJournalFailure.EpochKeyUnavailable) {
                    VaultJournal.openForRecovery(app)
                } else normal
                is VaultJournalResult.Success -> normal
            }
            when (opened) {
                is VaultJournalResult.Failure -> CredentialResult.Failure(CredentialFailure.valueOf(opened.reason.name))
                is VaultJournalResult.Success -> {
                    val ordinary = ProviderStore.open(app, "goldenage-retro.db")
                    val adapter = ProviderCredentials(opened.value, ordinary)
                    guarded {
                        val binding = opened.value.bindProviderStore(ordinary)
                        if (binding is VaultJournalResult.Failure &&
                            binding.reason == VaultJournalFailure.EpochKeyUnavailable) {
                            // Existing authority can still support active AES use after equality-key loss.
                            // This read proves the exact recorded ordinary owner; it cannot bind a new one.
                            value(opened.value.observeProvider(UUID(0, 0), ordinary))
                        } else value(binding)
                        adapter
                    }
                }
            }
        }

        /**
         * The explicit recovery a person asks for when [open] refuses or new sign-in cannot be saved.
         * Never called at startup. A vault that cannot be opened is replaced by a fresh generation that
         * keeps the damaged one byte-for-byte and unused; an equality-key loss resolves pending work and
         * restores admission, keeping active logins. Logins held by a replaced vault need re-entry. The
         * shared ordinary library and settings are never cleared; Busy and temporary refusals change nothing.
         */
        suspend fun recover(context: Context): CredentialResult<ProviderCredentials> = withContext(CredentialIo) {
            val app = context.applicationContext
            when (val opened = VaultRecoveryCoordinator.reopen(app)) {
                is VaultJournalResult.Failure -> CredentialResult.Failure(CredentialFailure.valueOf(opened.reason.name))
                is VaultJournalResult.Success -> {
                    val ordinary = ProviderStore.open(app, "goldenage-retro.db")
                    val adapter = ProviderCredentials(opened.value, ordinary)
                    guarded {
                        admitted {
                            value(VaultRecoveryCoordinator.restoreAdmission(opened.value, ordinary))
                            value(opened.value.bindProviderStore(ordinary))
                        }
                        adapter
                    }
                }
            }
        }
    }
}
