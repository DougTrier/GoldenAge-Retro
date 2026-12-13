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
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// T-case coverage (baseline 649): T24 (INV-24).
@RunWith(AndroidJUnit4::class)
class LibraryFolderSelectionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore
    private lateinit var durableRoots: StoreLibraryFolderRoots

    @Before fun setup() {
        name = "persistence-test-library-folders-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        durableRoots = StoreLibraryFolderRoots(store)
    }

    @After fun cleanup() = runBlocking {
        store.close()
        deleteTestDatabase(context, name)
    }

    @Test fun unreadableStoreNeverBecomesEmptyOrChangesGrants() = runBlocking {
        for (failure in listOf(DatabaseRecoveryRequired("Retained upgrade reserve is full"),
            java.io.IOException("read failed"), IllegalStateException("invalid stored root"))) {
            val grants = FakeGrants()
            val roots = FakeRoots(readFailure = failure)
            assertEquals(LibraryFolderReadiness.Unavailable, selection(grants, roots).readiness())
            assertFalse(grants.taken)
            assertTrue(grants.released.isEmpty())
            assertTrue(roots.candidates.isEmpty())
        }
    }

    @Test fun cancelledReadinessRemainsCancelled() = runBlocking {
        val cancelled = CancellationException("owner left")
        var caught: CancellationException? = null
        try { selection(roots = FakeRoots(readFailure = cancelled)).readiness() }
        catch (failure: CancellationException) { caught = failure }
        assertTrue(caught === cancelled)
    }

    @Test fun pickerRequestsOnlyPersistableReadAccess() {
        val intent = selection().requestIntent()

        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, intent.action)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0)
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    @Test fun cancelledPickerLeavesGrantAndRootUntouched() = runBlocking {
        val grants = FakeGrants()
        val roots = FakeRoots()

        assertEquals(LibraryFolderSelectionResult.Cancelled, selection(grants, roots).accept(null))
        assertFalse(grants.taken)
        assertTrue(grants.released.isEmpty())
        assertTrue(roots.candidates.isEmpty())
    }

    @Test fun failedRegistrationCannotReleaseTheGrantOfAnOverlappingRetry() = runBlocking {
        val grants = FakeGrants()
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val failed = object : LibraryFolderRoots by FakeRoots() {
            override suspend fun register(candidate: LibraryFolderCandidate): LibraryFolderRegistration? {
                entered.complete(Unit)
                finish.await()
                return null
            }
        }
        val first = LibraryFolderSelection.forTesting(grants, failed) { "android-user-42" }
        val retry = selection(grants)
        withTimeout(10_000L) {
            val operation = async { first.accept(result()) }
            entered.await()
            val waiting = async { retry.accept(result()) }
            try {
                assertEquals(null, kotlinx.coroutines.withTimeoutOrNull(250L) { waiting.await() })
            } finally {
                finish.complete(Unit)
            }
            assertEquals(LibraryFolderSelectionResult.NotRetained, operation.await())
            assertEquals(LibraryFolderSelectionResult.Ready(false), waiting.await())
            assertTrue(grants.hasPersistedRead(TREE))
            assertEquals(listOf(TREE), grants.released)
        }
    }

    @Test fun rejectedGrantCreatesNoRoot() = runBlocking {
        val grants = FakeGrants(accept = false)
        val roots = FakeRoots()

        assertEquals(LibraryFolderSelectionResult.GrantRejected, selection(grants, roots).accept(result()))
        assertTrue(roots.candidates.isEmpty())
        assertTrue(grants.released.isEmpty())
    }

    @Test fun androidReusingAnEmulatorTreeNeverTakesOrReleasesAGrantOrRegistersARoot() = runBlocking {
        val arm = "com.retroarch.aarch64"
        val legacy = "com.retroarch.ra32"
        val managed = listOf(
            "$arm.documents" to "/data/user/0/$arm/cores",
            "$arm.documents" to "/data/user/10/$arm",
            "$arm.documents" to "/data/user/10/$arm/autoconfig/android",
            "$legacy.documents" to "/data/data/$legacy/cores/",
            "$legacy.documents" to "/mnt/expand/volume/user/10/$legacy",
            "$legacy.documents" to "/mnt/expand/volume/user/10/$legacy/cores",
            "$arm.documents" to "/data/user/0/$legacy/cores",
            "org.dolphinemu.dolphinemu.user" to "root",
            "info.cemu.cemu.provider" to "root",
        )
        for ((authority, id) in managed) {
            val uri = DocumentsContract.buildTreeDocumentUri(authority, id)
            for (held in listOf(false, true)) {
                val persisted = mutableSetOf<Uri>()
                if (held) persisted += uri
                val grants = FakeGrants(persisted = persisted)
                val roots = FakeRoots()
                val pick = result().setData(uri).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                assertEquals(id, LibraryFolderSelectionResult.EmulatorData, selection(grants, roots).accept(pick))
                assertFalse(grants.taken)
                assertTrue(grants.released.isEmpty())
                assertEquals(held, uri in persisted)
                assertTrue(roots.candidates.isEmpty())
            }
        }
    }

    @Test fun gameTreesRemainValidEvenWithSimilarNamesOrTheSameProvider() = runBlocking {
        val arm = "com.retroarch.aarch64"
        for ((authority, id) in listOf(
            "com.android.externalstorage.documents" to "primary:Games/cores",
            "other.documents" to "/data/user/0/$arm/cores",
            "other.documents" to "root",
            "$arm.documents" to "/storage/emulated/0/RetroArch/Games",
            "$arm.documents" to "/data/user/0/$arm/cores2",
        )) {
            val uri = DocumentsContract.buildTreeDocumentUri(authority, id)
            val roots = FakeRoots()
            val outcome = selection(roots = roots).accept(result().setData(uri))
            assertEquals(id, LibraryFolderSelectionResult.Ready(false), outcome)
            assertEquals(LibraryFolderCandidate(uri.toString(), "android-user-42", authority, id),
                roots.candidates.single())
        }
    }

    @Test fun failedNewRegistrationReleasesOnlyTheNewGrant() = runBlocking {
        val grants = FakeGrants()
        val roots = FakeRoots(registration = null)

        assertEquals(LibraryFolderSelectionResult.NotRetained, selection(grants, roots).accept(result()))
        assertEquals(listOf(TREE), grants.released)
        assertEquals(1, roots.candidates.size)
    }

    @Test fun existingGrantIsNotReleasedWhenRegistrationFails() = runBlocking {
        val grants = FakeGrants(persisted = mutableSetOf(TREE))
        val roots = FakeRoots(registration = null)

        assertEquals(LibraryFolderSelectionResult.NotRetained, selection(grants, roots).accept(result()))
        assertTrue(grants.released.isEmpty())
        assertEquals(1, roots.candidates.size)
    }

    @Test fun exactCandidateIsRetainedAsAnOpaqueRoot() = runBlocking {
        val roots = FakeRoots(registration = LibraryFolderRegistration(reconnected = true))

        assertEquals(
            LibraryFolderSelectionResult.Ready(reconnected = true),
            selection(roots = roots).accept(result()),
        )
        assertEquals(
            LibraryFolderCandidate(TREE.toString(), "android-user-42", "documents", "primary:roms"),
            roots.candidates.single(),
        )
    }

    @Test fun durableRegistryObservesAnAvailableExactTupleWithoutReplacingItsGrant() = runBlocking {
        val original = candidate("content://documents/tree/primary%3Aroms")
        val replacement = candidate("content://documents/tree/primary%3Aroms-alt")

        assertEquals(LibraryFolderRegistration(reconnected = false), durableRoots.register(original))
        assertEquals(LibraryFolderRegistration(reconnected = false), durableRoots.register(replacement))

        assertEquals(listOf(RootRow(original.grantUri, "available", 1L)), storedRoots())
        assertEquals(LibraryFolderReadiness.Ready(availableRoots = 1), durableRoots.readiness())
    }

    @Test fun durableRegistryReconnectsOnlyTheExactUnavailableTuple() = runBlocking {
        insertRoot("unavailable", "content://documents/tree/old", "primary:roms")
        val reconnected = candidate("content://documents/tree/primary%3Aroms")
        val other = candidate("content://documents/tree/primary%3Aother", "primary:other")

        assertEquals(LibraryFolderRegistration(reconnected = true), durableRoots.register(reconnected))
        assertEquals(LibraryFolderRegistration(reconnected = false), durableRoots.register(other))

        assertEquals(
            listOf(
                RootRow(other.grantUri, "available", 1L),
                RootRow(reconnected.grantUri, "available", 5L),
            ),
            storedRoots().sortedBy(RootRow::grantUri),
        )
        assertEquals(LibraryFolderReadiness.Ready(availableRoots = 2), durableRoots.readiness())
    }

    @Test fun duplicateExactTupleIsRefusedWithoutMutatingEitherRoot() = runBlocking {
        insertRoot("unavailable", "content://documents/tree/first", "primary:roms", rootId = "one")
        insertRoot("unavailable", "content://documents/tree/second", "primary:roms", rootId = "two")

        assertEquals(null, durableRoots.register(candidate("content://documents/tree/new")))
        assertEquals(
            listOf(
                RootRow("content://documents/tree/first", "unavailable", 4L),
                RootRow("content://documents/tree/second", "unavailable", 4L),
            ),
            storedRoots(),
        )
        assertEquals(
            LibraryFolderReadiness.PartiallyUnavailable(availableRoots = 0, totalRoots = 2),
            durableRoots.readiness(),
        )
    }

    @Test fun scanTargetPageCarriesOnlyAvailableExactNonPathIdentity() = runBlocking {
        insertRoot("available", "content://documents/tree/visible", "primary:roms", rootId = "a-root")
        insertRoot("unavailable", "content://documents/tree/hidden", "primary:other", rootId = "b-root")

        assertEquals(
            LibraryScanRootPage(listOf(LibraryScanRoot("a-root", 4L, "primary:roms")), hasMore = false),
            durableRoots.availableScanRoots(afterRootId = null),
        )
    }

    private fun selection(grants: FakeGrants = FakeGrants(), roots: FakeRoots = FakeRoots()):
        LibraryFolderSelection = LibraryFolderSelection.forTesting(grants, roots) { "android-user-42" }

    private fun candidate(uri: String, documentId: String = "primary:roms"): LibraryFolderCandidate =
        LibraryFolderCandidate(uri, "android-user-42", "documents", documentId)

    private suspend fun insertRoot(availability: String, grantUri: String, documentId: String,
        rootId: String = UUID.randomUUID().toString()) {
        store.assetTransaction {
            usePrepared("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES (?, NULL, ?, ?, 4, 'android-user-42', 'documents', ?)") {
                it.bindText(1, rootId)
                it.bindText(2, grantUri)
                it.bindText(3, availability)
                it.bindText(4, documentId)
                it.step()
            }
        }
    }

    private suspend fun storedRoots(): List<RootRow> = store.assetTransaction {
        usePrepared("SELECT grantUri, availability, availabilityRevision FROM library_root ORDER BY rootId") {
            buildList {
                while (it.step()) add(RootRow(it.getText(0), it.getText(1), it.getLong(2)))
            }
        }
    }

    private fun result(): Intent = Intent().setData(TREE).addFlags(
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
    )

    private class FakeGrants(
        private val accept: Boolean = true,
        private val persisted: MutableSet<Uri> = mutableSetOf(),
    ) : LibraryFolderGrants {
        var taken = false
        val released = mutableListOf<Uri>()

        override fun hasPersistedRead(uri: Uri): Boolean = uri in persisted

        override fun takePersistedRead(uri: Uri, activityResultFlags: Int): Boolean {
            taken = true
            if (!accept || activityResultFlags and REQUIRED_FLAGS != REQUIRED_FLAGS) return false
            persisted += uri
            return true
        }

        override fun releasePersistedRead(uri: Uri) {
            released += uri
            persisted -= uri
        }
    }

    private class FakeRoots(
        private val registration: LibraryFolderRegistration? = LibraryFolderRegistration(reconnected = false),
        private val readFailure: Exception? = null,
    ) : LibraryFolderRoots {
        val candidates = mutableListOf<LibraryFolderCandidate>()

        override suspend fun readiness(): LibraryFolderReadiness {
            readFailure?.let { throw it }
            return LibraryFolderReadiness.NoFolders
        }

        override suspend fun register(candidate: LibraryFolderCandidate): LibraryFolderRegistration? {
            candidates += candidate
            return registration
        }

        override suspend fun availableScanRoots(afterRootId: String?): LibraryScanRootPage =
            LibraryScanRootPage(emptyList(), hasMore = false)
    }

    private data class RootRow(val grantUri: String, val availability: String, val revision: Long)

    private companion object {
        val TREE: Uri = Uri.parse("content://documents/tree/primary%3Aroms")
        const val REQUIRED_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
    }
}
