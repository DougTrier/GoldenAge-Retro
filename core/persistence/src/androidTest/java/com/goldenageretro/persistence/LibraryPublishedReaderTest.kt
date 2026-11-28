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
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Actual published snapshots: paging never substitutes current scan authority or a missing-row fallback. */
@RunWith(AndroidJUnit4::class)
class LibraryPublishedReaderTest {
    @Test fun missingAndPublishedEmptyLibrariesAreDifferentAndReadOnly() = runBlocking {
        withLibraryScanFixture { f ->
            val missing=LibraryPublishedReader.forStore(f.store)
            val settings=f.store.snapshot(); val before=clocks(f)
            assertEquals(LibraryPublishedResult.NoSnapshot,missing.begin())
            assertEquals(before,clocks(f)); assertEquals(settings,f.store.snapshot())
            assertEquals(LibraryPublishedResult.Closed,missing.begin())
            f.includeDescriptor=false; f.roots(1); val state=publish(f)
            val reader=LibraryPublishedReader.forStore(f.store); val clock=clocks(f)
            val page=found(reader.begin())
            assertEquals(state.buildId,page.snapshot.buildId.toString())
            assertEquals(0L,page.snapshot.all.entryCount); assertEquals(0,page.scannedEntries)
            assertTrue(page.entries.isEmpty()); assertNull(page.nextToken); assertNull(page.lastScannedGameId)
            assertEquals(clock,clocks(f)); assertEquals(LibraryPublishedResult.Closed,reader.begin())
        }
    }

    @Test fun realLegacyAndSelectedSnapshotsKeepTheirOriginalEvidenceAndCounts() = runBlocking {
        for(version in listOf(1L,2L)) withLibraryScanFixture { f ->
            f.roots(1); val state=publish(f,version); val reader=LibraryPublishedReader.forStore(f.store)
            val before=clocks(f); val page=found(reader.begin())
            assertEquals(version,page.snapshot.projectionVersion); assertEquals(1L,page.snapshot.all.entryCount)
            assertEquals(1,page.entries.size); assertEquals(2,page.scannedEntries)
            assertNotNull(page.lastScannedGameId)
            assertEquals(state.buildId,page.entries.single().base.buildId)
            assertEquals("root-0-entry",page.entries.single().base.documentId)
            assertEquals(page.entries.map { it.base.gameId },page.cards.map { it.entry.base.gameId })
            assertEquals("game.m3u",page.cards.single().sourceDisplayName)
            assertEquals(version==1L,page.entries.single().selection==null)
            assertEquals(before,clocks(f))
        }
    }

    @Test fun emptySourceNameStaysUnknownAndIsNotReplacedByAnOpaqueId() = runBlocking {
        withLibraryScanFixture { f ->
            f.entryDisplayName=""
            f.roots(1); publish(f)
            val reader=LibraryPublishedReader.forStore(f.store)
            val page=found(reader.begin())
            assertTrue(page.cards.any { it.sourceDisplayName=="" })
            assertEquals(page.entries.size,page.cards.size)
        }
    }

