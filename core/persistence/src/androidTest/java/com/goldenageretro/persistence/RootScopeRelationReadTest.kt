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
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RootScopeRelationReadTest {
    @Test fun unknownEnumAndWrongStorageTypesAreUnusableWithoutThrowingOrReplacement() = runBlocking {
        for(change in listOf("relation='invalid'","proofKind='invalid'","relation=zeroblob(4)","proofKind=zeroblob(4)")) fixture { f ->
            f.seed(); f.sql("UPDATE root_scope_relation SET $change"); val prior=f.raw()
            assertNull(f.owner.proof("a","b")); assertNull(f.current())
            assertEquals(RootScopeRelationResult.ConstraintRefused,f.owner.record("a","b",RootScopeRelation.Disjoint,RootScopeProofKind.ProviderValidated,null))
            assertEquals(prior,f.raw())
        }
    }

    @Test fun fractionalOrNonpositiveProofAndScopeRevisionsNeverCoerceIntoEvidence() = runBlocking {
        for(change in listOf("proofRevision=1.5","proofRevision=0","firstAvailabilityRevision=1.5","secondAvailabilityRevision=-1")) fixture { f ->
            f.seed(); f.sql("UPDATE root_scope_relation SET $change"); val prior=f.raw()
            assertNull(f.owner.proof("a","b")); assertNull(f.current())
            assertEquals(RootScopeRelationResult.ConstraintRefused,f.owner.record("a","b",RootScopeRelation.Equal,RootScopeProofKind.ProviderValidated,1))
            assertEquals(prior,f.raw())
        }
    }

    @Test fun fractionalCurrentRootCannotMatchAnIntegerProofOrBeObserved() = runBlocking {
        fixture { f ->
            f.seed(); f.sql("UPDATE library_root SET availabilityRevision=1.5 WHERE rootId='a'")
            assertNull(f.owner.observe("a","b")); assertNull(f.current())
            assertNotNull(f.owner.proof("a","b"))
            val prior=f.raw()
            assertEquals(RootScopeRelationResult.RootsIneligible,f.owner.record("a","b",RootScopeRelation.Disjoint,RootScopeProofKind.ProviderValidated,1))
            assertEquals(prior,f.raw())
        }
    }

    @Test fun oversizedBlobOrNulRootNamespaceIsIneligibleWithoutCoercion() = runBlocking {
        val cases=listOf("androidProfile=zeroblob(1)","providerAuthority=zeroblob(1)","treeDocumentId=zeroblob(1)",
            "androidProfile='${"p".repeat(257)}'","providerAuthority='${"a".repeat(257)}'","treeDocumentId='${"d".repeat(4097)}'",
            "treeDocumentId=char(65,0,66)")
        for(change in cases) fixture { f ->
            f.seed(); f.sql("UPDATE library_root SET $change WHERE rootId='a'")
            assertNull(f.owner.observe("a","b")); assertNull(f.current())
            assertEquals(RootScopeRelationResult.RootsIneligible,f.owner.record("a","b",RootScopeRelation.Disjoint,RootScopeProofKind.ProviderValidated,1))
        }
    }

    @Test fun malformedStoredScopeIsNotAnAbsentOrReplaceableSlot() = runBlocking {
        for(change in listOf("firstAndroidProfile=zeroblob(1)","secondProviderAuthority=zeroblob(1)",
            "firstTreeDocumentId='${"d".repeat(4097)}'","secondTreeDocumentId=char(65,0,66)","relation='${"r".repeat(33)}'")) fixture { f ->
            f.seed(); f.sql("UPDATE root_scope_relation SET $change"); val prior=f.raw()
            assertNull(f.owner.proof("a","b")); assertNull(f.current())
            for(expected in listOf(null,1L)) assertEquals(RootScopeRelationResult.ConstraintRefused,
                f.owner.record("a","b",RootScopeRelation.Disjoint,RootScopeProofKind.ProviderValidated,expected))
            assertEquals(prior,f.raw())
        }
    }

    @Test fun fractionalWriteReadbackRollsBackProofAndChangedRootsOnInsertAndUpdate() = runBlocking {
        for(existing in listOf(false,true)) for(mutation in listOf("UPDATE root_scope_relation SET proofRevision=1.5",
            "UPDATE root_scope_relation SET firstAvailabilityRevision=1.5",
            "UPDATE library_root SET availabilityRevision=1.5 WHERE rootId='a'")) fixture { f ->
            if(existing) f.seed()
            val prior=f.raw(); val roots=f.owner.observe("a","b")
            f.sql("CREATE TRIGGER fractional_proof AFTER ${if(existing) "UPDATE" else "INSERT"} ON root_scope_relation BEGIN $mutation; END")
            assertEquals(RootScopeRelationResult.ConstraintRefused,f.owner.record("a","b",RootScopeRelation.Disjoint,RootScopeProofKind.ProviderValidated,if(existing) 1 else null))
            assertEquals(prior,f.raw()); assertEquals(roots,f.owner.observe("a","b"))
        }
    }

    @Test fun invalidCallerIdsNeverReachProofOrRootLookup() = runBlocking {
        fixture { f ->
            for(id in listOf("a\u0000hidden","x".repeat(257),"\uD800"," ")) {
                assertNull(f.owner.observe(id,"b")); assertNull(f.owner.proof(id,"b"))
                assertEquals(RootScopeRelationResult.RootsIneligible,f.owner.record(id,"b",RootScopeRelation.Equal,RootScopeProofKind.ProviderValidated,null))
            }
            assertTrue(f.raw().isEmpty())
        }
    }

    @Test fun nullableAndEmptyScopesRemainDistinctAndValidStaleHistoryRemainsReadable() = runBlocking {
        fixture { f ->
            f.sql("UPDATE library_root SET androidProfile=NULL,providerAuthority='',treeDocumentId=NULL")
            val observed=requireNotNull(f.owner.observe("a","b"))
            assertNull(observed.first.descriptor.androidProfile); assertEquals("",observed.first.descriptor.providerAuthority)
            val proof=(f.owner.recordObserved(observed,RootScopeRelation.Unknown,RootScopeProofKind.Unsupported,null) as RootScopeRelationResult.Recorded).proof
            assertEquals(proof,f.owner.proof("b","a")); assertNotNull(f.current())
            f.sql("UPDATE library_root SET providerAuthority=NULL WHERE rootId='b'")
            assertEquals(proof,f.owner.proof("a","b")); assertNull(f.current())
            assertEquals(RootScopeRelationResult.ProofChanged(proof),f.owner.record("a","b",RootScopeRelation.Unknown,RootScopeProofKind.Unsupported,null))
        }
    }

    @Test fun maximumUnicodeFieldsCanonicalOrderAndExhaustedExactRetryRemainValid() = runBlocking {
        fixture { f ->
            val profile="\uD83D\uDE00".repeat(128); val tree="\uD83D\uDE00".repeat(2048)
            f.sql("UPDATE library_root SET androidProfile='$profile',providerAuthority='$profile',treeDocumentId='$tree'")
            f.seed(); assertNotNull(f.current())
            assertEquals(profile,f.owner.observe("b","a")?.first?.descriptor?.androidProfile)
            f.sql("UPDATE root_scope_relation SET proofRevision=${Long.MAX_VALUE}")
            val proof=requireNotNull(f.owner.proof("a","b"))
            assertEquals(RootScopeRelationResult.AlreadyRecorded(proof),f.owner.record("b","a",RootScopeRelation.Equal,RootScopeProofKind.ProviderValidated,null))
            assertEquals(RootScopeRelationResult.CapacityRefused,f.owner.record("a","b",RootScopeRelation.Disjoint,RootScopeProofKind.ProviderValidated,Long.MAX_VALUE))
            assertEquals(proof,f.owner.proof("b","a"))
        }
    }

    @Test fun nonBmpRootIdsKeepUtf16CanonicalDirectionDespiteSqlOrdering() = runBlocking {
        fixture { f ->
            val first="\uD800\uDC00"; val second="\uE000"
            f.sql("INSERT INTO library_root VALUES ('$first',NULL,'content://fixture/tree/first','available',1,'profile','fixture','first')")
            f.sql("INSERT INTO library_root VALUES ('$second',NULL,'content://fixture/tree/second','available',1,'profile','fixture','second')")
            val result=f.owner.record(second,first,RootScopeRelation.SecondContainsFirst,RootScopeProofKind.ProviderValidated,null) as RootScopeRelationResult.Recorded
            assertEquals(first,result.proof.firstRootId); assertEquals(second,result.proof.secondRootId)
            assertEquals(RootScopeRelation.FirstContainsSecond,result.proof.relation)
            assertEquals(result.proof,f.owner.proof(second,first))
            assertEquals(first,f.owner.observe(second,first)?.first?.rootId)
        }
    }

    private class Fixture(val store: DurableStore, val owner: RootScopeRelations) {
        suspend fun sql(sql: String) { store.assetTransaction { execSQL(sql) } }
        suspend fun seed() { assertTrue(owner.record("a","b",RootScopeRelation.Equal,RootScopeProofKind.ProviderValidated,null) is RootScopeRelationResult.Recorded) }
        suspend fun current()=store.assetTransaction { RootScopeRelationTransactions.currentProof(this,"a","b") }
        suspend fun raw()=store.assetTransaction {
            val columns=listOf("firstRootId","secondRootId","firstAvailabilityRevision","secondAvailabilityRevision","firstAndroidProfile","secondAndroidProfile",
                "firstProviderAuthority","secondProviderAuthority","firstTreeDocumentId","secondTreeDocumentId","relation","proofKind","proofRevision")
            usePrepared("SELECT ${columns.joinToString(",") { "typeof($it)||':'||hex(CAST($it AS BLOB))" }} FROM root_scope_relation ORDER BY firstRootId,secondRootId") {
                buildList { while(it.step()) add(columns.indices.map(it::getText)) }
            }
        }
    }
    private suspend fun fixture(test: suspend (Fixture) -> Unit) {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="persistence-test-proof-read-${UUID.randomUUID()}.db"; val store=DurableStore.open(context,name)
        try {
            store.assetTransaction { for(id in listOf("a","b")) execSQL("INSERT INTO library_root VALUES ('$id',NULL,'content://fixture/tree/$id','available',1,'profile','fixture','$id')") }
            test(Fixture(store,store.rootScopeRelations()))
        } finally { store.close(); deleteTestDatabase(context,name) }
    }
}
