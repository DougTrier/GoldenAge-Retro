/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RootScopeProofAdmissionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore

    @Before fun setup() { name = "persistence-test-root-proof-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name) }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun canonicalObservationIsVerifiedOutsideWriterAndRecordedOnce() = runBlocking {
        roots("a", "b")
        val calls = mutableListOf<Pair<RootScopeDescriptor, RootScopeDescriptor>>()
        val admission = RootScopeProofAdmission(store.rootScopeRelations(), RootScopeProofVerifier { first, second ->
            calls += first to second
            RootScopeRelation.FirstContainsSecond to RootScopeProofKind.ProviderValidated
        })
        val expected = RootScopeProofAdmissionResult.Finished(
            requireNotNull(store.rootScopeRelations().observe("a", "b")),
            RootScopeRelation.FirstContainsSecond,
            RootScopeProofKind.ProviderValidated,
            RootScopeRelationResult.Recorded(RootScopeProof("a", "b", RootScopeRelation.FirstContainsSecond, RootScopeProofKind.ProviderValidated, 1)),
        )
        assertEquals(expected, admission.admit("b", "a"))
        assertEquals(listOf(RootScopeDescriptor("personal", "fixture", "a") to RootScopeDescriptor("personal", "fixture", "b")), calls)
    }

    @Test fun concurrentCallerIsBusyWithoutQueueing() = runBlocking {
        roots("a", "b")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val admission = RootScopeProofAdmission(store.rootScopeRelations(), RootScopeProofVerifier { _, _ ->
            entered.complete(Unit); release.await(); RootScopeRelation.Disjoint to RootScopeProofKind.ProviderValidated
        })
        val active = async(Dispatchers.Default) { admission.admit("a", "b") }
        entered.await()
        assertEquals(RootScopeProofAdmissionResult.Busy, admission.admit("a", "b"))
        release.complete(Unit)
        assertEquals(RootScopeRelationResult.Recorded(RootScopeProof("a", "b", RootScopeRelation.Disjoint, RootScopeProofKind.ProviderValidated, 1)),
            (withTimeout(5_000) { active.await() } as RootScopeProofAdmissionResult.Finished).storeResult)
    }

    @Test fun verifierCancellationRecordsNoProof() = runBlocking {
        roots("a", "b")
        val admission = RootScopeProofAdmission(store.rootScopeRelations(), RootScopeProofVerifier { _, _ -> throw CancellationException("fixture") })
        assertEquals(RootScopeProofAdmissionResult.Cancelled, admission.admit("a", "b"))
        assertNull(store.rootScopeRelations().proof("a", "b"))
    }

    @Test fun changedRootOrProofCasRaceIsForwardedWithoutRetry() = runBlocking {
        roots("a", "b")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val admission = RootScopeProofAdmission(store.rootScopeRelations(), RootScopeProofVerifier { _, _ -> entered.complete(Unit); release.await(); RootScopeRelation.Disjoint to RootScopeProofKind.ProviderValidated })
        val changed = async(Dispatchers.Default) { admission.admit("a", "b") }
        entered.await()
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision = 2 WHERE rootId = 'b'") }
        release.complete(Unit)
        assertEquals(
            RootScopeProofAdmissionResult.Finished(
                RootScopeObservation("a", 1, RootScopeDescriptor("personal", "fixture", "a")) to RootScopeObservation("b", 1, RootScopeDescriptor("personal", "fixture", "b")),
                RootScopeRelation.Disjoint,
                RootScopeProofKind.ProviderValidated,
                RootScopeRelationResult.RootsIneligible,
            ),
            changed.await(),
        )
        assertNull(store.rootScopeRelations().proof("a", "b"))
    }

    @Test fun concurrentProofReplacementIsForwardedWithoutRetry() = runBlocking {
        roots("a", "b")
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val relations = store.rootScopeRelations()
        val admission = RootScopeProofAdmission(relations, RootScopeProofVerifier { _, _ ->
            entered.complete(Unit); release.await(); RootScopeRelation.Disjoint to RootScopeProofKind.ProviderValidated
        })
        val racing = async(Dispatchers.Default) { admission.admit("a", "b") }
        entered.await()
        val replacement = RootScopeProof("a", "b", RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, 1)
        assertEquals(RootScopeRelationResult.Recorded(replacement),
            relations.record("a", "b", RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, null))
        release.complete(Unit)
        assertEquals(
            RootScopeProofAdmissionResult.Finished(
                RootScopeObservation("a", 1, RootScopeDescriptor("personal", "fixture", "a")) to RootScopeObservation("b", 1, RootScopeDescriptor("personal", "fixture", "b")),
                RootScopeRelation.Disjoint,
                RootScopeProofKind.ProviderValidated,
                RootScopeRelationResult.ProofChanged(replacement),
            ),
            racing.await(),
        )
    }

    @Test fun capacityRefusalIsForwardedWithoutRetryOrProof() = runBlocking {
        roots("a", "b")
        store.assetTransaction {
            repeat(1024) { index ->
                execSQL("INSERT INTO root_scope_relation VALUES ('old-$index', 'prior-$index', 1, 1, 'personal', 'personal', 'fixture', 'fixture', 'old-$index', 'prior-$index', 'Disjoint', 'ProviderValidated', 1)")
            }
        }
        val admission = RootScopeProofAdmission(store.rootScopeRelations(), RootScopeProofVerifier { _, _ ->
            RootScopeRelation.Disjoint to RootScopeProofKind.ProviderValidated
        })
        assertEquals(RootScopeRelationResult.CapacityRefused,
            (admission.admit("a", "b") as RootScopeProofAdmissionResult.Finished).storeResult)
        assertNull(store.rootScopeRelations().proof("a", "b"))
    }

    private suspend fun roots(vararg ids: String) = store.assetTransaction {
        for (id in ids) execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('$id', NULL, 'content://fixture/tree/$id', 'available', 1, 'personal', 'fixture', '$id')")
    }
}
