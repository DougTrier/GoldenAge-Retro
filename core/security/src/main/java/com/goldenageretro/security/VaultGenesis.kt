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
import java.util.UUID

/**
 * Fresh-vault bootstrap, expressed as a replacement that retains no sources.
 *
 * Genesis deliberately owns no protocol of its own. It creates the v2 container and then drives
 * the already-qualified intent/allocation/preparation/selection/completion steps, because a second
 * bootstrap path would need its own separate proof of the same crash properties (INV-113).
 *
 * Resumable by construction: every step is chosen from a freshly observed phase, so an interrupted
 * genesis continues from whatever is durable. It is never a repair — an inconsistent layout returns
 * RecoveryRequired rather than erasing or relabelling anything.
 */
internal object VaultGenesis {

    /**
     * Recognizes an interrupted genesis, which the startup classifier cannot: once the container
     * exists the layout is no longer Fresh, but until the completion control lands it is not yet
     * Selected either, so classification is null. Without this a crash during genesis would strand
     * the user at RecoveryRequired forever — the failure the no-stranding rule exists to prevent.
     *
     * The predicate is deliberately narrow, because "resume" must never become "adopt". An empty
     * container can only be a genesis that died before its first control. A durable intent
     * qualifies only when it retains no sources and claims no prior selection or completion, which
     * no replacement of an existing vault can ever look like.
     */
    fun resuming(snapshot: VaultStartupSnapshot): Boolean {
        if (snapshot.parent == null) return false
        // No root or control material of any kind. Nothing exists that could be adopted, so this
        // is a genesis that died before or during container creation — including the case where
        // the parent directory exists but neither v1 nor v2 does.
        if (snapshot.roots.isEmpty() && snapshot.controls.isEmpty()) return true
        if (snapshot.container == null) return false
        val intent = snapshot.controls[VaultControlSlot.Replacement]?.file?.record()
            as? VaultControlRecord.Replacement ?: return false
        return intent.sources.isEmpty() && intent.previousSelection.digest == null &&
            intent.previousCompletion.digest == null
    }

    /** Only valid from Fresh or a recognized resume. Retained v1 refuses; never adopts or deletes it. */
    suspend fun ensure(context: Context): VaultJournalResult<Unit> {
        when (val created = VaultFiles.createGenesisContainer(context)) {
            is VaultFileResult.Success -> Unit
            is VaultFileResult.Failure -> return VaultJournalResult.Failure(translate(created.reason))
        }
        val intent = when (val existing = observe(context)) {
            is VaultJournalResult.Failure -> return existing
            is VaultJournalResult.Success -> existing.value.let { snapshot ->
                durableIntent(snapshot) ?: return publishIntent(context, snapshot)
            }
        }
        return advance(context, intent)
    }

    /**
     * Each pass re-observes, so a lost reply repeats an idempotent step rather than skipping one.
     * The bound is the number of remaining steps plus their retries; it exists so a layout that
     * stops progressing fails loudly instead of spinning.
     *
     * The steps never look at the intent's sources except to require them unchanged, so the same
     * walk serves genesis (no sources) and an explicit recovery replacement (every existing root
     * preserved); [VaultRecoveryCoordinator] is the only caller of the second.
     */
    suspend fun advance(context: Context, intent: VaultControlRecord.Replacement): VaultJournalResult<Unit> {
        val phases = VaultReplacementPhases(intent)
        repeat(MAX_STEPS) {
            val snapshot = when (val observed = observe(context)) {
                is VaultJournalResult.Failure -> return observed
                is VaultJournalResult.Success -> observed.value
            }
            val result = when (phases.inspect(snapshot)) {
                VaultReplacementPhase.CompletionPublished -> return VaultJournalResult.Success(Unit)
                VaultReplacementPhase.SelectionPublished -> publishPhase(context, snapshot, intent, VaultPhaseKind.Completion)
                VaultReplacementPhase.IntentPublished -> prepareOrSelect(context, snapshot, intent)
                null -> finishPublication(context, snapshot, intent)
                    ?: return VaultJournalResult.Failure(VaultJournalFailure.RecoveryRequired)
            }
            if (result is VaultJournalResult.Failure) return result
        }
        return VaultJournalResult.Failure(VaultJournalFailure.RecoveryRequired)
    }

    /**
     * True only for the shape a process death leaves between the intent's rename and the removal
     * of its now-empty stage: replacement.bin is exactly [intent] and the one stage is an empty
     * replacement.pending. Phase inspection cannot recognise that shape, so without this a death
     * in that window would refuse every later resume (baseline 528).
     */
    fun publicationStageLeft(snapshot: VaultLayoutSnapshot, intent: VaultControlRecord.Replacement): Boolean {
        val stage = snapshot.controls[VaultControlSlot.ReplacementPending] ?: return false
        val final = snapshot.controls[VaultControlSlot.Replacement]?.file ?: return false
        return stage.file == null && final.copyBytes().contentEquals(VaultControlCodec.encode(intent)) &&
            VaultControlSlot.SelectedPending !in snapshot.controls && VaultControlSlot.CompletedPending !in snapshot.controls
    }

