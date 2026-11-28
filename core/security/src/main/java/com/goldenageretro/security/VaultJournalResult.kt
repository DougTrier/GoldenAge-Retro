/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.util.UUID

/** Typed outcomes do not expose SQLite/OS text or convert uncertainty into success. */
internal enum class VaultJournalFailure {
    Invalid, Busy, Closed, Conflict, Expired, BudgetExceeded, EpochKeyUnavailable,
    ReauthenticationRequired, RecoveryRequired, TemporarilyUnavailable, OutcomeUnknown, UnsupportedState, Revoked,
}

internal sealed interface VaultJournalResult<out T> {
    class Success<T>(val value: T) : VaultJournalResult<T> {
        override fun toString(): String = "VaultJournalSuccess"
    }
    class Failure(val reason: VaultJournalFailure) : VaultJournalResult<Nothing> {
        override fun toString(): String = "VaultJournalFailure(${reason.name})"
    }
}

/** Internal admission identity, not a credential or permission to start any external action. */
internal class VaultJournalStatus(val vault: UUID, val epoch: UUID, val revision: Long) {
    override fun toString(): String = "VaultJournalStatus"
}

/** Staged and authenticated ciphertext only; ordinary-reference activation is still required. */
internal class StagedCredential(val context: VaultContext, val operation: UUID) {
    override fun toString(): String = "StagedCredential"
}

/** Observed on the actual writer before its transaction. */
internal class VaultWriterPolicy(val synchronous: Long, val foreignKeys: Long, val journal: String, val sqlite: String)

/** Exact bounded maintenance progress, not a claim that active credentials were revoked. */
internal class VaultEpochReclamation(val removedReceipts: Int, val more: Boolean)

/** Bounded count of completed detached generation records, never current credentials. */
internal class VaultGenerationReclamation(val removed: Int, val more: Boolean)

/** Bounded count of empty provider bindings proven absent from the actual ordinary store. */
internal class VaultBindingReclamation(val removed: Int, val more: Boolean)

/** Exact never-admitted preparation; opaque identities are not key aliases or credential authority. */
internal class VaultBootstrapPreparation(val vault: UUID, val epoch: UUID, val revision: Long) {
    override fun toString(): String = "VaultBootstrapPreparation"
}

/** Bounded immutable observations only; all actions revalidate the actual current epoch/key/state. */
internal class VaultAdmissionRecovery(val vault: UUID, val epoch: UUID, val revision: Long, pending: List<VaultPendingRecovery>) {
    val pending: List<VaultPendingRecovery> = java.util.Collections.unmodifiableList(pending.toList())
    override fun toString(): String = "VaultAdmissionRecovery"
}

/** An existing operation identity and context, never a plaintext payload, alias or use lease. */
internal class VaultPendingRecovery(val operation: UUID, val context: VaultContext, val kind: SecretOperationKind, val phase: Int) {
    override fun toString(): String = "VaultPendingRecovery"
}

/** Snapshot for an exact repair request; opaque epoch IDs grant no secret-use authority. */
internal class VaultEpochPreparation(val current: UUID, val candidate: UUID?, val repairing: Boolean)
internal enum class VaultEpochRepair { Repaired, NoPreparation, ReadyToResume }

/** Actual durable boundaries; fault callbacks are debug-only. */
internal enum class VaultJournalStep {
    WriterQualified, BeforeBootstrapCommit, BootstrapReserved, EpochKeyCreated,
    BeforeEpochOpenCommit, EpochOpened, BeforeReservationCommit, OperationReserved,
    GenerationKeyCreated, RecordPublished, BeforeStageCommit, StageCommitted,
    BeforeAbandonFenceCommit, AbandonFenced, AbandonKeyDeleted, AbandonFilesRemoved,
    BeforeAbandonCommit, AbandonCommitted,
    BeforeEpochReservationCommit, EpochReserved, RotationKeyReady, BeforeEpochFenceCommit, EpochFenced,
    RetirementKeyDeleted, BeforeRetirementBatchCommit, RetirementBatchCommitted,
    BeforeEpochRepairFenceCommit, EpochRepairFenced, EpochRepairKeyDeleted,
    BeforeEpochRepairCommit, EpochRepairCommitted,
    BeforeProviderBindingCommit, ProviderBindingCommitted,
    BeforeProviderAbandonFenceCommit, ProviderAbandonFenced, ProviderAbandonKeyDeleted,
    ProviderAbandonFilesRemoved, BeforeProviderAbandonCommit, ProviderAbandonCommitted,
    ProviderObserved, BeforeReferenceCommit, ReferenceCommitted, BeforeActivationCommit, ActivationCommitted,
    ProviderLeaseAcquired, ProviderLeaseReady,
    ReplacedKeyDeleted, ReplacedFilesRemoved, BeforeReplacedCommit, ReplacedCommitted,
    BeforeReplacedReclaimCommit, ReplacedReclaimed,
    RevisionColumnAdded, RevisionValuesCopied, RevisionMetadataUpdated,
    BeforeForgetFenceCommit, ForgetFenced, ForgetOrdinaryCleared, ForgetKeyDeleted, ForgetFilesRemoved,
    BeforeForgetCommit, ForgetCommitted,
    BeforeForgottenReclaimCommit, ForgottenReclaimed, BeforeEmptyBindingReclaimCommit, EmptyBindingsReclaimed,
    BeforeBootstrapReplacementCommit, BootstrapReplacementReserved, BootstrapReplacementKeyCreated,
    BeforeBootstrapRecoveryOpenCommit, BootstrapRecoveryOpened,
}
