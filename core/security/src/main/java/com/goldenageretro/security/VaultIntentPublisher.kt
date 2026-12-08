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

/** Initial intent durability with read-only capacity admission; no candidate/key creation or selection. */
internal object VaultIntentPublisher {
    suspend fun publish(context: Context, request: VaultIntentPublication): VaultJournalResult<Unit> {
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

    private class Attempt(val context: Context, val request: VaultIntentPublication) {
        var attempted = false
        fun failure(reason: VaultJournalFailure) = VaultJournalResult.Failure(
            if (attempted) VaultJournalFailure.OutcomeUnknown else reason)

        suspend fun observe(): VaultLayoutSnapshot = when (val result = VaultLayoutInspection.inspect(context)) {
            is VaultFileResult.Success -> result.value
            is VaultFileResult.Failure -> throw VaultObservationFailure(result.reason)
        }

        suspend fun run() {
            val initial = observe()
            val state = request.state(initial)
            demand(state != VaultCaptureState.Conflict, VaultFileFailure.Conflict)
            if (state == VaultCaptureState.Ready) {
                VaultReplacementAdmission.requireCapacity(context, initial)
                demand(request.state(observe()) == state, VaultFileFailure.Conflict)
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
                        withStage(container, initial, state, ::pinned)
                    }
                }
            }
        }

        private suspend fun withStage(
            container: VaultReadDirectory, initial: VaultLayoutSnapshot, state: VaultCaptureState, pinned: () -> Unit,
        ) {
            val observed = initial.controls[VaultControlSlot.ReplacementPending]
            val stage = if (observed != null) container.child("replacement.pending")
                else if (state == VaultCaptureState.Ready) {
                    attempted = true
                    container.reserveChild("replacement.pending")
                } else null
            stage.use {
                if (observed != null) demand(stage?.identity == observed.stage, VaultFileFailure.Conflict)
                val file = if (state == VaultCaptureState.Ready) {
                    write(container, checkNotNull(stage), initial, pinned)
                } else checkNotNull(initial.controls.getValue(VaultControlSlot.Replacement).file) {
                    "Replacement control file missing for already-published intent"
                }
                finish(container, stage, file, pinned)
            }
        }

        private suspend fun write(
            container: VaultReadDirectory, stage: VaultReadDirectory, initial: VaultLayoutSnapshot, pinned: () -> Unit,
        ): VaultControlFileObservation {
            val observed = initial.controls[VaultControlSlot.ReplacementPending]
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
            val staged = observe()
            demand(request.staged(staged, stage.identity, file), VaultFileFailure.Conflict)
            VaultReplacementAdmission.requireCapacity(context, staged)
            demand(request.staged(observe(), stage.identity, file), VaultFileFailure.Conflict)
            pinned(); stage.revalidateIdentity()
            stage.publishControl(container, initial.controls[VaultControlSlot.Replacement]?.file,
                currentCoroutineContext())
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
            container.synchronizeFile("replacement.bin",
                checkNotNull(current.controls.getValue(VaultControlSlot.Replacement).file) {
                    "Replacement control file missing before final sync"
                })
            VaultPublicationProbe.reached(VaultPublicationStep.FinalSynced)
            container.synchronize()
            VaultPublicationProbe.reached(VaultPublicationStep.ContainerSynced)
            if (stage != null) {
                VaultPublicationProbe.reached(VaultPublicationStep.BeforeStageRemoval)
                demand(request.published(observe(), stage.identity, file), VaultFileFailure.Conflict)
                pinned(); stage.revalidateIdentity()
                container.removeEmptyControl("replacement.pending", stage.identity, currentCoroutineContext())
                VaultPublicationProbe.reached(VaultPublicationStep.StageRemoved)
                container.synchronize()
                VaultPublicationProbe.reached(VaultPublicationStep.CleanupSynced)
            }
            val final = observe()
            demand(request.published(final, null, file) && VaultControlSlot.ReplacementPending !in final.controls,
                VaultFileFailure.Conflict)
            pinned()
            VaultPublicationProbe.reached(VaultPublicationStep.Verified)
        }
    }
}

/** Real intent-publication transitions; a prefix or an unsynchronized name is not durable success. */
internal enum class VaultPublicationStep {
    DirectoryCreated, DirectorySynced, FileCreated, PrefixVerified, FirstAppendWritten, RecordComplete,
    BeforeFileSync, FileSynced, StageSynced, BeforePublish, Published, FinalSynced, ContainerSynced,
    BeforeStageRemoval, StageRemoved, CleanupSynced, Verified,
}
