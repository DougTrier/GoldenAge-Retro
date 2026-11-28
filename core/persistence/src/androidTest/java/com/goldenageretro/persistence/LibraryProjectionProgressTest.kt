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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Actual prepared sources, bounded staging and injected rollback failures; no raw fixture claims publication. */
@RunWith(AndroidJUnit4::class)
class LibraryProjectionProgressTest {
    @Test fun emptyAndBoundaryRootPagesKeepTheHeadUnpublished() = runBlocking {
        for(count in listOf(0,128,129)) withLibraryScanFixture { f ->
            f.includeDescriptor=false; f.roots(count)
            val action=if(count==0) {
                // A previously initialized scanner with no remaining roots; observing never repairs missing allocation state.
                f.store.assetTransaction { ScanAdmissionSequence.next(this) }
                val membership=ScanActionMembership.forStore(f.store)
                var a=(membership.begin(UUID.randomUUID()) as ScanActionMembershipResult.Found).action
                while(a.phase=="collecting") a=(membership.captureNext(a.actionId,a.revision) as ScanActionMembershipResult.Found).action
                a=(ScanActionProgress.forStore(f.store).barrier(a.actionId,a.revision) as ScanActionProgressResult.Barrier).action
                val work=LibraryPreparationCoordinator.forStore(f.store,noProof())
                try { assertEquals(LibraryScanStatus.PreparationFinished,work.run(a)) } finally { work.close() }
                a.actionId
            } else prepare(f)
            val progress=LibraryProjectionProgress.forStore(f.store)
            val source=sourceEpoch(f)
            var s=found(progress.begin(action))
            s=found(progress.advance(id(s),s.buildRevision))
            assertEquals(minOf(count,128).toLong(),s.rootCount)
            assertEquals(if(count>128) "roots" else "inputs",s.phase)
            if(count>128) s=found(progress.advance(id(s),s.buildRevision))
            assertEquals(count.toLong(),s.rootCount)
            repeat(count+1) { s=found(progress.advance(id(s),s.buildRevision)) }
            assertEquals("entries",s.phase); assertEquals(0L,s.inputCount)
            repeat(count+1) { s=found(progress.advance(id(s),s.buildRevision)) }
            assertEquals("coverage",s.phase)
            s=found(progress.advance(id(s),s.buildRevision)); assertEquals("suppress",s.phase)
            s=found(progress.advance(id(s),s.buildRevision)); assertEquals("retained",s.phase)
            assertEquals(source,sourceEpoch(f)); assertEquals(count.toLong(),f.count("library_projection_root"))
            assertUnpublished(f); progress.close()
        }
    }

