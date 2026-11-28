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
import com.goldenageretro.persistence.ProviderCredentialReference
import com.goldenageretro.persistence.ProviderStore
import java.util.UUID

/**
 * Explicitly requested credential-store recovery (VAULT-RECOVERY.md, Selected boundary; IMP-17.01 R1).
 *
 * Two repairs, each chosen from what actually failed rather than from a guess:
 *
 * - **A vault that cannot be opened** receives a fresh replacement generation through the same
 *   intent/allocation/preparation/selection/completion walk genesis uses, with every existing root
 *   preserved as a source. Nothing is rebuilt in place, swept, renamed or adopted, so the damaged
 *   or unowned generation stays byte-for-byte where it was, protected and unused.
 * - **A vault whose equality (request-MAC) key is gone** finishes or discards each pending provider
 *   intent through its existing after-loss protocol, repairs a never-admitted successor and then
 *   restores admission. Every active credential and ordinary reference is kept.
 *
 * Startup never calls this; [VaultJournal.open] refuses and leaves the decision to the person.
 * Busy, closed, temporarily unavailable and over-budget results are returned unchanged: they are not
 * damage and never start a replacement. Ordinary library and settings rows are never written here.
 */
internal object VaultRecoveryCoordinator {
    /** Open refusals that an explicit request may answer with a replacement generation. */
    private val replaceable = setOf(VaultJournalFailure.RecoveryRequired, VaultJournalFailure.OutcomeUnknown)

    /** Retirement batches of32 cover the10,000-receipt epoch ceiling; reaching the bound reports Busy. */
    private const val MAX_RETIREMENT_BATCHES = 320

    /** The preservation slots, in order; never reused, so an earlier preserved stage is never overwritten. */
    private val retainedSlots = listOf(VaultControlSlot.Retained0, VaultControlSlot.Retained1, VaultControlSlot.Retained2)

    /**
     * Opens the selected vault, replacing an unopenable generation only because the caller asked.
     * A healthy vault is returned as it is. An equality-key loss returns the existing recovery owner,
     * which [restoreAdmission] then repairs.
     */
    suspend fun reopen(context: Context): VaultJournalResult<VaultJournal> {
        val normal = VaultJournal.open(context)
        if (normal !is VaultJournalResult.Failure) return normal
        return when (normal.reason) {
            VaultJournalFailure.EpochKeyUnavailable -> VaultJournal.openForRecovery(context)
            in replaceable -> when (val replaced = replace(context)) {
                is VaultJournalResult.Failure -> replaced
                is VaultJournalResult.Success -> VaultJournal.open(context)
            }
            else -> normal
        }
    }

    /**
     * Publishes, or resumes, one replacement generation that preserves every observed root.
     *
     * An in-progress intent is resumed exactly; a completed selection that no longer opens is
     * superseded; a retained v1 root receives a container beside it. A process death at any step
     * leaves a layout this resumes exactly once (baseline 528). An inconsistent phase, more roots
     * than the retained ceiling or any control the publication rules do not admit refuses without
     * writing — the person keeps every byte and can still use Try again.
     */
    suspend fun replace(context: Context): VaultJournalResult<Unit> {
        var snapshot = when (val observed = VaultJournal.inspectRecoveryLayout(context)) {
            is VaultJournalResult.Failure -> return observed
            is VaultJournalResult.Success -> observed.value
        }
        // Nothing exists to preserve: ordinary opening bootstraps that state, recovery has no part in it.
        if (snapshot.parent == null) return VaultJournalResult.Failure(VaultJournalFailure.RecoveryRequired)
        if (snapshot.container == null) {
            when (val created = VaultFiles.createRecoveryContainer(context)) {
                is VaultFileResult.Failure -> return VaultJournalResult.Failure(translate(created.reason))
                is VaultFileResult.Success -> Unit
            }
            snapshot = when (val observed = VaultJournal.inspectRecoveryLayout(context)) {
                is VaultJournalResult.Failure -> return observed
                is VaultJournalResult.Success -> observed.value
            }
        }
        val durable = VaultGenesis.durableIntent(snapshot)
        // A completed pair is historical whatever has since happened to its root — a lost anchor or
        // journal is exactly the damage being recovered — so it is superseded, never resumed.
        if (durable != null && !completed(snapshot, durable)) {
            return when (VaultReplacementPhases(durable).inspect(snapshot)) {
                VaultReplacementPhase.IntentPublished, VaultReplacementPhase.SelectionPublished ->
                    VaultGenesis.advance(context, durable)
                // Death after the intent's rename left its empty stage; advance finishes that publication.
                null -> if (VaultGenesis.publicationStageLeft(snapshot, durable)) VaultGenesis.advance(context, durable)
                    else VaultJournalResult.Failure(VaultJournalFailure.RecoveryRequired)
                else -> VaultJournalResult.Failure(VaultJournalFailure.RecoveryRequired)
            }
        }
        snapshot = when (val kept = preserveUnpublishedStage(context, snapshot)) {
            is VaultJournalResult.Failure -> return kept
            is VaultJournalResult.Success -> kept.value
        }
        return VaultGenesis.publishIntent(context, snapshot, preserve = true)
    }

