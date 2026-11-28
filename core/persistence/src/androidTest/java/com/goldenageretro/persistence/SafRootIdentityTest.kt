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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SafRootIdentityTest {
    @Test fun grantedExactTreeBindsOpaqueIdentityOnce() = runBlocking {
        val uri = tree("primary:roms")
        val roots = FakeRoots(LibraryRootRow("root", null, uri.toString(), "available", 4))
        val access = SafRootIdentityAccess(FakeGrants(setOf(uri)), roots)

        assertEquals(SafRootIdentityResult.Updated, access.bind("root", uri, 4, "user-0"))
        assertEquals("user-0", roots.current.androidProfile)
        assertEquals("provider", roots.current.providerAuthority)
        assertEquals("primary:roms", roots.current.treeDocumentId)
        assertEquals(SafRootIdentityResult.Unchanged, access.bind("root", uri, 4, "user-0"))
    }

    @Test fun unavailableOrStaleGrantNeverBindsIdentity() = runBlocking {
        val uri = tree("primary:roms")
        val roots = FakeRoots(LibraryRootRow("root", null, uri.toString(), "available", 4))
        val access = SafRootIdentityAccess(FakeGrants(emptySet()), roots)
        assertEquals(SafRootIdentityResult.GrantUnavailable, access.bind("root", uri, 4, "user-0"))
        assertEquals(null, roots.current.treeDocumentId)
        assertEquals(SafRootIdentityResult.StaleRoot, SafRootIdentityAccess(FakeGrants(setOf(uri)), roots).bind("root", uri, 3, "user-0"))
        assertEquals(null, roots.current.treeDocumentId)
    }

    @Test fun differentUriOrTupleCannotRetargetBoundRoot() = runBlocking {
        val original = tree("primary:roms"); val replacement = tree("primary:other")
        val roots = FakeRoots(LibraryRootRow("root", null, original.toString(), "available", 4,
            "user-0", "provider", "primary:roms"))
        val access = SafRootIdentityAccess(FakeGrants(setOf(original, replacement)), roots)
        assertEquals(SafRootIdentityResult.GrantUnavailable, access.bind("root", replacement, 4, "user-0"))
        assertEquals(SafRootIdentityResult.IdentityMismatch, access.bind("root", original, 4, "user-10"))
        assertEquals("primary:roms", roots.current.treeDocumentId)
    }

    private fun tree(documentId: String): Uri = Uri.parse("content://provider/tree/${Uri.encode(documentId)}")
    private class FakeGrants(private val persisted: Set<Uri>) : PersistedSafGrants {
        override fun hasPersistedRead(uri: Uri): Boolean = uri in persisted
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean = false
    }
    private class FakeRoots(initial: LibraryRootRow) : LibraryIdentityDao {
        var current = initial
        override suspend fun addPlatform(row: PlatformRow) = Unit
        override suspend fun addRoot(row: LibraryRootRow) { current = row }
        override suspend fun addGame(row: GameIdentityRow) = Unit
        override suspend fun addSet(row: ContentSetRow) = Unit
        override suspend fun addMember(row: ContentMemberRow) = Unit
        override suspend fun game(gameId: String): GameIdentityRow? = null
        override suspend fun updateRootAvailability(rootId: String, availability: String, revision: Long): Int = 0
        override suspend fun bindRootGrant(rootId: String, grantUri: String, revision: Long): Int = 0
        override suspend fun bindRootIdentity(rootId: String, grantUri: String, revision: Long, androidProfile: String,
            providerAuthority: String, treeDocumentId: String): Int {
            if (rootId != current.rootId || grantUri != current.grantUri || current.availability != "available" ||
                revision != current.availabilityRevision || current.androidProfile != null || current.providerAuthority != null || current.treeDocumentId != null) return 0
            current = current.copy(androidProfile = androidProfile, providerAuthority = providerAuthority, treeDocumentId = treeDocumentId)
            return 1
        }
        override suspend fun rebindValidatedRootGrant(rootId: String, expectedUri: String, replacementUri: String,
            revision: Long, androidProfile: String, providerAuthority: String, treeDocumentId: String): Int = 0
        override suspend fun root(rootId: String): LibraryRootRow? = current.takeIf { it.rootId == rootId }
        override suspend fun members(setId: String): List<ContentMemberRow> = emptyList()
    }
}
