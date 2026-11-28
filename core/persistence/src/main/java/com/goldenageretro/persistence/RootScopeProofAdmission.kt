/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex

/** A finite verifier operation; callers supply it so provider work stays outside the store writer. */
internal fun interface RootScopeProofVerifier {
    suspend fun verify(first: RootScopeDescriptor, second: RootScopeDescriptor): Pair<RootScopeRelation, RootScopeProofKind>
    suspend fun verifyObserved(observed: Pair<RootScopeObservation, RootScopeObservation>): Pair<RootScopeRelation, RootScopeProofKind> =
        verify(observed.first.descriptor, observed.second.descriptor)
}

internal sealed interface RootScopeProofAdmissionResult {
    data object Busy : RootScopeProofAdmissionResult
    data object RootsIneligible : RootScopeProofAdmissionResult
    data object Cancelled : RootScopeProofAdmissionResult
    data class VerifierRefused(
        val observations: Pair<RootScopeObservation, RootScopeObservation>,
        val proofKind: RootScopeProofKind,
    ) : RootScopeProofAdmissionResult
    data class Finished(
        val observations: Pair<RootScopeObservation, RootScopeObservation>,
        val relation: RootScopeRelation,
        val proofKind: RootScopeProofKind,
        val storeResult: RootScopeRelationResult,
    ) : RootScopeProofAdmissionResult
}

/** One foreground caller admission at a time; it owns neither a provider nor retained work. */
internal class RootScopeProofAdmission(
    private val relations: RootScopeRelations,
    private val verifier: RootScopeProofVerifier,
) {
    private val admission = Mutex()

    suspend fun admit(firstRootId: String, secondRootId: String): RootScopeProofAdmissionResult {
        if (!admission.tryLock()) return RootScopeProofAdmissionResult.Busy
        try {
            currentCoroutineContext().ensureActive()
            val observed = relations.observe(firstRootId, secondRootId) ?: return RootScopeProofAdmissionResult.RootsIneligible
            val expectedProofRevision = relations.proof(observed.first.rootId, observed.second.rootId)?.proofRevision
            currentCoroutineContext().ensureActive()
            val (relation, proofKind) = verifier.verifyObserved(observed)
            currentCoroutineContext().ensureActive()
            if (relation == RootScopeRelation.Unknown) {
                return RootScopeProofAdmissionResult.VerifierRefused(observed, proofKind)
            }
            val stored = relations.recordObserved(observed, relation, proofKind, expectedProofRevision)
            return RootScopeProofAdmissionResult.Finished(observed, relation, proofKind, stored)
        } catch (_: CancellationException) {
            return RootScopeProofAdmissionResult.Cancelled
        } finally {
            admission.unlock()
        }
    }
}
