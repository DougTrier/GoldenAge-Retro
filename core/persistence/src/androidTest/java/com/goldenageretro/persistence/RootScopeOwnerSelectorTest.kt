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
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RootScopeOwnerSelectorTest {
    private fun proof(relation: RootScopeRelation, first: String = "a", second: String = "b") =
        RootScopeCurrentProof(RootScopeProof(first, second, relation, RootScopeProofKind.ProviderValidated, 1), 1, 1)

    @Test fun directedContainmentSelectsTheMoreSpecificRoot() {
        assertEquals("b", RootScopeOwnerSelector.owner(proof(RootScopeRelation.FirstContainsSecond)))
        assertEquals("a", RootScopeOwnerSelector.owner(proof(RootScopeRelation.SecondContainsFirst)))
    }

    @Test fun equalScopeUsesStableRootIdAndRefusalsChooseNobody() {
        assertEquals("a", RootScopeOwnerSelector.owner(proof(RootScopeRelation.Equal, "z", "a")))
        assertEquals(null, RootScopeOwnerSelector.owner(proof(RootScopeRelation.Disjoint)))
        assertEquals(null, RootScopeOwnerSelector.owner(proof(RootScopeRelation.Unknown)))
        assertEquals(null, RootScopeOwnerSelector.owner(null))
    }
}
