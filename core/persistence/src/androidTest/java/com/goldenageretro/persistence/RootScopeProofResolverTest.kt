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
class RootScopeProofResolverTest {
    private val first = ScanPublicationReceipt("a", UUID.fromString("00000000-0000-0000-0000-000000000001"), 3, 1)
    private val second = ScanPublicationReceipt("b", UUID.fromString("00000000-0000-0000-0000-000000000002"), 4, 1)
    private val candidate = RootScopeProofCandidate(first, row(first), second, row(second))
    private val current = RootScopeCurrentProof(RootScopeProof("a", "b", RootScopeRelation.Disjoint, RootScopeProofKind.ProviderValidated, 1), 3, 4)

    @Test fun currentProofReturnsWithoutAdmission() = kotlinx.coroutines.runBlocking {
        var calls = 0
        val result = RootScopeProofResolver { _, _ -> calls++; RootScopeProofAdmissionResult.Busy }.resolve(candidate, current, emptySet())
        assertEquals(RootScopeProofResolution.Reused(current), result); assertEquals(0, calls)
    }

    @Test fun missingOrStaleProofAdmitsOnce() = kotlinx.coroutines.runBlocking {
        val calls = mutableListOf<Pair<String, String>>()
        val resolver = RootScopeProofResolver { a, b -> calls += a to b; RootScopeProofAdmissionResult.RootsIneligible }
        assertEquals(RootScopeProofResolution.Admitted(RootScopeProofAdmissionResult.RootsIneligible), resolver.resolve(candidate, null, emptySet()))
        assertEquals(listOf("a" to "b"), calls)
    }

    @Test fun invalidDuplicateAndCapacityNeverAdmit() = kotlinx.coroutines.runBlocking {
        var calls = 0
        val resolver = RootScopeProofResolver { _, _ -> calls++; RootScopeProofAdmissionResult.Busy }
        assertEquals(RootScopeProofResolution.Refused(RootScopeProofConsumerResult.DuplicatePair), resolver.resolve(candidate, current, setOf("a" to "b")))
        assertEquals(0, calls)
    }

    private fun row(receipt: ScanPublicationReceipt) = ScanObservationRow(receipt.generationId.toString(), "shared", null, null, null, null, null, null)
}
