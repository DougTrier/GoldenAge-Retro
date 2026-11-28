/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.ContentResolver
import android.net.Uri
import android.os.OperationCanceledException
import android.provider.DocumentsContract

/** Opaque, current root identity supplied by the store; it contains no raw path or display name. */
internal data class RootScopeDescriptor(val androidProfile: String?, val providerAuthority: String?, val treeDocumentId: String?)
internal fun interface RootScopeContainmentCalls { fun isChild(parent: Uri, child: Uri): Boolean }

/** Bounded public-API containment adapter. It neither persists proof nor changes root availability. */
internal class RootScopeVerifier(private val calls: RootScopeContainmentCalls) {
    fun verify(first: RootScopeDescriptor, second: RootScopeDescriptor): Pair<RootScopeRelation, RootScopeProofKind> {
        if (first.androidProfile == null || first.providerAuthority == null || first.treeDocumentId.isNullOrBlank() ||
            second.androidProfile == null || second.providerAuthority == null || second.treeDocumentId.isNullOrBlank()) return unknown(RootScopeProofKind.Unsupported)
        if (first.androidProfile != second.androidProfile || first.providerAuthority != second.providerAuthority) return RootScopeRelation.Disjoint to RootScopeProofKind.CrossNamespace
        val firstUri = DocumentsContract.buildDocumentUri(first.providerAuthority, first.treeDocumentId)
        val secondUri = DocumentsContract.buildDocumentUri(second.providerAuthority, second.treeDocumentId)
        return try {
            if (first.treeDocumentId == second.treeDocumentId) {
                if (calls.isChild(firstUri, firstUri)) RootScopeRelation.Equal to RootScopeProofKind.ProviderValidated else unknown(RootScopeProofKind.Inconsistent)
            } else {
                val firstContains = calls.isChild(firstUri, secondUri)
                val secondContains = calls.isChild(secondUri, firstUri)
                when {
                    firstContains && !secondContains -> RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
                    secondContains && !firstContains -> RootScopeRelation.SecondContainsFirst to RootScopeProofKind.ProviderValidated
                    !firstContains && !secondContains -> RootScopeRelation.Disjoint to RootScopeProofKind.ProviderValidated
                    else -> unknown(RootScopeProofKind.Inconsistent)
                }
            }
        } catch (_: OperationCanceledException) { unknown(RootScopeProofKind.TimedOut) }
        catch (_: SecurityException) { unknown(RootScopeProofKind.Failed) }
        catch (_: UnsupportedOperationException) { unknown(RootScopeProofKind.Unsupported) }
        catch (_: IllegalArgumentException) { unknown(RootScopeProofKind.Failed) }
    }
    private fun unknown(kind: RootScopeProofKind) = RootScopeRelation.Unknown to kind
}

internal fun androidRootScopeVerifier(resolver: ContentResolver) = RootScopeVerifier(
    RootScopeContainmentCalls { parent, child -> DocumentsContract.isChildDocument(resolver, parent, child) },
)
