/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.persistence

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SafRootAccessTest {
    @Test fun grantOnlyRefreshCannotPromoteAnUnavailableProvider() = runBlocking {
        val uri = Uri.parse("content://provider/tree/one")
        val root = LibraryRootRow("root", null, uri.toString(), "temporary_unavailable", 2)
        val dao = FakeRoots(root)
        val access = SafRootAccess(FakeGrants(mutableSetOf(uri)), dao)
        assertEquals(SafRootAccessResult.Unchanged, access.refresh("root", 100))
        assertEquals(root, dao.current)
    }

    @Test fun staleProbeCannotOverwriteNewerRevisionOrChangedRootIdentity() = runBlocking {
        val uri = Uri.parse("content://provider/tree/one")
        val root = LibraryRootRow("root", null, uri.toString(), "available", 1, "user", "provider", "one")
        val dao = FakeRoots(root)
        val access = SafRootAccess(FakeGrants(mutableSetOf(uri)), dao)
        val replacements = listOf(root.copy(availability = "permission_lost", availabilityRevision = 2),
            root.copy(grantUri = "content://provider/tree/two"), root.copy(androidProfile = "other"),
            root.copy(providerAuthority = "other"), root.copy(treeDocumentId = "two"))
        for (replacement in replacements) {
            dao.current = root
            val probe = object : SafRootReachability {
                override suspend fun check(uri: Uri): SafRootReachabilityResult {
                    dao.current = replacement
                    return SafRootReachabilityResult.Available
                }
            }
            assertEquals(SafRootAccessResult.Unchanged, access.refresh("root", 100, probe))
            assertEquals(replacement, dao.current)
        }
    }

    @Test fun grantRevokedDuringProbeCannotReportAvailable() = runBlocking {
        val uri = Uri.parse("content://provider/tree/one")
        val grants = FakeGrants(mutableSetOf(uri))
        val dao = FakeRoots(LibraryRootRow("root", null, uri.toString(), "available", 1))
        val probe = object : SafRootReachability {
            override suspend fun check(uri: Uri): SafRootReachabilityResult {
                grants.persisted.clear()
                return SafRootReachabilityResult.Available
            }
        }
        assertEquals(SafRootAccessResult.Updated, SafRootAccess(grants, dao).refresh("root", 2, probe))
        assertEquals("permission_lost", dao.current.availability)
        assertEquals(uri.toString(), dao.current.grantUri)
    }

    @Test fun treePickerRequestsOnlyPersistableReadAndForwardsNoInventedFlags() = runBlocking {
        val request = SafTreeGrantRequest.requestIntent()
        val uri = Uri.parse("content://provider/tree/one")
        val result = Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val dao = FakeRoots(LibraryRootRow("root", null, null, "unavailable", 0))
        val access = SafRootAccess(FakeGrants(mutableSetOf(uri)), dao)

        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, request.action)
        assertEquals(0, request.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            request.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
        assertEquals(SafRootAccessResult.Updated,
            access.bindInitialGrant("root", requireNotNull(SafTreeGrantRequest.resultFrom(result)), 1))
        assertEquals(null, SafTreeGrantRequest.resultFrom(null))
    }

    @Test fun missingGrantAndRevocationRetainTheRootAndNeverReportAnEmptyLibrary() = runBlocking {
        val dao = FakeRoots(LibraryRootRow("root", null, "content://provider/tree/one", "available", 1))
        val access = SafRootAccess(FakeGrants(), dao)
        val reachability = FakeReachability(SafRootReachabilityResult.Available)

        assertEquals(SafRootAccessResult.Updated, access.refresh("root", 2, reachability))
        assertEquals(0, reachability.calls)
        assertEquals("permission_lost", dao.current.availability)
        assertEquals("content://provider/tree/one", dao.current.grantUri)
        assertEquals(2L, dao.current.availabilityRevision)
    }

    @Test fun temporaryProviderOutageRetainsTheGrantAndRecoversOnlyAfterAReachabilityResult() = runBlocking {
        val uri = Uri.parse("content://provider/tree/one")
        val dao = FakeRoots(LibraryRootRow("root", null, uri.toString(), "available", 1))
        val access = SafRootAccess(FakeGrants(mutableSetOf(uri)), dao)
        val unavailable = FakeReachability(SafRootReachabilityResult.TemporaryUnavailable)

        assertEquals(SafRootAccessResult.Updated, access.refresh("root", 2, unavailable))
        assertEquals(1, unavailable.calls)
        assertEquals("temporary_unavailable", dao.current.availability)
        assertEquals(uri.toString(), dao.current.grantUri)
        assertEquals(SafRootAccessResult.Updated,
            access.refresh("root", 3, FakeReachability(SafRootReachabilityResult.Available)))
        assertEquals("available", dao.current.availability)
        assertEquals(SafRootAccessResult.Updated,
            access.refresh("root", 4, FakeReachability(SafRootReachabilityResult.PermissionLost)))
        assertEquals("permission_lost", dao.current.availability)
        assertEquals(uri.toString(), dao.current.grantUri)
    }

    @Test fun initialGrantRequiresPersistableReadAndCannotOverwriteNewerState() = runBlocking {
        val uri = Uri.parse("content://provider/tree/one")
        val grants = FakeGrants()
        val dao = FakeRoots(LibraryRootRow("root", null, null, "unavailable", 0))
        val access = SafRootAccess(grants, dao)

        assertEquals(SafRootAccessResult.GrantRejected, access.bindInitialGrant("root", uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION, 1))
        grants.persisted += uri
        assertEquals(SafRootAccessResult.Updated, access.bindInitialGrant("root", uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION, 2))
        assertEquals(SafRootAccessResult.Unchanged, access.bindInitialGrant("root", uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION, 2))
        assertEquals(uri.toString(), dao.current.grantUri)
        assertEquals("available", dao.current.availability)
    }

    @Test fun aDifferentFolderIsNotSilentlyReboundWhileTheOriginalRootIsUnavailable() = runBlocking {
        val original = Uri.parse("content://provider/tree/original")
        val replacement = Uri.parse("content://provider/tree/replacement")
        val dao = FakeRoots(LibraryRootRow("root", null, original.toString(), "permission_lost", 3))
        val access = SafRootAccess(FakeGrants(mutableSetOf(replacement)), dao)

        assertEquals(SafRootAccessResult.RebindRequiresValidation, access.bindInitialGrant("root", replacement,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION, 4))
        assertEquals(original.toString(), dao.current.grantUri)
        assertEquals("permission_lost", dao.current.availability)
    }

    @Test fun exactLiveTreeIdentityCanRebindAnUnavailableRootWithoutRetargetingIt() = runBlocking {
        val original = Uri.parse("content://provider/tree/primary%3Aroms")
        val equivalent = Uri.parse("content://provider/tree/primary:roms")
        val dao = FakeRoots(LibraryRootRow("root", null, original.toString(), "permission_lost", 3,
            "user-0", "provider", "primary:roms"))
        val access = SafRootAccess(FakeGrants(mutableSetOf(equivalent)), dao)
        assertEquals(SafRootAccessResult.Updated, access.rebindValidated("root", equivalent,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION, 4, "user-0"))
        assertEquals(equivalent.toString(), dao.current.grantUri)
        assertEquals("available", dao.current.availability)
        assertEquals(SafRootAccessResult.IdentityMismatch, access.rebindValidated("root",
            Uri.parse("content://provider/tree/other"), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION, 5, "user-0"))
    }

    private class FakeGrants(val persisted: MutableSet<Uri> = mutableSetOf()) : PersistedSafGrants {
        override fun hasPersistedRead(uri: Uri): Boolean = uri in persisted
        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean =
            activityResultFlags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) ==
                (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) && uri in persisted
    }

    private class FakeReachability(private val result: SafRootReachabilityResult) : SafRootReachability {
        var calls = 0
        override suspend fun check(uri: Uri): SafRootReachabilityResult {
            calls += 1
            return result
        }
    }

    private class FakeRoots(initial: LibraryRootRow) : LibraryIdentityDao {
        var current = initial
        override suspend fun addPlatform(row: PlatformRow) = Unit
        override suspend fun addRoot(row: LibraryRootRow) { current = row }
        override suspend fun addGame(row: GameIdentityRow) = Unit
        override suspend fun addSet(row: ContentSetRow) = Unit
        override suspend fun addMember(row: ContentMemberRow) = Unit
        override suspend fun game(gameId: String): GameIdentityRow? = null
        override suspend fun updateRootAvailability(rootId: String, availability: String, revision: Long): Int {
            if (rootId != current.rootId || revision <= current.availabilityRevision) return 0
            current = current.copy(availability = availability, availabilityRevision = revision)
            return 1
        }
        override suspend fun bindRootGrant(rootId: String, grantUri: String, revision: Long): Int {
            if (rootId != current.rootId || current.grantUri != null || revision <= current.availabilityRevision) return 0
            current = current.copy(grantUri = grantUri, availability = "available", availabilityRevision = revision)
            return 1
        }
        override suspend fun bindRootIdentity(rootId: String, grantUri: String, revision: Long, androidProfile: String,
            providerAuthority: String, treeDocumentId: String): Int = 0
        override suspend fun rebindValidatedRootGrant(rootId: String, expectedUri: String, replacementUri: String,
            revision: Long, androidProfile: String, providerAuthority: String, treeDocumentId: String): Int {
            if (rootId != current.rootId || expectedUri != current.grantUri || revision <= current.availabilityRevision ||
                current.androidProfile != androidProfile || current.providerAuthority != providerAuthority || current.treeDocumentId != treeDocumentId) return 0
            current = current.copy(grantUri = replacementUri, availability = "available", availabilityRevision = revision)
            return 1
        }
        override suspend fun root(rootId: String): LibraryRootRow? = current.takeIf { it.rootId == rootId }
        override suspend fun members(setId: String): List<ContentMemberRow> = emptyList()
    }
}
