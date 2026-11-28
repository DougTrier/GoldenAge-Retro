/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.OperationCanceledException
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RootScopeVerifierTest {
    private fun root(id: String, profile: String? = "personal", authority: String? = "fixture") = RootScopeDescriptor(profile, authority, id)

    @Test fun eligibleRootsUseAtMostTwoCallsInDeclaredOrder() {
        val calls = mutableListOf<String>()
        val result = RootScopeVerifier(RootScopeContainmentCalls { parent, child -> calls += "${parent.lastPathSegment}:${child.lastPathSegment}"; parent.lastPathSegment == "a" && child.lastPathSegment == "b" }).verify(root("a"), root("b"))
        assertEquals(RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated, result)
        assertEquals(listOf("a:b", "b:a"), calls)
    }

    @Test fun crossNamespaceAndFailuresAreFiniteUnknownOrDisjointWithoutExtraCalls() {
        var calls = 0
        assertEquals(RootScopeRelation.Disjoint to RootScopeProofKind.CrossNamespace, RootScopeVerifier { _, _ -> calls++; false }.verify(root("a"), root("b", authority = "other")))
        assertEquals(0, calls)
        assertEquals(RootScopeRelation.Unknown to RootScopeProofKind.TimedOut, RootScopeVerifier { _, _ -> throw OperationCanceledException() }.verify(root("a"), root("b")))
        assertEquals(RootScopeRelation.Unknown to RootScopeProofKind.Unsupported, RootScopeVerifier { _, _ -> throw UnsupportedOperationException() }.verify(root("a"), root("b")))
    }
}