    /**
     * A process death while an earlier request was writing its intent can leave that record, whole
     * or partial, in replacement.pending before the rename. It never became durable, and a fresh
     * intent can never extend it, so it would refuse every later request (baseline 528). It is not
     * adopted and not deleted: the stage moves, byte for byte, into the first free retained-control
     * slot through the existing exact preservation, and a fresh intent follows. An empty stage is
     * still reused as before. With every retained slot taken this refuses and changes nothing.
     */
    private suspend fun preserveUnpublishedStage(
        context: Context, snapshot: VaultLayoutSnapshot,
    ): VaultJournalResult<VaultLayoutSnapshot> {
        val stage = snapshot.controls[VaultControlSlot.ReplacementPending]
        if ((stage?.file?.size ?: 0) == 0) return VaultJournalResult.Success(snapshot)
        val slot = retainedSlots.firstOrNull { it !in snapshot.controls }
            ?: return VaultJournalResult.Failure(VaultJournalFailure.BudgetExceeded)
        val capture = VaultControlCapture.create(snapshot, VaultControlSlot.ReplacementPending, slot)
            ?: return VaultJournalResult.Failure(VaultJournalFailure.RecoveryRequired)
        return when (val preserved = VaultJournal.preserveControl(context, capture)) {
            is VaultJournalResult.Failure -> preserved
            is VaultJournalResult.Success -> VaultJournal.inspectRecoveryLayout(context)
        }
    }

    /** The observed selection and completion are exactly [intent]'s canonical pair. */
    private fun completed(snapshot: VaultLayoutSnapshot, intent: VaultControlRecord.Replacement): Boolean {
        val phases = VaultReplacementPhases(intent)
        return snapshot.controls[VaultControlSlot.Selected]?.file?.copyBytes()?.contentEquals(phases.selectionBytes()) == true &&
            snapshot.controls[VaultControlSlot.Completed]?.file?.copyBytes()?.contentEquals(phases.completionBytes()) == true
    }

    /**
     * Equality-key loss only, on the owner [reopen] returned. A healthy owner is left untouched.
     *
     * Pending provider work is finished when its original ordinary commit exists and discarded when
     * actual ordinary absence is proven — the same choice a deliberate retry makes, because a request
     * whose equality key is gone can never be replayed. A saved draft is not pending work: it is not
     * listed here and moves to the restored epoch untouched (INV-383). An unfinished draft save is the
     * person's unsaved text: recovery never discards it and reports Busy instead. Every step
     * revalidates actual MissingKey.
     */
    suspend fun restoreAdmission(owner: VaultJournal, ordinary: ProviderStore): VaultJournalResult<VaultJournalStatus> {
        when (val status = owner.status()) {
            is VaultJournalResult.Success -> return status
            is VaultJournalResult.Failure -> if (status.reason != VaultJournalFailure.EpochKeyUnavailable) return status
        }
        return try {
            val recovery = value(owner.inspectAdmissionRecovery())
            for (pending in recovery.pending) resolve(owner, ordinary, recovery, pending)
            value(owner.inspectEpochPreparation()).candidate?.let {
                value(owner.repairEpochPreparationAfterKeyLoss(recovery.epoch, it))
            }
            retirePrior(owner, ordinary)
            owner.restoreAdmissionAfterKeyLoss(recovery.epoch)
        } catch (error: VaultJournalProblem) {
            VaultJournalResult.Failure(error.reason)
        }
    }

    private suspend fun resolve(owner: VaultJournal, ordinary: ProviderStore,
        recovery: VaultAdmissionRecovery, pending: VaultPendingRecovery) {
        val epoch = recovery.epoch
        val operation = pending.operation
        val provider = pending.context.binding
        if (pending.context.purpose != SecretPurpose.ProviderCredential) VaultAdmission.reject(VaultJournalFailure.Busy)
        when {
            pending.kind == SecretOperationKind.Forget -> value(owner.resumeProviderForget(epoch, operation, ordinary))
            pending.phase == VaultSql.RESERVED -> value(owner.abandonReservationAfterKeyLoss(epoch, operation))
            pending.phase == VaultSql.REVOKING ->
                if (value(owner.providerReservationPending(provider, epoch, operation, ordinary))) {
                    value(owner.abandonReservationAfterKeyLoss(epoch, operation))
                } else value(owner.abandonProviderAfterKeyLoss(epoch, operation, ordinary))
            committed(ordinary, recovery.vault, provider, pending) ->
                value(owner.reconcileProviderAfterKeyLoss(epoch, operation, ordinary))
            else -> value(owner.abandonProviderAfterKeyLoss(epoch, operation, ordinary))
        }
    }

    /** The original ordinary CAS names this exact generation; reconciliation revalidates it under its guard. */
    private suspend fun committed(ordinary: ProviderStore, vault: UUID, provider: UUID, pending: VaultPendingRecovery): Boolean {
        val record = ordinary.read(provider).record ?: return false
        val reference = ProviderCredentialReference(vault, pending.context.generation, pending.context.revision)
        return record.reference == reference && record.proof?.operation == pending.operation
    }

    /** A prior epoch still retiring would make restoration Busy; reclaim its expired receipts first. */
    private suspend fun retirePrior(owner: VaultJournal, ordinary: ProviderStore) {
        repeat(MAX_RETIREMENT_BATCHES) {
            if (!value(owner.retireAdmissionEpoch(ordinary)).more) return
        }
        VaultAdmission.reject(VaultJournalFailure.Busy)
    }

    private fun <T> value(result: VaultJournalResult<T>): T = when (result) {
        is VaultJournalResult.Success -> result.value
        is VaultJournalResult.Failure -> throw VaultJournalProblem(result.reason)
    }

    /** A refused container is a recovery entry, never a reason to fall back to v1. */
    private fun translate(reason: VaultFileFailure): VaultJournalFailure = when (reason) {
        VaultFileFailure.Busy -> VaultJournalFailure.Busy
        VaultFileFailure.TemporarilyUnavailable -> VaultJournalFailure.TemporarilyUnavailable
        VaultFileFailure.OutcomeUnknown -> VaultJournalFailure.OutcomeUnknown
        else -> VaultJournalFailure.RecoveryRequired
    }
}
