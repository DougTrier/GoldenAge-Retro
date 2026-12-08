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

/** Exact inert preservation only. Caller must hold the actual opening owner across the whole attempt. */
internal object VaultControlArchives {
    suspend fun preserve(context: Context, request: VaultControlCapture): VaultJournalResult<Unit> {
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

    private class Attempt(val context: Context, var request: VaultControlCapture) {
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
            VaultReadDirectory.openAndroidBase(context).use { base ->
                base.child("credential-vault").use { parent ->
                    parent.child("v2").use { container ->
                        fun pinned() {
                            demand(base.identity == initial.base && parent.identity == initial.parent &&
                                container.identity == initial.container, VaultFileFailure.Conflict)
                            base.revalidateIdentity(); parent.revalidateIdentity(); container.revalidateIdentity()
                        }
                        pinned()
                        if (state == VaultCaptureState.Ready) {
                            if (request.source.directory) moveDirectory(container, initial, ::pinned)
                            else moveFile(container, initial, ::pinned)
                        }
                        finish(container, ::pinned)
                    }
                }
            }
        }

        private suspend fun ready(pinned: () -> Unit): VaultLayoutSnapshot {
            val current = observe()
            demand(request.state(current) == VaultCaptureState.Ready, VaultFileFailure.Conflict)
            pinned()
            return current
        }

        private suspend fun moveDirectory(
            container: VaultReadDirectory, current: VaultLayoutSnapshot, pinned: () -> Unit,
        ) {
            val source = current.controls.getValue(request.source)
            container.child(request.source.fileName).use { stage ->
                demand(stage.identity == source.stage, VaultFileFailure.Conflict)
                attempted = true
                VaultArchiveProbe.reached(VaultArchiveStep.BeforeSourceSync)
                source.file?.let { stage.synchronizeFile("record.bin", it) }
                stage.synchronize()
                VaultArchiveProbe.reached(VaultArchiveStep.SourceSynced)
                VaultArchiveProbe.reached(VaultArchiveStep.BeforeRename)
                ready(pinned); stage.revalidateIdentity()
                container.moveChild(request.source.fileName, container, request.archive.fileName)
                VaultArchiveProbe.reached(VaultArchiveStep.Renamed)
            }
        }

        private suspend fun moveFile(
            container: VaultReadDirectory, current: VaultLayoutSnapshot, pinned: () -> Unit,
        ) {
            val existing = current.controls[request.archive]
            val target = if (existing == null) {
                attempted = true
                container.reserveChild(request.archive.fileName)
            } else container.child(request.archive.fileName)
            target.use { archive ->
                if (existing == null) {
                    VaultArchiveProbe.reached(VaultArchiveStep.ReservationCreated)
                    archive.synchronize()
                    VaultArchiveProbe.reached(VaultArchiveStep.ReservationSynced)
                    container.synchronize()
                    VaultArchiveProbe.reached(VaultArchiveStep.ReservationParentSynced)
                    request = request.withOwnedReservation(observe(), archive.identity)
                        ?: throw VaultObservationFailure(VaultFileFailure.Conflict)
                } else demand(archive.identity == existing.stage, VaultFileFailure.Conflict)
                val source = checkNotNull(current.controls.getValue(request.source).file) {
                    "Archive source control file missing"
                }
                attempted = true
                VaultArchiveProbe.reached(VaultArchiveStep.BeforeSourceSync)
                container.synchronizeFile(request.source.fileName, source)
                VaultArchiveProbe.reached(VaultArchiveStep.SourceSynced)
                VaultArchiveProbe.reached(VaultArchiveStep.BeforeRename)
                ready(pinned); archive.revalidateIdentity()
                container.moveChild(request.source.fileName, archive, "record.bin")
                VaultArchiveProbe.reached(VaultArchiveStep.Renamed)
            }
        }

        private suspend fun finish(container: VaultReadDirectory, pinned: () -> Unit) {
            val current = observe()
            demand(request.state(current) == VaultCaptureState.Complete, VaultFileFailure.Conflict)
            pinned()
            val target = current.controls.getValue(request.archive)
            container.child(request.archive.fileName).use { archive ->
                demand(archive.identity == target.stage, VaultFileFailure.Conflict)
                attempted = true
                VaultArchiveProbe.reached(VaultArchiveStep.BeforeArchiveSync)
                target.file?.let { archive.synchronizeFile("record.bin", it) }
                archive.synchronize()
                VaultArchiveProbe.reached(VaultArchiveStep.ArchiveSynced)
                VaultArchiveProbe.reached(VaultArchiveStep.BeforeContainerSync)
                container.synchronize()
                VaultArchiveProbe.reached(VaultArchiveStep.ContainerSynced)
                demand(request.state(observe()) == VaultCaptureState.Complete, VaultFileFailure.Conflict)
                pinned(); archive.revalidateIdentity()
                VaultArchiveProbe.reached(VaultArchiveStep.Verified)
            }
        }
    }
}

/** Debug fault/death boundaries name completed effects or the actual upcoming syscall group. */
internal enum class VaultArchiveStep {
    ReservationCreated, ReservationSynced, ReservationParentSynced,
    BeforeSourceSync, SourceSynced, BeforeRename, Renamed,
    BeforeArchiveSync, ArchiveSynced, BeforeContainerSync, ContainerSynced, Verified,
}
