/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** Pure owner selection from already current proof provenance. It creates no reconciliation output. */
internal object RootScopeOwnerSelector {
    fun owner(proof: RootScopeCurrentProof?): String? {
        val current = proof ?: return null
        val relation = current.proof.relation
        return when (relation) {
            RootScopeRelation.FirstContainsSecond -> current.proof.secondRootId
            RootScopeRelation.SecondContainsFirst -> current.proof.firstRootId
            RootScopeRelation.Equal -> minOf(current.proof.firstRootId, current.proof.secondRootId)
            RootScopeRelation.Disjoint, RootScopeRelation.Unknown -> null
        }
    }
}
