/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal interface LibraryPreparationWork {
    suspend fun run(action: ScanActionSnapshot): LibraryScanStatus
    fun close()
}

/** One explicit foreground traversal. The caller retains the shared gate until run returns. */
internal class LibraryPreparationCoordinator private constructor(
    private val progress: LibraryPreparationProgress,
    private val newDiscovery: suspend () -> SourceObservationDiscovery,
    private val verifier: RootScopeProofVerifier,
) : LibraryPreparationWork {
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val job = AtomicReference<Job?>(null)
    private val discovery = AtomicReference<SourceObservationDiscovery?>(null)

    override fun close() {
        closed.set(true)
        job.get()?.cancel()
        discovery.get()?.close()
        progress.close()
    }

    override suspend fun run(action: ScanActionSnapshot): LibraryScanStatus {
        if (closed.get()) return LibraryScanStatus.Stopped
        if (!started.compareAndSet(false, true)) return LibraryScanStatus.Busy
        val lifetime = Job(currentCoroutineContext()[Job])
        job.set(lifetime)
        if (closed.get()) lifetime.cancel()
        return try { withContext(lifetime) { process(action) } }
        catch (_: CancellationException) { LibraryScanStatus.Stopped }
        finally {
            close()
            lifetime.cancel()
            job.compareAndSet(lifetime, null)
        }
    }

    private suspend fun process(action: ScanActionSnapshot): LibraryScanStatus {
        if (action.phase !in setOf("ready","partial")) return LibraryScanStatus.NotStarted
        val caller = currentCoroutineContext()
        val initial = progress.begin(action.actionId)
        var state = (initial as? LibraryPreparationResult.Found)?.state ?: return refused(initial)
        while (true) {
            caller.ensureActive()
            if (state.actionId != action.actionId.toString() || state.actionRevision != action.revision ||
                state.registryRevision != action.registryRevision) return LibraryScanStatus.StoreChanged
            if (state.phase == "complete") return LibraryScanStatus.PreparationFinished
            ScanPacing.pace()
            val advanced = ScanTrace.time("prep.advance") { progress.advance(action.actionId, UUID.fromString(state.attemptId), state.preparationRevision) }
            val result = if (advanced is LibraryPreparationResult.NeedsOwnership) ScanTrace.time("prep.item") { prepare(action, advanced) } else advanced
            caller.ensureActive()
            val next = when (result) {
                is LibraryPreparationResult.Found -> result.state
                is LibraryPreparationResult.ProofChecked -> result.state
                else -> return refused(result)
            }
            // No operation may reset the traversal or spin on an unchanged cached work response.
            if (next.actionId != state.actionId || next.attemptId != state.attemptId ||
                next.preparationRevision <= state.preparationRevision) return LibraryScanStatus.Failed
            state = next
        }
    }

    private suspend fun prepare(action: ScanActionSnapshot, request: LibraryPreparationResult.NeedsOwnership): LibraryPreparationResult {
        val state = request.state
        val attempt = UUID.fromString(state.attemptId)
        val decision = withDiscovery(action, request.receipt, request.observation.metadata.documentId, allowLimit = true) { source ->
            when (val result = ScanTrace.time("prep.resolve") { progress.resolve(action.actionId, attempt, state.preparationRevision, source) }) {
                is LibraryPreparationResult.NeedsProof -> progress.prove(action.actionId, attempt, state.preparationRevision,
                    source, result.firstRootId, result.secondRootId, verifier)
                else -> result
            }
        }
        if (decision !is LibraryPreparationResult.NeedsBinding) return decision
        // Receipt guidance is not ownership authority. Bind through a fresh selected-owner discovery.
        return withDiscovery(action, decision.receipt, decision.documentId, allowLimit = false) { source ->
            ScanTrace.time("prep.bind") { progress.bind(action.actionId, attempt, state.preparationRevision, source) }
        }
    }

    private suspend fun withDiscovery(action: ScanActionSnapshot, receipt: ScanPublicationReceipt, documentId: String,
        allowLimit: Boolean, consume: suspend (SourceObservationDiscovery) -> LibraryPreparationResult): LibraryPreparationResult {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val source = ScanTrace.time("prep.newDiscovery") { newDiscovery() }
        discovery.set(source)
        return try {
            if (closed.get()) source.close()
            caller.ensureActive()
            var result = ScanTrace.time("prep.discovery") { source.begin(action, receipt, documentId) }
            while (result is ActionDocumentDiscoveryResult.More) {
                caller.ensureActive()
                result = ScanTrace.time("prep.discovery") { source.next(result.token) }
            }
            caller.ensureActive()
            if (result is ActionDocumentDiscoveryResult.Found ||
                (allowLimit && result in setOf(ActionDocumentDiscoveryResult.CapacityRefused,ActionDocumentDiscoveryResult.IncompleteScope) &&
                    source.retainsPreparationEvidence())) consume(source)
            else LibraryPreparationResult.PreparationSourceRefused(result)
        } finally { discovery.compareAndSet(source, null); source.close() }
    }

    private fun refused(result: LibraryPreparationResult): LibraryScanStatus = when (result) {
        LibraryPreparationResult.StoreChanged, LibraryPreparationResult.Changed -> LibraryScanStatus.StoreChanged
        LibraryPreparationResult.Busy -> LibraryScanStatus.Busy
        LibraryPreparationResult.Cancelled, LibraryPreparationResult.Closed -> LibraryScanStatus.Stopped
        is LibraryPreparationResult.VerificationInterrupted -> LibraryScanStatus.RecoveryAvailable
        is LibraryPreparationResult.PreparationSourceRefused -> when (result.reason) {
            ActionDocumentDiscoveryResult.StoreChanged, ActionDocumentDiscoveryResult.RegistryChanged,
            ActionDocumentDiscoveryResult.Changed -> LibraryScanStatus.StoreChanged
            ActionDocumentDiscoveryResult.Cancelled, ActionDocumentDiscoveryResult.Closed -> LibraryScanStatus.Stopped
            ActionDocumentDiscoveryResult.Busy -> LibraryScanStatus.Busy
            else -> LibraryScanStatus.Failed
        }
        else -> LibraryScanStatus.Failed
    }

    companion object {
        suspend fun forStore(store: DurableStore, verifier: RootScopeProofVerifier) =
            LibraryPreparationCoordinator(LibraryPreparationProgress.forScan(store), { SourceObservationDiscovery.forStore(store) }, verifier)

        internal fun forTesting(progress: LibraryPreparationProgress, newDiscovery: suspend () -> SourceObservationDiscovery,
            verifier: RootScopeProofVerifier) = LibraryPreparationCoordinator(progress, newDiscovery, verifier)
    }
}
