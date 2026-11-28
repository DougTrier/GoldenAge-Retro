/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.net.Uri
import android.provider.DocumentsContract

/** Exact app-private source identity derived from a granted SAF tree URI; never a filesystem path. */
internal data class SafRootIdentity(val androidProfile: String, val providerAuthority: String,
    val treeDocumentId: String) {
    init {
        require(androidProfile.isNotBlank() && androidProfile.length <= 256)
        require(providerAuthority.isNotBlank() && providerAuthority.length <= 512)
        require(treeDocumentId.isNotBlank() && treeDocumentId.length <= 4_096)
    }
}

internal enum class SafRootIdentityResult { Updated, Unchanged, RootMissing, GrantUnavailable, StaleRoot, IdentityMismatch, InvalidTree }

/**
 * Captures identity only from a granted tree URI and binds it once. It never opens or enumerates
 * documents; a different URI/tuple cannot retarget a remembered root through this boundary.
 */
internal class SafRootIdentityAccess(private val grants: PersistedSafGrants, private val roots: LibraryIdentityDao) {
    suspend fun bind(rootId: String, treeUri: Uri, revision: Long, androidProfile: String): SafRootIdentityResult {
        val root = roots.root(rootId) ?: return SafRootIdentityResult.RootMissing
        if (root.grantUri != treeUri.toString() || !grants.hasPersistedRead(treeUri)) return SafRootIdentityResult.GrantUnavailable
        if (root.availability != "available" || root.availabilityRevision != revision) return SafRootIdentityResult.StaleRoot
        val identity = identityFrom(treeUri, androidProfile) ?: return SafRootIdentityResult.InvalidTree
        val existing = identityOf(root)
        if (existing != null) return if (existing == identity) SafRootIdentityResult.Unchanged else SafRootIdentityResult.IdentityMismatch
        if (roots.bindRootIdentity(rootId, treeUri.toString(), revision, identity.androidProfile,
                identity.providerAuthority, identity.treeDocumentId) == 1) return SafRootIdentityResult.Updated
        val current = roots.root(rootId) ?: return SafRootIdentityResult.RootMissing
        return when {
            current.grantUri != treeUri.toString() || !grants.hasPersistedRead(treeUri) -> SafRootIdentityResult.GrantUnavailable
            current.availability != "available" || current.availabilityRevision != revision -> SafRootIdentityResult.StaleRoot
            identityOf(current) == identity -> SafRootIdentityResult.Unchanged
            else -> SafRootIdentityResult.IdentityMismatch
        }
    }

    internal fun identityFrom(treeUri: Uri, androidProfile: String): SafRootIdentity? = try {
        val authority = treeUri.authority ?: return null
        SafRootIdentity(androidProfile, authority, DocumentsContract.getTreeDocumentId(treeUri))
    } catch (_: IllegalArgumentException) { null }

    private fun identityOf(root: LibraryRootRow): SafRootIdentity? {
        if (root.androidProfile == null && root.providerAuthority == null && root.treeDocumentId == null) return null
        return SafRootIdentity(root.androidProfile ?: return null, root.providerAuthority ?: return null,
            root.treeDocumentId ?: return null)
    }
}
