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
import android.system.ErrnoException
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import kotlinx.coroutines.currentCoroutineContext
import com.goldenageretro.security.VaultResultAccess.cryptoValue

/** Exact canonical selection/completion writer; cached owners and consumers remain outside this helper. */
internal object VaultPhasePublisher {
    suspend fun publish(context: Context, request: VaultPhasePublication): VaultJournalResult<Unit> {
        val attempt = Attempt(context, request)
        return try {
            attempt.run()
            VaultJournalResult.Success(Unit)
        } catch (error: VaultObservationFailure) {
            val reason = when (error.reason) {
                VaultFileFailure.Conflict -> VaultJournalFailure.Conflict
                VaultFileFailure.BudgetExceeded -> VaultJournalFailure.BudgetExceeded
                VaultFileFailure.TemporarilyUnavailable -> VaultJournalFailure.TemporarilyUnavailable
                else -> VaultJournalFailure.RecoveryRequired
            }
            attempt.failure(reason)
        } catch (error: VaultJournalProblem) {
            attempt.failure(error.reason)
        } catch (_: ErrnoException) {
            attempt.failure(VaultJournalFailure.TemporarilyUnavailable)
        } catch (_: IOException) {
            attempt.failure(VaultJournalFailure.TemporarilyUnavailable)
        } catch (_: DirectoryIteratorException) {
            attempt.failure(VaultJournalFailure.TemporarilyUnavailable)
        } catch (_: SecurityException) {
            attempt.failure(VaultJournalFailure.TemporarilyUnavailable)
        }
    }

    private const val MAX_CANDIDATE_ENTRIES = 7

    private class Attempt(val context: Context, var request: VaultPhasePublication) {
        var attempted = false
        private var ready: VaultCandidateReadiness? = null
        fun failure(reason: VaultJournalFailure) = VaultJournalResult.Failure(
            if (attempted) VaultJournalFailure.OutcomeUnknown else reason)

        suspend fun observe(): VaultLayoutSnapshot = when (val result = VaultLayoutInspection.inspect(context)) {
            is VaultFileResult.Success -> result.value
            is VaultFileResult.Failure -> throw VaultObservationFailure(result.reason)
        }

        suspend fun run() {
            var initial = observe()
            var state = request.state(initial)
            demand(state != VaultCaptureState.Conflict, VaultFileFailure.Conflict)
            val historical = request.kind == VaultPhaseKind.Completion && state == VaultCaptureState.Complete
            if (!historical) {
                attempted = true // Read-only WAL inspection may create bounded sidecars before a lost reply.
                val inspected = when (val result = VaultCandidateInspection.inspect(context, request.intent, initial)) {
                    is VaultJournalResult.Success -> result.value
                    is VaultJournalResult.Failure -> VaultAdmission.reject(result.reason)
                }
                // Only this inspector's validated WAL/SHM mechanics may refresh the bound candidate manifest.
                request = VaultPhasePublication.create(inspected.layout, request.intent, request.kind)
                    ?: VaultAdmission.reject(VaultJournalFailure.Conflict)
                ready = inspected
                initial = inspected.layout
                state = request.state(initial)
                VaultPhaseProbe.reached(VaultPhaseStep.ReadinessVerified)
            }

            VaultReadDirectory.openAndroidBase(context).use { base ->
                base.child("credential-vault").use { parent ->
                    parent.child("v2").use { container ->
                        fun pinned() {
                            demand(base.identity == initial.base && parent.identity == initial.parent &&
                                container.identity == initial.container, VaultFileFailure.Conflict)
                            base.revalidateIdentity(); parent.revalidateIdentity(); container.revalidateIdentity()
                        }
                        pinned()
                        demand(request.state(observe()) == state, VaultFileFailure.Conflict)
                        if (ready != null) synchronizeCandidate(container, ::pinned)
                        pinned()
                        attempted = true
                        container.synchronizeFile("replacement.bin",
                            checkNotNull(initial.controls.getValue(VaultControlSlot.Replacement).file) {
                                "Replacement control file missing before phase sync"
                            })
                        container.synchronize()
                        VaultPhaseProbe.reached(VaultPhaseStep.IntentSynced)
                        demand(request.state(observe()) == state, VaultFileFailure.Conflict)
                        withStage(container, initial, state, ::pinned)
                    }
                }
            }
        }

        private fun checkKey() {
            ready?.let { cryptoValue(KeystoreRequestMac(context).inspect(it.key),
                VaultJournalFailure.EpochKeyUnavailable) }
        }