    @Test fun inputLookaheadResumesWithoutSkippingDirectoryOrBoundObservations() = runBlocking {
        for(count in listOf(64,65)) withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.folderDepth=count-2; f.roots(1)
            val action=prepare(f); val p=LibraryProjectionProgress.forStore(f.store)
            val initial=found(p.begin(action)); var s=found(p.advance(id(initial),initial.buildRevision))
            s=found(p.advance(id(s),s.buildRevision))
            assertEquals(64L,s.inputCount)
            assertEquals(count==65,s.afterDocumentId!=null)
            assertEquals(64L,f.count("library_projection_input"))
            val reopened=LibraryProjectionProgress.forStore(f.store)
            assertEquals(LibraryProjectionResult.Found(s),reopened.begin(action))
            if(count==65) s=found(reopened.advance(id(s),s.buildRevision))
            assertEquals(count.toLong(),s.inputCount); assertEquals((count-2).toLong(),s.processedCount)
            s=found(reopened.advance(id(s),s.buildRevision))
            assertEquals("entries",s.phase); assertEquals(0L,s.processedCount)
            assertEquals(2L,f.count("library_projection_input","kind='bound'")); assertUnpublished(f)
            p.close(); reopened.close()
        }
    }

    @Test fun unresolvedOwnershipRemainsSeparateReviewObservations() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.overlap=true; f.roots(2)
            val action=prepare(f,RootScopeProofVerifier { _, _ -> RootScopeRelation.Unknown to RootScopeProofKind.Unsupported })
            val p=LibraryProjectionProgress.forStore(f.store)
            var s=found(p.begin(action))
            repeat(4) { s=found(p.advance(id(s),s.buildRevision)) }
            assertEquals("entries",s.phase); assertEquals(5L,s.inputCount); assertEquals(4L,s.reviewCount)
            assertEquals(0L,f.count("library_projection_input","gameId IS NOT NULL")); assertUnpublished(f); p.close()
        }
    }

    @Test fun explicitRestartAbandonsAndRetainsStagedRowsAtomically() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.roots(1); val action=prepare(f)
            val p=LibraryProjectionProgress.forStore(f.store)
            var old=found(p.begin(action)); old=found(p.advance(id(old),old.buildRevision)); old=found(p.advance(id(old),old.buildRevision))
            f.store.assetTransaction { execSQL("UPDATE library_projection_input SET kind=kind") }
            assertEquals(LibraryProjectionResult.Changed,p.begin(action))
            assertEquals(LibraryProjectionResult.Changed,p.restart(action,id(old),old.buildRevision+1))
            val fresh=found(p.restart(action,id(old),old.buildRevision))
            assertNotEquals(old.buildId,fresh.buildId); assertEquals("roots",fresh.phase); assertEquals(0L,fresh.inputCount)
            val history=found(p.inspect(id(old)))
            assertEquals("abandoned",history.phase); assertNull(history.activeSlot)
            assertEquals(2L,f.count("library_projection_input")); assertEquals(1L,f.count("library_projection_root"))
            assertEquals(LibraryProjectionResult.Changed,p.advance(id(old),history.buildRevision))
            assertEquals(LibraryProjectionResult.Found(fresh),p.begin(action)); assertUnpublished(f); p.close()
        }
    }

    @Test fun restartFailureRollsBackAbandonAndNewBuildTogether() = runBlocking {
        for(point in listOf("abandoned","state","commit")) withLibraryScanFixture { f ->
            f.roots(1); val action=prepare(f); val p=LibraryProjectionProgress.forStore(f.store); val old=found(p.begin(action))
            val output=outputEpoch(f)
            val faulty=LibraryProjectionProgress.forTesting(f.store) { db,cut ->
                if(cut==point) db.execSQL("UPDATE library_projection_build SET rootCount=rootCount+1 WHERE activeSlot IS NULL")
            }
            assertFalse(faulty.restart(action,id(old),old.buildRevision) is LibraryProjectionResult.Found)
            assertEquals(LibraryProjectionResult.Found(old),p.inspect(id(old))); assertEquals(1L,f.count("library_projection_build"))
            assertEquals(output,outputEpoch(f)); faulty.close(); p.close()
        }
    }

    @Test fun beginRejectsFalseAcknowledgmentsAndAllTransactionalCuts() = runBlocking {
        for(point in listOf("validated","state","commit")) withLibraryScanFixture { f ->
            f.roots(1); val action=prepare(f); val source=sourceEpoch(f); val output=outputEpoch(f)
            val p=LibraryProjectionProgress.forTesting(f.store) { db,cut -> if(cut==point) {
                db.execSQL("UPDATE scan_observation SET displayName=displayName")
            } }
            assertFalse(p.begin(action) is LibraryProjectionResult.Found)
            assertEquals(0L,f.count("library_projection_build")); assertEquals(source,sourceEpoch(f)); assertEquals(output,outputEpoch(f)); p.close()
        }
        withLibraryScanFixture { f ->
            f.roots(1); val action=prepare(f)
            f.store.assetTransaction { execSQL("CREATE TEMP TRIGGER ignore_projection BEFORE INSERT ON library_projection_build BEGIN SELECT RAISE(IGNORE); END") }
            val p=LibraryProjectionProgress.forStore(f.store)
            assertEquals(LibraryProjectionResult.ConstraintRefused,p.begin(action)); assertEquals(0L,f.count("library_projection_build")); p.close()
        }
    }

    @Test fun rootAndInputWritesRollbackOnIgnoredAlteredOrExtraWrites() = runBlocking {
        for(kind in listOf("root","input")) for(fault in listOf("ignore","alter","extra")) withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.roots(1); val action=prepare(f); val p=LibraryProjectionProgress.forStore(f.store)
            var old=found(p.begin(action))
            if(kind=="input") old=found(p.advance(id(old),old.buildRevision))
            val output=outputEpoch(f)
            val table="library_projection_$kind"
            if(fault=="ignore") f.store.assetTransaction { execSQL("CREATE TEMP TRIGGER ignore_page BEFORE INSERT ON $table BEGIN SELECT RAISE(IGNORE); END") }
            val faulty=LibraryProjectionProgress.forTesting(f.store) { db,cut ->
                if(cut==kind && fault!="ignore") {
                    if(fault=="extra") db.execSQL("UPDATE library_projection_build SET rootCount=rootCount")
                    else db.execSQL(if(kind=="root") "UPDATE library_projection_root SET availability='denied'" else "UPDATE library_projection_input SET receiptRevision=receiptRevision+1")
                }
            }
            assertFalse(faulty.advance(id(old),old.buildRevision) is LibraryProjectionResult.Found)
            assertEquals(LibraryProjectionResult.Found(old),p.inspect(id(old)))
            assertEquals(0L,f.count(table)); assertEquals(output,outputEpoch(f)); assertUnpublished(f)
            faulty.close(); p.close()
        }
    }

    @Test fun changedSourcePreparationAllocatorOrOutputCannotResume() = runBlocking {
        val mutations=listOf("UPDATE scan_observation SET flags=1","UPDATE library_preparation SET preparationRevision=preparationRevision+1",
            "UPDATE scan_admission_meta SET nextSequence=nextSequence+1","UPDATE library_projection_build SET rootCount=rootCount")
        for(sql in mutations) withLibraryScanFixture { f ->
            f.roots(1); val action=prepare(f); val p=LibraryProjectionProgress.forStore(f.store); val old=found(p.begin(action))
            f.store.assetTransaction { execSQL(sql) }
            assertEquals(LibraryProjectionResult.Changed,p.advance(id(old),old.buildRevision))
            assertEquals(0L,f.count("library_projection_root")); assertUnpublished(f); p.close()
        }
    }

    @Test fun typedHistoricalReadsRefuseMalformedStateAndBlobKeys() = runBlocking {
        val mutations=listOf("buildRevision=1.5","rootCount=-1","ownerGeneration=zeroblob(36)","activeSlot=2",
            "afterDocumentId='skip'","phase='unknown'","priorHeadRevision=1","buildId=CAST(buildId AS BLOB)","phase=zeroblob(1000000)")
        for(change in mutations) withLibraryScanFixture { f ->
            f.roots(1); val action=prepare(f); val p=LibraryProjectionProgress.forStore(f.store); val old=found(p.begin(action))
            f.store.assetTransaction { execSQL("UPDATE library_projection_build SET $change") }
            assertEquals(change,LibraryProjectionResult.Ineligible,p.inspect(id(old))); assertUnpublished(f); p.close()
        }
    }

    @Test fun preparationOmissionsAndMixedAttemptsAreNeverAcceptedAsFullCoverage() = runBlocking {
        for(change in listOf("DELETE FROM library_preparation_item WHERE documentId LIKE '%-bin'",
            "UPDATE library_preparation_item SET attemptId='00000000-0000-0000-0000-000000000001'",
            "UPDATE library_preparation_item SET kind='directory',gameId=NULL,ownerRootId=NULL")) withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.roots(1); val action=prepare(f)
            // Controlled damaged preparation with a current clock: test semantic pairing beyond epoch inequality.
            f.store.assetTransaction {
                execSQL(change)
                val epoch=requireNotNull(ProjectionEvidenceEpoch.current(this))
                execSQL("UPDATE library_preparation SET evidenceRevision=${epoch+1}")
            }
            val p=LibraryProjectionProgress.forStore(f.store); var s=found(p.begin(action)); s=found(p.advance(id(s),s.buildRevision))
            assertEquals(LibraryProjectionResult.Ineligible,p.advance(id(s),s.buildRevision))
            assertEquals(0L,f.count("library_projection_input")); p.close()
        }
    }

    @Test fun deniedOrExpiredGrowthLeavesProgressAndClocksUnchanged() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); val action=prepare(f); var estimate=0L
            val denied=LibraryProjectionProgress.forTesting(f.store,ReconciliationGrowthBudget({ estimate=it; false }))
            assertEquals(LibraryProjectionResult.CapacityRefused,denied.begin(action)); assertEquals(17_825_792L,estimate)
            assertEquals(0L,f.count("library_projection_build")); denied.close()
            var now=0L
            val expired=LibraryProjectionProgress.forTesting(f.store,ReconciliationGrowthBudget({ true },{ now })) { _,cut ->
                if(cut=="commit") now=30_000_000_001L
            }
            assertEquals(LibraryProjectionResult.CapacityRefused,expired.begin(action)); assertEquals(0L,outputEpoch(f)); expired.close()
            val p=LibraryProjectionProgress.forStore(f.store); val s=found(p.begin(action))
            val readonly=LibraryProjectionProgress.forTesting(f.store,ReconciliationGrowthBudget({ false }))
            assertEquals(LibraryProjectionResult.Found(s),readonly.begin(action)); readonly.close(); p.close()
        }
    }

    @Test fun closeAndParentCancellationRollbackInsideTheWriterAndBusyIsExplicit() = runBlocking {
        for(cancel in listOf(false,true)) withLibraryScanFixture { f ->
            f.roots(1); val action=prepare(f); val entered=CompletableDeferred<Unit>(); val release=CompletableDeferred<Unit>()
            val p=LibraryProjectionProgress.forTesting(f.store) { _,point -> if(point=="state") { entered.complete(Unit); release.await() } }
            coroutineScope {
                val running=async(Dispatchers.IO) { p.begin(action) }
                entered.await()
                assertEquals(LibraryProjectionResult.Busy,p.begin(action))
                if(cancel) running.cancel() else p.close()
                release.complete(Unit); running.join()
                if(!cancel) assertEquals(LibraryProjectionResult.Cancelled,running.await())
            }
            assertEquals(0L,f.count("library_projection_build")); assertEquals(0L,outputEpoch(f)); p.close()
            assertEquals(LibraryProjectionResult.Closed,p.begin(action))
        }
    }

    @Test fun durableReopenResumesTheExactPrivatePageWithoutProviderWork() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.folderDepth=63; f.roots(1); val action=prepare(f)
            val p=LibraryProjectionProgress.forStore(f.store); var s=found(p.begin(action))
            repeat(2) { s=found(p.advance(id(s),s.buildRevision)) }
            assertEquals(64L,s.inputCount); val queries=f.queries.get(); p.close(); f.store.close()
            val reopened=DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext,f.name)
            try {
                val resumed=LibraryProjectionProgress.forStore(reopened)
                assertEquals(LibraryProjectionResult.Found(s),resumed.inspect(id(s)))
                assertEquals(LibraryProjectionResult.Found(s),resumed.begin(action))
                s=found(resumed.advance(id(s),s.buildRevision)); assertEquals(65L,s.inputCount)
                s=found(resumed.advance(id(s),s.buildRevision)); assertEquals("entries",s.phase)
                assertEquals(queries,f.queries.get()); resumed.close()
            } finally { reopened.close() }
        }
    }

    @Test fun exhaustedOutputClockAndBuildRevisionNeverWrapOrWrite() = runBlocking {
        for(exhaustOutput in listOf(false,true)) withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.roots(1); val action=prepare(f)
            val p=LibraryProjectionProgress.forStore(f.store); val initial=found(p.begin(action))
            f.store.assetTransaction {
                val guard=usePrepared("SELECT sql FROM sqlite_master WHERE name='library_projection_clock_guard_update'") {
                    check(it.step()); it.getText(0)
                }
                execSQL("DROP TRIGGER library_projection_clock_guard_update")
                if(exhaustOutput) {
                    execSQL("UPDATE library_projection_epoch SET revision=${Long.MAX_VALUE-2}")
                    execSQL("UPDATE library_projection_build SET outputRevision=${Long.MAX_VALUE-1}")
                } else {
                    val epoch=requireNotNull(LibraryProjectionEpoch.current(this) ?: usePrepared("SELECT revision FROM library_projection_epoch") {
                        check(it.step()); it.getLong(0)
                    })
                    execSQL("UPDATE library_projection_build SET buildRevision=${Long.MAX_VALUE},outputRevision=${epoch+1}")
                }
                execSQL(guard)
            }
            val saved=found(p.inspect(id(initial))); val output=outputEpoch(f)
            assertEquals(LibraryProjectionResult.CapacityRefused,p.advance(id(saved),saved.buildRevision))
            assertEquals(LibraryProjectionResult.Found(saved),p.inspect(id(saved))); assertEquals(output,outputEpoch(f))
            assertEquals(0L,f.count("library_projection_root")); p.close()
        }
    }

    @Test fun concurrentWritersShareOneActiveBuildAndRejectOldRevision() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.roots(1); val action=prepare(f)
            val a=LibraryProjectionProgress.forStore(f.store); val b=LibraryProjectionProgress.forStore(f.store)
            coroutineScope {
                val first=async(Dispatchers.IO) { a.begin(action) }; val second=async(Dispatchers.IO) { b.begin(action) }
                val s=found(first.await()); assertEquals(LibraryProjectionResult.Found(s),second.await())
                val x=async(Dispatchers.IO) { a.advance(id(s),s.buildRevision) }
                val y=async(Dispatchers.IO) { b.advance(id(s),s.buildRevision) }
                val results=listOf(x.await(),y.await())
                assertEquals(1,results.count { it is LibraryProjectionResult.Found })
                assertEquals(1,results.count { it==LibraryProjectionResult.Changed })
            }
            assertEquals(1L,f.count("library_projection_build")); assertEquals(1L,f.count("library_projection_root"))
            assertUnpublished(f); a.close(); b.close()
        }
    }

    private fun id(s: LibraryProjectionBuildRow)=UUID.fromString(s.buildId)
    private fun found(result: LibraryProjectionResult): LibraryProjectionBuildRow {
        assertTrue("Expected current progress, got $result",result is LibraryProjectionResult.Found)
        return (result as LibraryProjectionResult.Found).state
    }
    private fun noProof()=RootScopeProofVerifier { _, _ -> error("Unexpected provider work") }
    private suspend fun prepare(f: LibraryScanFixture, verifier: RootScopeProofVerifier = noProof()): UUID {
        assertEquals(LibraryScanStatus.PreparationFinished,f.controller(preparation={ LibraryPreparationCoordinator.forStore(f.store,verifier) }).scanGames())
        return (ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action.actionId
    }
    private suspend fun sourceEpoch(f: LibraryScanFixture)=f.store.assetTransaction { requireNotNull(ProjectionEvidenceEpoch.current(this)) }
    private suspend fun outputEpoch(f: LibraryScanFixture)=f.store.assetTransaction { requireNotNull(LibraryProjectionEpoch.current(this)) }
    private suspend fun assertUnpublished(f: LibraryScanFixture) {
        for(table in listOf("entry","coverage","count","head")) assertEquals(0L,f.count("library_projection_$table"))
    }
}
