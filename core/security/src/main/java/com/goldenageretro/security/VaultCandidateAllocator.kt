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

/** Empty directory allocation under journal opening ownership; no journal/key creation or selection. */
internal object VaultCandidateAllocator {
    suspend fun allocate(context: Context, request: VaultCandidateAllocation): VaultJournalResult<VaultLayoutSnapshot> {
        val attempt = Attempt(context, request)
        return try {
            VaultJournalResult.Success(attempt.run())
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

    private class Attempt(val context: Context, val request: VaultCandidateAllocation) {
        var attempted = false
        fun failure(reason: VaultJournalFailure) = VaultJournalResult.Failure(
            if (attempted) VaultJournalFailure.OutcomeUnknown else reason)

        private suspend fun observe(): VaultLayoutSnapshot =
            when (val result = VaultLayoutInspection.inspect(context)) {
                is VaultFileResult.Success -> result.value
                is VaultFileResult.Failure -> throw VaultObservationFailure(result.reason)
            }

        suspend fun run(): VaultLayoutSnapshot {
            val initial = observe()
            demand(request.matches(initial), VaultFileFailure.Conflict)
            return VaultReadDirectory.openAndroidBase(context).use { base ->
                base.child("credential-vault").use { parent -> parent.child("v2").use { container ->
                    fun pinned() {
                        demand(base.identity == initial.base && parent.identity == initial.parent &&
                            container.identity == initial.container, VaultFileFailure.Conflict)
                        base.revalidateIdentity(); parent.revalidateIdentity(); container.revalidateIdentity()
                    }
                    pinned()
                    val existing = request.candidateBefore?.let { container.child(request.root.toString()) }
                    existing.use {
                        if (existing != null) {
                            val expected = checkNotNull(request.candidateBefore)
                            demand(existing.identity == VaultDirectoryIdentity(expected.device, expected.inode),
                                VaultFileFailure.Conflict)
                            demand(emptyManifest(existing) == expected.manifest, VaultFileFailure.Conflict)
                        }
                        attempted = true
                        container.synchronizeFile("replacement.bin",
                            checkNotNull(initial.controls.getValue(VaultControlSlot.Replacement).file) {
                                "Replacement control file missing before intent sync"
                            })
                        container.synchronize()
                        VaultAllocationProbe.reached(VaultAllocationStep.IntentSynced)
                        demand(request.matches(observe()), VaultFileFailure.Conflict)
                        pinned()
                        if (existing != null) finish(container, existing, ::pinned)
                        else container.reserveChild(request.root.toString()).use { root ->
                            VaultAllocationProbe.reached(VaultAllocationStep.DirectoryCreated)
                            finish(container, root, ::pinned)
                        }
                    }
                } }
            }
        }

        private suspend fun emptyManifest(root: VaultReadDirectory): VaultControlDigest {
            val coroutine = currentCoroutineContext()
            demand(root.entries(1, coroutine).isEmpty(), VaultFileFailure.Conflict)
            return VaultSourceInspection.scan(root, coroutine).manifest
        }

        private suspend fun finish(
            container: VaultReadDirectory, root: VaultReadDirectory, pinned: () -> Unit,
        ): VaultLayoutSnapshot {
            val manifest = emptyManifest(root)
            VaultAllocationProbe.reached(VaultAllocationStep.BeforeCandidateSync)
            demand(request.allocated(observe(), root.identity, manifest), VaultFileFailure.Conflict)
            pinned(); root.revalidate()
            root.synchronize()
            VaultAllocationProbe.reached(VaultAllocationStep.CandidateSynced)
            container.synchronize()
            VaultAllocationProbe.reached(VaultAllocationStep.ContainerSynced)
            val final = observe()
            demand(request.allocated(final, root.identity, manifest), VaultFileFailure.Conflict)
            pinned(); root.revalidate()
            VaultAllocationProbe.reached(VaultAllocationStep.Verified)
            return final
        }
    }
}

/** Durability cuts of the empty allocation only, never evidence that a vault is ready. */
internal enum class VaultAllocationStep {
    IntentSynced, DirectoryCreated, BeforeCandidateSync, CandidateSynced, ContainerSynced, Verified,
}