        private suspend fun synchronizeCandidate(container: VaultReadDirectory, pinned: () -> Unit) {
            val coroutine = currentCoroutineContext()
            val candidate = checkNotNull(ready).layout.roots.single { it.identity == request.intent.candidate }
            container.child(checkNotNull(candidate.identity.root).toString()).use { root ->
                demand(root.identity == VaultDirectoryIdentity(candidate.device, candidate.inode),
                    VaultFileFailure.Conflict)
                pinned(); root.revalidateIdentity()
                attempted = true
                for (name in root.entries(MAX_CANDIDATE_ENTRIES, coroutine).filter { it != "records" }) {
                    root.synchronizeCandidateFile(name,
                        root.file(name, VaultSourceInspection.MAX_JOURNAL_BYTES, coroutine))
                }
                root.child("records").use { records ->
                    demand(records.entries(1, coroutine).isEmpty(), VaultFileFailure.Conflict)
                    records.synchronize()
                }
                root.synchronize(); container.synchronize()
            }
            VaultPhaseProbe.reached(VaultPhaseStep.CandidateSynced)
            demand(request.state(observe()) != VaultCaptureState.Conflict, VaultFileFailure.Conflict)
            pinned(); checkKey()
        }

        private suspend fun withStage(
            container: VaultReadDirectory, initial: VaultLayoutSnapshot, state: VaultCaptureState, pinned: () -> Unit,
        ) {
            val observed = initial.controls[request.pending]
            val stage = if (observed != null) container.child(request.pending.fileName)
                else if (state == VaultCaptureState.Ready) {
                    attempted = true
                    container.reserveChild(request.pending.fileName)
                } else null
            stage.use {
                if (observed != null) demand(stage?.identity == observed.stage, VaultFileFailure.Conflict)
                val file = if (state == VaultCaptureState.Ready) {
                    write(container, checkNotNull(stage), initial, pinned)
                } else checkNotNull(initial.controls.getValue(request.target).file) {
                    "Target control file missing for published phase"
                }
                finish(container, stage, file, pinned)
            }
        }

        private suspend fun write(
            container: VaultReadDirectory, stage: VaultReadDirectory, initial: VaultLayoutSnapshot, pinned: () -> Unit,
        ): VaultControlFileObservation {
            val observed = initial.controls[request.pending]
            if (observed == null) {
                VaultPublicationProbe.reached(VaultPublicationStep.DirectoryCreated)
                stage.synchronize(); container.synchronize()
                VaultPublicationProbe.reached(VaultPublicationStep.DirectorySynced)
            }
            demand(request.canAppend(observe(), stage.identity), VaultFileFailure.Conflict)
            pinned(); stage.revalidateIdentity()
            attempted = true
            val file = stage.appendControl(request.copyBytes(), observed?.file)
            stage.synchronize()
            VaultPublicationProbe.reached(VaultPublicationStep.StageSynced)
            VaultPublicationProbe.reached(VaultPublicationStep.BeforePublish)
            demand(request.staged(observe(), stage.identity, file), VaultFileFailure.Conflict)
            pinned(); stage.revalidateIdentity()
            checkKey()
            stage.publishControl(container, initial.controls[request.target]?.file,
                currentCoroutineContext(), request.target)
            VaultPublicationProbe.reached(VaultPublicationStep.Published)
            return file
        }

        private suspend fun finish(
            container: VaultReadDirectory, stage: VaultReadDirectory?, file: VaultControlFileObservation,
            pinned: () -> Unit,
        ) {
            val current = observe()
            demand(request.published(current, stage?.identity, file), VaultFileFailure.Conflict)
            pinned(); stage?.revalidateIdentity()
            attempted = true
            container.synchronizeFile(request.target.fileName,
                checkNotNull(current.controls.getValue(request.target).file) {
                    "Target control file missing before final sync"
                })
            VaultPublicationProbe.reached(VaultPublicationStep.FinalSynced)
            container.synchronize()
            VaultPublicationProbe.reached(VaultPublicationStep.ContainerSynced)
            if (stage != null) {
                VaultPublicationProbe.reached(VaultPublicationStep.BeforeStageRemoval)
                demand(request.published(observe(), stage.identity, file), VaultFileFailure.Conflict)
                pinned(); stage.revalidateIdentity()
                container.removeEmptyControl(request.pending.fileName, stage.identity, currentCoroutineContext())
                VaultPublicationProbe.reached(VaultPublicationStep.StageRemoved)
                container.synchronize()
                VaultPublicationProbe.reached(VaultPublicationStep.CleanupSynced)
            }
            val final = observe()
            demand(request.published(final, null, file) && request.pending !in final.controls,
                VaultFileFailure.Conflict)
            pinned()
            VaultPublicationProbe.reached(VaultPublicationStep.Verified)
            demand(request.published(observe(), null, file), VaultFileFailure.Conflict)
            checkKey()
        }
    }
}

/** Candidate/intent durability boundaries before fixed final-control publication. */
internal enum class VaultPhaseStep { ReadinessVerified, CandidateSynced, IntentSynced }
