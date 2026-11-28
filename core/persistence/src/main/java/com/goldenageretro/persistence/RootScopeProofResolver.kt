/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

internal sealed interface RootScopeProofResolution {
    data class Reused(val proof: RootScopeCurrentProof) : RootScopeProofResolution
    data class Admitted(val result: RootScopeProofAdmissionResult) : RootScopeProofResolution
    data class Refused(val result: RootScopeProofConsumerResult) : RootScopeProofResolution
}

/** One-shot composition only; the supplied admission function owns the foreground/provider boundary. */
internal class RootScopeProofResolver(
    private val admit: suspend (String, String) -> RootScopeProofAdmissionResult,
) {
    suspend fun resolve(candidate: RootScopeProofCandidate, current: RootScopeCurrentProof?, seenPairs: Set<Pair<String, String>>): RootScopeProofResolution {
        return when (val consumed = RootScopeProofConsumer.consume(candidate, current, seenPairs)) {
            is RootScopeProofConsumerResult.Reusable -> RootScopeProofResolution.Reused(consumed.proof)
            RootScopeProofConsumerResult.ProofMissing, RootScopeProofConsumerResult.ProofStaleOrUnknown ->
                RootScopeProofResolution.Admitted(admit(candidate.firstReceipt.rootId, candidate.secondReceipt.rootId))
            else -> RootScopeProofResolution.Refused(consumed)
        }
    }
}
