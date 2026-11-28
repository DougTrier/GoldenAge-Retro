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
import android.os.Looper
import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RootScopeAndroidAuthorityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var store: DurableStore
    private lateinit var name: String
    private lateinit var generation: UUID
    private val seen = mutableListOf<Pair<Uri, Uri>>()
    private var profile = "personal"
    private var permitted: (Uri) -> Boolean = { true }
    private var containment: (Uri, Uri) -> Boolean = { parent, child -> parent.lastPathSegment == "a" && child.lastPathSegment == "b" }

    @Before fun setup() = runBlocking {
        name = "persistence-test-root-android-${UUID.randomUUID()}.db"
        store = DurableStore.open(context, name)
        generation = store.snapshot().generation
        roots()
    }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun exactScopedPairIsVerifiedOffMainOutsideWriterAndRecordedIdempotently() = runBlocking {
        val admission = RootScopeProofAdmission(store.rootScopeRelations(), authority())
        val first = withContext(Dispatchers.Main) { admission.admit("b", "a") } as RootScopeProofAdmissionResult.Finished
        assertEquals(RootScopeRelation.FirstContainsSecond, first.relation)
        assertTrue(first.storeResult is RootScopeRelationResult.Recorded)
        assertEquals(listOf(scoped("a") to scoped("b"), scoped("b") to scoped("a")), seen)
        assertTrue((admission.admit("a", "b") as RootScopeProofAdmissionResult.Finished).storeResult is RootScopeRelationResult.AlreadyRecorded)
        assertEquals(1L, store.rootScopeRelations().proof("a", "b")?.proofRevision)
    }

    @Test fun descriptorOnlyAndNoncanonicalRequestsHaveNoAuthority() = runBlocking {
        val adapter = authority(); val observed = observed()
        assertEquals(RootScopeRelation.Unknown to RootScopeProofKind.Unsupported, adapter.verify(observed.first.descriptor, observed.second.descriptor))
        assertUnknown(adapter.verifyObserved(observed.second to observed.first))
        assertUnknown(adapter.verifyObserved(observed.first to observed.first))
        assertEquals(0, seen.size)
    }

    @Test fun missingWrongRevokedOrMalformedGrantsAndProfilesMakeNoProviderCall() = runBlocking {
        val mutations = listOf(
            "grantUri=NULL", "grantUri='file:///a'", "grantUri='content://other/tree/a'",
            "grantUri='content://fixture/tree/wrong'", "grantUri='content://fixture/document/a'",
            "androidProfile='other'", "providerAuthority=NULL", "treeDocumentId=NULL", "availability='offline'",
            "availabilityRevision=1.5",
        )
        for (mutation in mutations) {
            roots(); val before = observed()
            store.assetTransaction { execSQL("UPDATE library_root SET $mutation WHERE rootId='a'") }
            assertUnknown(authority().verifyObserved(before)); assertEquals(mutation, 0, seen.size)
            assertNull(store.rootScopeRelations().proof("a", "b"))
        }
        roots(); permitted = { it != Uri.parse("content://fixture/tree/b") }
        assertUnknown(authority().verifyObserved(observed())); assertEquals(0, seen.size)
        permitted = { true }; profile = "work"
        assertUnknown(authority().verifyObserved(observed())); assertEquals(0, seen.size)
    }

    @Test fun staleGenerationRevisionAndMissingRootRefuseWithoutCalls() = runBlocking {
        val before = observed()
        assertUnknown(authority(UUID.randomUUID()).verifyObserved(before))
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=2 WHERE rootId='a'") }
        assertUnknown(authority().verifyObserved(before))
        store.assetTransaction { execSQL("DELETE FROM library_root WHERE rootId='a'") }
        assertUnknown(authority().verifyObserved(before))
        assertEquals(0, seen.size)
    }

    @Test fun changedGrantOrSnapshotWhileContainmentRunsCannotCreateProof() = runBlocking {
        for (mutation in listOf("grantUri='content://fixture/tree/changed'", "availabilityRevision=2", "androidProfile='work'")) {
            roots(); seen.clear()
            val entered = CountDownLatch(1); val release = CountDownLatch(1)
            containment = { _, _ -> entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); false }
            val admission = RootScopeProofAdmission(store.rootScopeRelations(), authority())
            val pending = async(Dispatchers.IO) { admission.admit("a", "b") }
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS))
                // This transaction finishing while the provider is held proves the provider is outside the writer.
                store.assetTransaction { execSQL("UPDATE library_root SET $mutation WHERE rootId='a'") }
            } finally { release.countDown() }
            assertTrue(pending.await() is RootScopeProofAdmissionResult.VerifierRefused)
            assertNull(store.rootScopeRelations().proof("a", "b"))
        }
    }

    @Test fun revocationDuringFirstCallSuppressesSecondCallAndProof() = runBlocking {
        containment = { _, _ -> permitted = { false }; true }
        val result = RootScopeProofAdmission(store.rootScopeRelations(), authority()).admit("a", "b")
        assertTrue(result is RootScopeProofAdmissionResult.VerifierRefused)
        assertEquals(1, seen.size); assertNull(store.rootScopeRelations().proof("a", "b"))
    }

    @Test fun deadlineDiscardsLateContainmentButKeepsAdmissionOwnedUntilReturn() = runBlocking {
        val deadline = CompletableDeferred<Unit>(); val signalled = CountDownLatch(1)
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        containment = { _, _ -> entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); true }
        val admission = RootScopeProofAdmission(store.rootScopeRelations(), authority(
            wait = { deadline.await() }, onCancelled = { signalled.countDown() },
        ))
        val pending = async(Dispatchers.IO) { admission.admit("a", "b") }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS)); deadline.complete(Unit)
            assertTrue(signalled.await(1, TimeUnit.SECONDS)); assertFalse(pending.isCompleted)
            assertEquals(RootScopeProofAdmissionResult.Busy, admission.admit("a", "b"))
        } finally { release.countDown() }
        val result = pending.await() as RootScopeProofAdmissionResult.VerifierRefused
        assertEquals(RootScopeProofKind.TimedOut, result.proofKind)
        assertEquals(1, seen.size); assertNull(store.rootScopeRelations().proof("a", "b"))
    }

    @Test fun parentCancellationHoldsAdmissionUntilLateCallReturnsAndWritesNothing() = runBlocking {
        val entered = CountDownLatch(1); val release = CountDownLatch(1); val signalled = CountDownLatch(1)
        containment = { _, _ -> entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); true }
        val admission = RootScopeProofAdmission(store.rootScopeRelations(), authority(onCancelled = { signalled.countDown() }))
        val pending = async(Dispatchers.IO) { admission.admit("a", "b") }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS)); pending.cancel()
            assertTrue(signalled.await(1, TimeUnit.SECONDS)); assertFalse(pending.isCompleted)
            assertEquals(RootScopeProofAdmissionResult.Busy, admission.admit("a", "b"))
        } finally { release.countDown(); withContext(NonCancellable) { pending.join() } }
        assertEquals(1, seen.size); assertNull(store.rootScopeRelations().proof("a", "b"))
    }

    @Test fun providerFailureContradictionEqualAndCrossNamespaceStayConservative() = runBlocking {
        val adapter = authority()
        containment = { _, _ -> throw FileNotFoundException("fixture") }
        assertEquals(RootScopeRelation.Unknown to RootScopeProofKind.Failed, adapter.verifyObserved(observed()))
        containment = { _, _ -> true }
        assertEquals(RootScopeRelation.Unknown to RootScopeProofKind.Inconsistent, adapter.verifyObserved(observed()))
        store.assetTransaction { execSQL("UPDATE library_root SET treeDocumentId='a',grantUri='content://fixture/tree/a' WHERE rootId='b'") }
        seen.clear()
        assertEquals(RootScopeRelation.Equal to RootScopeProofKind.ProviderValidated, adapter.verifyObserved(observed()))
        assertEquals(listOf(scoped("a") to scoped("a")), seen)
        store.assetTransaction { execSQL("UPDATE library_root SET providerAuthority='other',grantUri='content://other/tree/a' WHERE rootId='b'") }
        seen.clear()
        assertEquals(RootScopeRelation.Disjoint to RootScopeProofKind.CrossNamespace, adapter.verifyObserved(observed()))
        assertEquals(0, seen.size)
    }

    private fun authority(
        owner: UUID = generation,
        wait: suspend () -> Unit = { delay(30_000) },
        onCancelled: () -> Unit = {},
    ) = RootScopeAndroidAuthority(
        RootScopeAndroidSnapshots(store, owner), object : RootScopeAndroidCalls {
            override fun hasPersistedRead(treeUri: Uri) = permitted(treeUri)
            override fun isChild(parent: Uri, child: Uri): Boolean {
                assertFalse(Looper.myLooper() == Looper.getMainLooper())
                seen += parent to child
                return containment(parent, child)
            }
        }, { profile }, { ForegroundProviderLifetime(wait).also { it.signal.setOnCancelListener(onCancelled) } },
    )
    private suspend fun observed() = requireNotNull(store.rootScopeRelations().observe("a", "b"))
    private fun scoped(id: String) = Uri.parse("content://fixture/tree/$id/document/$id")
    private fun assertUnknown(result: Pair<RootScopeRelation, RootScopeProofKind>) = assertEquals(RootScopeRelation.Unknown, result.first)
    private suspend fun roots() = store.assetTransaction {
        execSQL("DELETE FROM library_root WHERE rootId IN ('a','b')")
        for (id in listOf("a", "b")) execSQL("INSERT INTO library_root(rootId,desiredPlatformId,grantUri,availability,availabilityRevision,androidProfile,providerAuthority,treeDocumentId) VALUES ('$id',NULL,'content://fixture/tree/$id','available',1,'personal','fixture','$id')")
    }
}
