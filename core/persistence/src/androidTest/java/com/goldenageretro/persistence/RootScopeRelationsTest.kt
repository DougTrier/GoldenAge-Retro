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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RootScopeRelationsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var name: String
    private lateinit var store: DurableStore

    @Before fun setup() { name = "persistence-test-root-scope-${UUID.randomUUID()}.db"; store = DurableStore.open(context, name) }
    @After fun cleanup() = runBlocking { store.close(); deleteTestDatabase(context, name) }

    @Test fun canonicalProofIsIdempotentAndReplacementNeedsExactRevision() = runBlocking {
        roots("a", "b")
        val relations = store.rootScopeRelations()
        val first = RootScopeProof("a", "b", RootScopeRelation.FirstContainsSecond, RootScopeProofKind.ProviderValidated, 1)
        assertEquals(RootScopeRelationResult.Recorded(first), relations.record("b", "a", RootScopeRelation.SecondContainsFirst, RootScopeProofKind.ProviderValidated, null))
        assertEquals(RootScopeRelationResult.AlreadyRecorded(first), relations.record("a", "b", RootScopeRelation.FirstContainsSecond, RootScopeProofKind.ProviderValidated, null))
        assertEquals(RootScopeRelationResult.ProofChanged(first), relations.record("a", "b", RootScopeRelation.Disjoint, RootScopeProofKind.ProviderValidated, null))
        assertEquals(RootScopeRelationResult.Recorded(RootScopeProof("a", "b", RootScopeRelation.Disjoint, RootScopeProofKind.ProviderValidated, 2)), relations.record("a", "b", RootScopeRelation.Disjoint, RootScopeProofKind.ProviderValidated, 1))
    }

    @Test fun unavailableOrMissingRootsNeverCreateProof() = runBlocking {
        roots("available", "lost")
        store.assetTransaction { execSQL("UPDATE library_root SET availability = 'unavailable', availabilityRevision = 2 WHERE rootId = 'lost'") }
        val relations = store.rootScopeRelations()
        assertEquals(RootScopeRelationResult.RootsIneligible, relations.record("available", "lost", RootScopeRelation.Unknown, RootScopeProofKind.Failed, null))
        assertEquals(null, relations.proof("available", "lost"))
        assertEquals(RootScopeRelationResult.RootsIneligible, relations.record("available", "missing", RootScopeRelation.Unknown, RootScopeProofKind.Failed, null))
    }

    @Test fun changedRootAfterObservationRefusesProofAdmission() = runBlocking {
        roots("first", "second")
        val relations = store.rootScopeRelations()
        val observed = requireNotNull(relations.observe("first", "second"))
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision = 2 WHERE rootId = 'second'") }
        assertEquals(RootScopeRelationResult.RootsIneligible,
            relations.recordObserved(observed, RootScopeRelation.Disjoint, RootScopeProofKind.ProviderValidated, null))
        assertEquals(null, relations.proof("first", "second"))
    }

    @Test fun ignoredProofWriteCannotReportRecorded() = runBlocking {
        roots("a", "b")
        store.assetTransaction { execSQL("CREATE TRIGGER ignore_proof BEFORE INSERT ON root_scope_relation BEGIN SELECT RAISE(IGNORE); END") }
        assertEquals(RootScopeRelationResult.ConstraintRefused, store.rootScopeRelations().record("a", "b", RootScopeRelation.Equal,
            RootScopeProofKind.ProviderValidated, null))
        assertEquals(null, store.rootScopeRelations().proof("a", "b"))
    }

    @Test fun sameRelationAfterRootChangeNeedsFreshScopeAndRevision() = runBlocking {
        roots("a", "b"); val owner = store.rootScopeRelations()
        val first = (owner.record("a", "b", RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, null) as RootScopeRelationResult.Recorded).proof
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=2 WHERE rootId='b'") }
        val observed = requireNotNull(owner.observe("a", "b"))
        assertEquals(RootScopeRelationResult.ProofChanged(first), owner.recordObserved(observed, RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, null))
        assertEquals(RootScopeRelationResult.Recorded(first.copy(proofRevision = 2)), owner.recordObserved(observed, RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, 1))
    }

    @Test fun exhaustedProofRevisionNeverWrapsChangedEvidence() = runBlocking {
        roots("a", "b"); val owner = store.rootScopeRelations()
        owner.record("a", "b", RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, null)
        store.assetTransaction { execSQL("UPDATE root_scope_relation SET proofRevision=${Long.MAX_VALUE}") }
        val prior = owner.proof("a", "b")
        assertEquals(RootScopeRelationResult.CapacityRefused, owner.record("a", "b", RootScopeRelation.Disjoint, RootScopeProofKind.ProviderValidated, Long.MAX_VALUE))
        assertEquals(prior, owner.proof("a", "b"))
    }

    @Test fun eachProofWriteRefusesAbortIgnoreAndPreservesItsPriorValue() = runBlocking {
        roots("a", "b"); val owner = store.rootScopeRelations()
        for (observedApi in listOf(false, true)) for (existing in listOf(false, true)) for (fault in listOf("IGNORE", "ABORT,'fixture'")) {
            store.assetTransaction { execSQL("DELETE FROM root_scope_relation") }
            val prior = if (existing) (owner.record("a", "b", RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, null) as RootScopeRelationResult.Recorded).proof else null
            val operation = if (existing) "UPDATE" else "INSERT"
            store.assetTransaction { execSQL("CREATE TRIGGER reject_proof BEFORE $operation ON root_scope_relation BEGIN SELECT RAISE($fault); END") }
            val result = if (observedApi) owner.recordObserved(requireNotNull(owner.observe("a", "b")), RootScopeRelation.Disjoint, RootScopeProofKind.ProviderValidated, prior?.proofRevision)
                else owner.record("a", "b", RootScopeRelation.Disjoint, RootScopeProofKind.ProviderValidated, prior?.proofRevision)
            assertEquals(RootScopeRelationResult.ConstraintRefused, result)
            assertEquals(prior, owner.proof("a", "b"))
            store.assetTransaction { execSQL("DROP TRIGGER reject_proof") }
        }
    }

    @Test fun alteredProofScopeAndRootsRollBackTogetherOnInsertAndUpdate() = runBlocking {
        roots("a", "b"); val owner = store.rootScopeRelations()
        val observations = requireNotNull(owner.observe("a", "b"))
        for (existing in listOf(false, true)) for (mutation in listOf(
            "UPDATE root_scope_relation SET proofKind='invalid'",
            "UPDATE root_scope_relation SET secondTreeDocumentId='other'",
            "DELETE FROM root_scope_relation",
            "UPDATE library_root SET availabilityRevision=2 WHERE rootId='b'")) {
            store.assetTransaction { execSQL("DELETE FROM root_scope_relation") }
            val prior = if (existing) (owner.record("a", "b", RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, null) as RootScopeRelationResult.Recorded).proof else null
            val operation = if (existing) "UPDATE" else "INSERT"
            store.assetTransaction { execSQL("CREATE TRIGGER alter_proof AFTER $operation ON root_scope_relation BEGIN $mutation; END") }
            assertEquals(RootScopeRelationResult.ConstraintRefused, owner.recordObserved(observations, RootScopeRelation.Disjoint, RootScopeProofKind.ProviderValidated, prior?.proofRevision))
            assertEquals(prior, owner.proof("a", "b"))
            assertEquals(observations, owner.observe("a", "b"))
            store.assetTransaction { execSQL("DROP TRIGGER alter_proof") }
        }
    }

    @Test fun completeRootTupleAndPositiveRevisionsAreRequiredForExactRetry() = runBlocking {
        roots("a", "b"); val owner = store.rootScopeRelations()
        owner.record("a", "b", RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, null)
        for ((index, field) in listOf("androidProfile", "providerAuthority", "treeDocumentId").withIndex()) {
            val old = requireNotNull(owner.proof("a", "b"))
            store.assetTransaction { execSQL("UPDATE library_root SET $field='changed-$index' WHERE rootId='b'") }
            val fresh = requireNotNull(owner.observe("a", "b"))
            assertEquals(RootScopeRelationResult.ProofChanged(old), owner.recordObserved(fresh, RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, null))
            val next = old.copy(proofRevision = old.proofRevision + 1)
            assertEquals(RootScopeRelationResult.Recorded(next), owner.recordObserved(fresh, RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, old.proofRevision))
            assertEquals(RootScopeRelationResult.AlreadyRecorded(next), owner.recordObserved(fresh, RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, null))
        }
        store.assetTransaction { execSQL("UPDATE root_scope_relation SET proofRevision=${Long.MAX_VALUE}") }
        assertEquals(RootScopeRelationResult.AlreadyRecorded(requireNotNull(owner.proof("a", "b"))), owner.record("a", "b", RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, null))
        store.assetTransaction { execSQL("UPDATE root_scope_relation SET proofRevision=0") }
        assertEquals(RootScopeRelationResult.ConstraintRefused, owner.record("a", "b", RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, 0))
        store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=0 WHERE rootId='b'") }
        assertEquals(null, owner.observe("a", "b"))
        assertEquals(RootScopeRelationResult.RootsIneligible, owner.record("a", "b", RootScopeRelation.Equal, RootScopeProofKind.ProviderValidated, 0))
    }

    private suspend fun roots(vararg ids: String) = store.assetTransaction {
        for (id in ids) execSQL("INSERT INTO library_root(rootId, desiredPlatformId, grantUri, availability, availabilityRevision, androidProfile, providerAuthority, treeDocumentId) VALUES ('$id', NULL, 'content://fixture/tree/$id', 'available', 1, 'personal', 'fixture', '$id')")
    }
}