    /**
     * Finishes the interrupted publication of [intent] itself. The full record is durable in
     * replacement.bin — never a prefix — so the publisher sees its own completed effect and only
     * removes the empty stage; the exact publication rules still decide, and null refuses.
     */
    private suspend fun finishPublication(
        context: Context, snapshot: VaultLayoutSnapshot, intent: VaultControlRecord.Replacement,
    ): VaultJournalResult<*>? {
        if (!publicationStageLeft(snapshot, intent)) return null
        val request = VaultIntentPublication.create(snapshot, intent) ?: return null
        return VaultJournal.publishReplacementIntent(context, request)
    }

    /**
     * IntentPublished spans three durable situations: no candidate directory, an allocated but
     * unprepared one, and a fully anchored one awaiting selection. The observed anchor decides,
     * never a remembered step.
     */
    private suspend fun prepareOrSelect(
        context: Context, snapshot: VaultLayoutSnapshot, intent: VaultControlRecord.Replacement,
    ): VaultJournalResult<*> {
        val candidate = snapshot.roots.singleOrNull { it.identity.root == intent.candidate.root }
        if (candidate?.identity == intent.candidate) {
            return publishPhase(context, snapshot, intent, VaultPhaseKind.Selection)
        }
        // Preparation is attempted before allocation, and the order is load-bearing. An allocated
        // but unprepared candidate still has a null vault identity, which is exactly the state
        // allocation accepts, so trying allocation first re-allocates forever and never advances.
        VaultCandidatePreparation.create(snapshot, intent)?.let { request ->
            return VaultJournal.prepareReplacementCandidate(context, request)
        }
        val allocation = VaultCandidateAllocation.create(snapshot, intent)
            ?: return VaultJournalResult.Failure(VaultJournalFailure.RecoveryRequired)
        return VaultJournal.allocateReplacementCandidate(context, allocation)
    }

    private suspend fun publishPhase(
        context: Context, snapshot: VaultLayoutSnapshot,
        intent: VaultControlRecord.Replacement, kind: VaultPhaseKind,
    ): VaultJournalResult<*> {
        val request = VaultPhasePublication.create(snapshot, intent, kind)
            ?: return VaultJournalResult.Failure(VaultJournalFailure.RecoveryRequired)
        return VaultJournal.publishReplacementPhase(context, request)
    }

    /**
     * The first durable act. A fresh operation identity is minted once and then only ever read back.
     *
     * Genesis passes no [preserve] and refuses any existing root. An explicit recovery preserves
     * every observed root as a source — the damaged or unowned generation is retained, never
     * rebuilt — bounded by the retained-root ceiling, which refuses rather than dropping the oldest.
     */
    suspend fun publishIntent(
        context: Context, snapshot: VaultLayoutSnapshot, preserve: Boolean = false,
    ): VaultJournalResult<Unit> {
        val parent = snapshot.parent ?: return VaultJournalResult.Failure(VaultJournalFailure.RecoveryRequired)
        val container = snapshot.container ?: return VaultJournalResult.Failure(VaultJournalFailure.RecoveryRequired)
        if (!preserve && snapshot.roots.isNotEmpty()) return VaultJournalResult.Failure(VaultJournalFailure.RecoveryRequired)
        if (snapshot.roots.size > VaultControlRecord.MAX_PRESERVED) {
            return VaultJournalResult.Failure(VaultJournalFailure.BudgetExceeded)
        }
        // The record constructor enforces canonical, distinct roots. An observation it rejects is
        // an inconsistent layout to refuse, never one to normalize into a request.
        val intent = try {
            VaultControlRecord.Replacement(
                UUID.randomUUID(),
                VaultRootIdentity(UUID.randomUUID(), UUID.randomUUID()),
                VaultNamespaceObservation(snapshot.base, parent, container),
                VaultControlObservation(snapshot.controls[VaultControlSlot.Selected]?.file?.digest),
                VaultControlObservation(snapshot.controls[VaultControlSlot.Completed]?.file?.digest),
                snapshot.roots,
            )
        } catch (_: IllegalArgumentException) {
            return VaultJournalResult.Failure(VaultJournalFailure.RecoveryRequired)
        }
        val request = VaultIntentPublication.create(snapshot, intent)
            ?: return VaultJournalResult.Failure(VaultJournalFailure.RecoveryRequired)
        return when (val published = VaultJournal.publishReplacementIntent(context, request)) {
            is VaultJournalResult.Failure -> published
            is VaultJournalResult.Success -> advance(context, intent)
        }
    }

    fun durableIntent(snapshot: VaultLayoutSnapshot): VaultControlRecord.Replacement? =
        snapshot.controls[VaultControlSlot.Replacement]?.file?.record() as? VaultControlRecord.Replacement

    private suspend fun observe(context: Context): VaultJournalResult<VaultLayoutSnapshot> =
        VaultJournal.inspectRecoveryLayout(context)

    /** A refused container is a recovery entry, never a reason to fall back to v1. */
    private fun translate(reason: VaultFileFailure): VaultJournalFailure = when (reason) {
        VaultFileFailure.Busy -> VaultJournalFailure.Busy
        VaultFileFailure.TemporarilyUnavailable -> VaultJournalFailure.TemporarilyUnavailable
        VaultFileFailure.OutcomeUnknown -> VaultJournalFailure.OutcomeUnknown
        else -> VaultJournalFailure.RecoveryRequired
    }

    private const val MAX_STEPS = 12
}
