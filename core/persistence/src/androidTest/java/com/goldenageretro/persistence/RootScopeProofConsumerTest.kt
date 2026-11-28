/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RootScopeProofConsumerTest {
    private val first = ScanPublicationReceipt("a", UUID.fromString("00000000-0000-0000-0000-000000000001"), 3, 1)
    private val second = ScanPublicationReceipt("b", UUID.fromString("00000000-0000-0000-0000-000000000002"), 4, 1)
    private fun candidate(document: String = "shared") = RootScopeProofCandidate(first, row(first, document), second, row(second, document))
    private fun proof(relation: RootScopeRelation = RootScopeRelation.FirstContainsSecond) = RootScopeCurrentProof(RootScopeProof("a", "b", relation, RootScopeProofKind.ProviderValidated, 1), 3, 4)

    @Test fun sameDocumentCandidateReusesOnlyExactCurrentCanonicalProof() {
        assertEquals(RootScopeProofConsumerResult.Reusable(proof()), RootScopeProofConsumer.consume(candidate(), proof(), emptySet()))
        assertEquals(RootScopeProofConsumerResult.DuplicatePair, RootScopeProofConsumer.consume(candidate(), proof(), setOf("a" to "b")))
        assertEquals(RootScopeProofConsumerResult.ProofStaleOrUnknown,
            RootScopeProofConsumer.consume(candidate(), RootScopeCurrentProof(proof().proof, 3, 5), emptySet()))
    }

    @Test fun invalidOrUnknownCandidateNeverBecomesReusable() {
        val foreign = RootScopeProofCandidate(first, ScanObservationRow("foreign", "shared", null, null, null, null, null, null), second, row(second, "shared"))
        assertEquals(RootScopeProofConsumerResult.InvalidCandidate, RootScopeProofConsumer.consume(foreign, proof(), emptySet()))
        assertEquals(RootScopeProofConsumerResult.ProofStaleOrUnknown, RootScopeProofConsumer.consume(candidate(), proof(RootScopeRelation.Unknown), emptySet()))
        assertEquals(RootScopeProofConsumerResult.ProofMissing, RootScopeProofConsumer.consume(candidate(), null, emptySet()))
    }

    @Test fun pairCapacityRefusesBeforeAnyConsumerAction() {
        val pairs = (0 until RootScopeProofConsumer.MAX_PAIRS).map { "old-$it" to "prior-$it" }.toSet()
        assertEquals(RootScopeProofConsumerResult.CapacityRefused, RootScopeProofConsumer.consume(candidate(), proof(), pairs))
    }

    private fun row(receipt: ScanPublicationReceipt, document: String) = ScanObservationRow(receipt.generationId.toString(), document, null, null, null, null, null, null)
}
