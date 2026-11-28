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
import android.content.Intent
import android.net.Uri

/** Result of an app-private root grant operation; it never carries a filesystem path. */
internal enum class SafRootAccessResult { Updated, Unchanged, RootMissing, RebindRequiresValidation, IdentityMismatch, GrantRejected }

/** Exact data returned by a successful system tree-picker result, without any picker/UI ownership. */
internal data class SafTreeGrantResult(val uri: Uri, val activityResultFlags: Int)

/**
 * Android-picker handoff for a read-only source root. The UI owner launches [requestIntent] and
 * passes its successful result to [resultFrom]; this boundary neither registers a component nor
 * assumes that selection proves a replacement directory is the prior root.
 */
internal object SafTreeGrantRequest {
    private const val REQUEST_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or
        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION

    fun requestIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(REQUEST_FLAGS)

    fun resultFrom(result: Intent?): SafTreeGrantResult? {
        val uri = result?.data ?: return null
        return SafTreeGrantResult(uri, result.flags and REQUEST_FLAGS)
    }
}

/** Small Android boundary, so root lifecycle policy can be tested without provider enumeration. */
internal interface PersistedSafGrants {
    fun hasPersistedRead(uri: Uri): Boolean
    fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean
}

/** A bounded caller-owned provider probe; it carries status only and never enumerates documents. */
internal interface SafRootReachability { suspend fun check(uri: Uri): SafRootReachabilityResult }
internal enum class SafRootReachabilityResult { Available, TemporaryUnavailable, PermissionLost }

internal class AndroidPersistedSafGrants(private val resolver: ContentResolver) : PersistedSafGrants {
    override fun hasPersistedRead(uri: Uri): Boolean = rootReadAccess(resolver, uri)

    override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean {
        if (OwnedGameStorage.isOwn(uri)) return OwnedGameStorage.readable(resolver, uri)
        val required = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        if (activityResultFlags and required != required) return false
        return try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            hasPersistedRead(uri)
        } catch (_: SecurityException) {
            false
        }
    }
}

/**
 * Bounded SAF root lifecycle boundary. It observes/acquires only an exact persisted read URI;
 * it never enumerates, opens documents, converts a URI to a path, or treats a new folder as a
 * replacement for an inaccessible root.
 */
internal class SafRootAccess(private val grants: PersistedSafGrants, private val roots: LibraryIdentityDao) {
    constructor(resolver: ContentResolver, roots: LibraryIdentityDao) : this(AndroidPersistedSafGrants(resolver), roots)

    suspend fun refresh(rootId: String, revision: Long): SafRootAccessResult {
        val root = roots.root(rootId) ?: return SafRootAccessResult.RootMissing
        val uri = root.grantUri?.let(Uri::parse) ?: return update(root, "permission_lost", revision)
        return if (grants.hasPersistedRead(uri)) SafRootAccessResult.Unchanged
        else update(root, "permission_lost", revision)
    }

    /** Separates a live grant from a temporarily unavailable provider without enumerating a root. */
    suspend fun refresh(rootId: String, revision: Long, reachability: SafRootReachability): SafRootAccessResult {
        val root = roots.root(rootId) ?: return SafRootAccessResult.RootMissing
        val uri = root.grantUri?.let(Uri::parse) ?: return update(root, "permission_lost", revision)
        if (!grants.hasPersistedRead(uri)) return update(root, "permission_lost", revision)
        val result = reachability.check(uri)
        if (!grants.hasPersistedRead(uri)) return update(root, "permission_lost", revision)
        return when (result) {
            SafRootReachabilityResult.Available -> update(root, "available", revision)
            SafRootReachabilityResult.TemporaryUnavailable -> update(root, "temporary_unavailable", revision)
            SafRootReachabilityResult.PermissionLost -> update(root, "permission_lost", revision)
        }
    }

    /**
     * Binds the initial user-selected tree only after Android has granted persisted read access.
     * A different URI is deliberately not rebound here: later scanner validation owns proving that
     * it is the same source root, so a wrong-folder selection cannot retarget existing content.
     */
    suspend fun bindInitialGrant(rootId: String, selectedUri: Uri, activityResultFlags: Int,
        revision: Long): SafRootAccessResult {
        val root = roots.root(rootId) ?: return SafRootAccessResult.RootMissing
        if (root.grantUri != null && root.grantUri != selectedUri.toString()) return SafRootAccessResult.RebindRequiresValidation
        if (!grants.takePersistedRead(selectedUri, activityResultFlags)) return SafRootAccessResult.GrantRejected
        return if (roots.bindRootGrant(rootId, selectedUri.toString(), revision) == 1)
            SafRootAccessResult.Updated else SafRootAccessResult.Unchanged
    }

    suspend fun bindInitialGrant(rootId: String, result: SafTreeGrantResult,
        revision: Long): SafRootAccessResult = bindInitialGrant(rootId, result.uri, result.activityResultFlags, revision)

    /** Replaces an unavailable grant only after exact retained SAF identity and live read access agree. */
    suspend fun rebindValidated(rootId: String, selectedUri: Uri, activityResultFlags: Int,
        revision: Long, androidProfile: String): SafRootAccessResult {
        val root = roots.root(rootId) ?: return SafRootAccessResult.RootMissing
        val priorUri = root.grantUri ?: return SafRootAccessResult.RebindRequiresValidation
        val retained = root.identity() ?: return SafRootAccessResult.RebindRequiresValidation
        val candidate = identityOf(selectedUri, androidProfile) ?: return SafRootAccessResult.IdentityMismatch
        if (retained != candidate) return SafRootAccessResult.IdentityMismatch
        if (!grants.takePersistedRead(selectedUri, activityResultFlags)) return SafRootAccessResult.GrantRejected
        if (roots.rebindValidatedRootGrant(rootId, priorUri, selectedUri.toString(), revision,
                retained.androidProfile, retained.providerAuthority, retained.treeDocumentId) == 1) return SafRootAccessResult.Updated
        val current = roots.root(rootId) ?: return SafRootAccessResult.RootMissing
        return if (current.grantUri == selectedUri.toString() && current.availability == "available")
            SafRootAccessResult.Unchanged else SafRootAccessResult.RebindRequiresValidation
    }

    private fun identityOf(uri: Uri, androidProfile: String): SafRootIdentity? = try {
        val authority = uri.authority ?: return null
        SafRootIdentity(androidProfile, authority, android.provider.DocumentsContract.getTreeDocumentId(uri))
    } catch (_: IllegalArgumentException) { null }

    private fun LibraryRootRow.identity(): SafRootIdentity? = SafRootIdentity(
        androidProfile ?: return null, providerAuthority ?: return null, treeDocumentId ?: return null,
    )

    private suspend fun update(root: LibraryRootRow, availability: String, revision: Long): SafRootAccessResult =
        if (roots.refreshRootAvailability(root, availability, revision) == 1) SafRootAccessResult.Updated
        else SafRootAccessResult.Unchanged
}