    @Test fun malformedHistoricalDisplayNameInvalidatesThePinnedPage() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); publish(f)
            f.store.assetTransaction {
                execSQL("UPDATE scan_observation SET displayName=x'FF' WHERE documentId='root-0-entry'")
            }
            val reader=LibraryPublishedReader.forStore(f.store)
            assertEquals(LibraryPublishedResult.InvalidSnapshot,reader.begin())
        }
    }

    @Test fun replacementBetweenPagesNeverMixesCountsOrRows() = runBlocking {
        for(version in listOf(1L,2L)) withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=40; f.roots(1); val old=publish(f,version)
            val reader=LibraryPublishedReader.forStore(f.store); val first=found(reader.begin())
            assertNotNull(first.nextToken); assertEquals(41L,first.snapshot.all.entryCount)
            f.extraOrdinaryDocuments=42; val replacement=publish(f)
            assertNotEquals(old.buildId,replacement.buildId)
            val pages=allPages(reader,first); val rows=pages.flatMap { it.entries }
            assertEquals(41,rows.size); assertEquals(41,rows.map { it.base.gameId }.toSet().size)
            assertTrue(pages.all { it.snapshot==first.snapshot })
            assertTrue(rows.all { it.base.buildId==old.buildId })
            assertTrue(pages.all { it.cards.size==it.entries.size })
            assertTrue(pages.all { it.scannedEntries>0 && it.lastScannedGameId!=null })
            assertTrue(pages.zipWithNext().all { (left,right) -> left.lastScannedGameId!!<right.lastScannedGameId!! })
            val fresh=LibraryPublishedReader.forStore(f.store); val freshPages=allPages(fresh,found(fresh.begin()))
            assertEquals(43,freshPages.sumOf { it.entries.size })
            assertEquals(replacement.buildId,freshPages.first().snapshot.buildId.toString())
        }
    }

    @Test fun liveSourceChangesDoNotInvalidatePublishedRows() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=40; f.roots(1); publish(f)
            val reader=LibraryPublishedReader.forStore(f.store); val first=found(reader.begin())
            f.store.assetTransaction { execSQL("UPDATE library_root SET availabilityRevision=availabilityRevision+1") }
            val before=clocks(f); val pages=allPages(reader,first)
            assertEquals(41,pages.sumOf { it.entries.size }); assertEquals(before,clocks(f))
        }
    }

    @Test fun retainedUnavailableGroupExposesLastKnownOriginWithoutLosingItsCard() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); val old=publish(f); f.omittedDocumentIds=setOf("root-0-bin")
            val replacement=publish(f); val reader=LibraryPublishedReader.forStore(f.store)
            val page=found(reader.begin()); val row=page.entries.single()
            assertEquals("game.m3u",page.cards.single().sourceDisplayName)
            assertEquals(row.base.gameId,page.cards.single().entry.base.gameId)
            assertEquals(replacement.buildId,page.snapshot.buildId.toString())
            assertEquals(old.buildId,row.base.buildId); assertEquals("retained",row.selection?.mode)
            assertEquals("review",row.disposition); assertEquals(1L,row.unavailable)
            assertEquals(1L,page.snapshot.all.entryCount); assertEquals(1L,page.snapshot.all.unavailableCount)
        }
    }

    @Test fun rawPageBoundariesAndSuppressedOnlyPagesStayBounded() = runBlocking {
        for(extra in listOf(30,31)) withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=extra; f.roots(1); publish(f)
            val reader=LibraryPublishedReader.forStore(f.store); val first=found(reader.begin())
            assertEquals(32,first.scannedEntries); assertEquals(extra==31,first.nextToken!=null)
            val pages=allPages(reader,first)
            assertEquals(extra+2,pages.sumOf { it.scannedEntries }); assertEquals(extra+1,pages.sumOf { it.entries.size })
        }
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=63
            f.data=(listOf("game.bin")+(0..62).map { "extra-$it.rom" }).joinToString("\n",postfix="\n").toByteArray()
            f.roots(1); publish(f)
            val reader=LibraryPublishedReader.forStore(f.store); val pages=allPages(reader,found(reader.begin()))
            assertEquals(3,pages.size); assertEquals(65,pages.sumOf { it.scannedEntries })
            assertEquals(1,pages.sumOf { it.entries.size })
            assertTrue(pages.any { it.entries.isEmpty() && it.nextToken!=null })
            assertTrue(pages.all { it.scannedEntries<=32 })
        }
    }

    @Test fun foreignAndReplayedTokensCannotSkipOrConsumeTheValidCursor() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=64; f.roots(1); publish(f)
            val a=LibraryPublishedReader.forStore(f.store); val b=LibraryPublishedReader.forStore(f.store)
            val first=found(a.begin()); val other=found(b.begin())
            assertEquals(LibraryPublishedResult.Changed,a.next(requireNotNull(other.nextToken)))
            val second=found(a.next(requireNotNull(first.nextToken)))
            assertEquals(LibraryPublishedResult.Changed,a.next(requireNotNull(first.nextToken)))
            val last=found(a.next(requireNotNull(second.nextToken)))
            assertNull(last.nextToken); assertEquals(66,first.scannedEntries+second.scannedEntries+last.scannedEntries)
            assertEquals(LibraryPublishedResult.Closed,a.next(UUID.randomUUID())); b.close()
        }
    }

    @Test fun busyCloseAndCallerCancellationCannotAcknowledgeLatePages() = runBlocking {
        for(cancel in listOf(false,true)) withLibraryScanFixture { f ->
            f.roots(1); publish(f)
            val entered=CompletableDeferred<Unit>(); val release=CompletableDeferred<Unit>()
            val reader=LibraryPublishedReader.forTesting(f.store,beforeRead={ entered.complete(Unit); release.await() })
            val outcome=AtomicReference<LibraryPublishedResult>(); val before=clocks(f)
            val work=async { outcome.set(reader.begin()) }; entered.await()
            assertEquals(LibraryPublishedResult.Busy,reader.begin())
            assertEquals(LibraryPublishedResult.Busy,reader.next(UUID.randomUUID()))
            if(cancel) work.cancel() else reader.close()
            release.complete(Unit); work.join()
            assertEquals(LibraryPublishedResult.Cancelled,outcome.get())
            assertEquals(LibraryPublishedResult.Closed,reader.begin()); assertEquals(before,clocks(f))
        }
    }

    @Test fun closeAndUnexpectedWritesInsideReadRollbackWithoutAcknowledgment() = runBlocking {
        for(fault in listOf("close","count","source","generation")) withLibraryScanFixture { f ->
            f.roots(1); publish(f); val before=clocks(f); val settings=f.store.snapshot()
            lateinit var reader: LibraryPublishedReader
            reader=LibraryPublishedReader.forTesting(f.store,checkpoint={ db ->
                when(fault) {
                    "close" -> reader.close()
                    "count" -> db.execSQL("UPDATE library_projection_count SET unclassifiedCount=0 WHERE scopeKind='all'")
                    "source" -> db.execSQL("UPDATE scan_observation SET sizeBytes=sizeBytes+1")
                    else -> db.execSQL("UPDATE store_meta SET generation='${UUID.randomUUID()}'")
                }
            })
            val expected=when(fault) {
                "close" -> LibraryPublishedResult.Cancelled
                "generation" -> LibraryPublishedResult.StoreChanged
                else -> LibraryPublishedResult.InvalidSnapshot
            }
            assertEquals(expected,reader.begin()); assertEquals(before,clocks(f)); assertEquals(settings,f.store.snapshot())
            assertEquals(1L,found(LibraryPublishedReader.forStore(f.store).begin()).snapshot.all.unclassifiedCount)
        }
    }

    @Test fun corruptOrMissingSelectedRowsNeverFallbackToBaseEntries() = runBlocking {
        for(sql in listOf(
            "DELETE FROM library_projection_selection WHERE gameId=(SELECT MIN(gameId) FROM library_projection_selection)",
            "UPDATE library_projection_selection SET mode=CAST(mode AS BLOB)",
            "UPDATE library_projection_selection SET pending=1",
            "UPDATE library_projection_build SET projectionVersion=3",
            "DELETE FROM library_projection_count WHERE scopeKind='all'",
            "DELETE FROM library_projection_count WHERE scopeKind='review'",
            "UPDATE library_projection_count SET entryCount=entryCount+1 WHERE scopeKind='all'",
            "UPDATE library_projection_head SET sourceKind=CAST(sourceKind AS BLOB)"
        )) withLibraryScanFixture { f ->
            f.entryDisplayName="game.rom"; f.roots(1); publish(f)
            f.store.assetTransaction { execSQL(sql) }
            assertEquals(sql,LibraryPublishedResult.InvalidSnapshot,LibraryPublishedReader.forStore(f.store).begin())
        }
    }

    @Test fun mutatedPinnedAggregateAndReplacedStoreAreExplicitFailures() = runBlocking {
        for(generation in listOf(false,true)) withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=40; f.roots(1); publish(f)
            val reader=LibraryPublishedReader.forStore(f.store); val first=found(reader.begin())
            f.store.assetTransaction { execSQL(if(generation) "UPDATE store_meta SET generation='${UUID.randomUUID()}'"
                else "UPDATE library_projection_count SET unclassifiedCount=unclassifiedCount-1 WHERE scopeKind='all'") }
            assertEquals(if(generation) LibraryPublishedResult.StoreChanged else LibraryPublishedResult.InvalidSnapshot,
                reader.next(requireNotNull(first.nextToken)))
        }
    }

    @Test fun reopenedStorePinsDurableHeadWithoutResumingAnOldInMemoryCursor() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=40; f.roots(1); publish(f)
            val reader=LibraryPublishedReader.forStore(f.store); val first=found(reader.begin())
            reader.close(); f.store.close()
            val reopened=DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext,f.name)
            try {
                val next=LibraryPublishedReader.forStore(reopened); val initial=found(next.begin())
                assertEquals(first.snapshot,initial.snapshot)
                assertEquals(LibraryPublishedResult.Changed,next.next(requireNotNull(first.nextToken)))
                assertEquals(41,allPages(next,initial).sumOf { it.entries.size })
                assertEquals(LibraryPublishedResult.Closed,reader.next(requireNotNull(first.nextToken)))
            } finally { reopened.close() }
        }
    }

    @Test fun ioFailureCannotBecomeNoSnapshotOrAnEmptyPage() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); publish(f); val before=clocks(f)
            val reader=LibraryPublishedReader.forTesting(f.store,beforeRead={ throw IOException("injected") })
            assertEquals(LibraryPublishedResult.Unavailable,reader.begin()); assertEquals(before,clocks(f))
        }
    }

    @Test fun bothFormatsRequireOriginalBoundInputs() = runBlocking {
        for(version in listOf(1L,2L)) withLibraryScanFixture { f ->
            f.roots(1); publish(f,version)
            f.store.assetTransaction { execSQL("UPDATE library_projection_input SET kind='directory',gameId=NULL,ownerRootId=NULL,reason=NULL") }
            assertEquals(LibraryPublishedResult.InvalidSnapshot,LibraryPublishedReader.forStore(f.store).begin())
        }
    }

    @Test fun legacySuppressionRequiresActualQualifiedCoverage() = runBlocking {
        for(sql in listOf("DELETE FROM library_projection_coverage", "UPDATE library_projection_coverage SET qualified=0"))
            withLibraryScanFixture { f ->
                f.roots(1); publish(f,1)
                f.store.assetTransaction { execSQL(sql) }
                assertEquals(LibraryPublishedResult.InvalidSnapshot,LibraryPublishedReader.forStore(f.store).begin())
            }
    }

    @Test fun callerCancellationWhileTransactionIsHeldCannotReleaseAnAcknowledgedPage() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1); publish(f); val before=clocks(f)
            val entered=CompletableDeferred<Unit>(); val release=CompletableDeferred<Unit>()
            val reader=LibraryPublishedReader.forTesting(f.store,checkpoint={ entered.complete(Unit); release.await() })
            val outcome=AtomicReference<LibraryPublishedResult>()
            val work=async { outcome.set(reader.begin()) }; entered.await()
            work.cancel()
            assertFalse(work.isCompleted)
            assertEquals(LibraryPublishedResult.Busy,reader.begin())
            release.complete(Unit); work.join()
            assertEquals(LibraryPublishedResult.Cancelled,outcome.get())
            assertEquals(before,clocks(f)); assertEquals(LibraryPublishedResult.Closed,reader.begin())
        }
    }

    private fun found(result: LibraryPublishedResult): LibraryPublishedResult.Page {
        assertTrue("Expected page: $result",result is LibraryPublishedResult.Page)
        return result as LibraryPublishedResult.Page
    }
    private suspend fun allPages(reader: LibraryPublishedReader, initial: LibraryPublishedResult.Page): List<LibraryPublishedResult.Page> {
        val pages=mutableListOf(initial); var page=initial
        repeat(100) {
            val token=page.nextToken ?: return pages
            page=found(reader.next(token)); pages+=page
        }
        error("Reader did not exhaust fixture")
    }
    private suspend fun publish(f: LibraryScanFixture, version: Long=2): LibraryProjectionBuildRow {
        val verifier=RootScopeProofVerifier { _,_ -> error("Single-root fixture has no peer") }
        assertEquals(LibraryScanStatus.PreparationFinished,
            f.controller(preparation={ LibraryPreparationCoordinator.forStore(f.store,verifier) }).scanGames())
        val action=(ScanActionMembership.forStore(f.store).active() as ScanActionMembershipResult.Found).action
        val writer=LibraryProjectionProgress.forTesting(f.store,projectionVersion=version)
        try {
            var result=writer.begin(action.actionId)
            repeat(1000) {
                assertTrue("Expected writer progress: $result",result is LibraryProjectionResult.Found)
                val state=(result as LibraryProjectionResult.Found).state
                if(state.phase=="published") return state
                result=writer.advance(UUID.fromString(state.buildId),state.buildRevision)
            }
            error("Publication did not finish")
        } finally { writer.close() }
    }
    private suspend fun clocks(f: LibraryScanFixture)=f.store.assetTransaction {
        ProjectionEvidenceEpoch.current(this) to LibraryProjectionEpoch.current(this)
    }
}
