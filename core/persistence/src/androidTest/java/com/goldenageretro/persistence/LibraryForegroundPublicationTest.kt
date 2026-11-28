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
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryForegroundPublicationTest {
    private val verifier = RootScopeProofVerifier { _, _ -> error("unexpected overlap") }

    @Test fun foregroundScanConfirmsTheIndexedBrowseHeadAndItsFirstCard() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            val result=f.controller(
                preparation={ LibraryPreparationCoordinator.forStore(f.store,verifier) },
                publication={ LibraryPublicationCoordinator.forStore(f.store) }).scanGames()
            assertTrue("Result: $result",result is LibraryScanStatus.Published)
            val reader=LibraryBrowseReader.forStore(f.store,Locale.getDefault().toLanguageTag())
            try {
                val page=reader.begin() as LibraryBrowseRead.Page
                assertEquals((result as LibraryScanStatus.Published).gameCount,page.snapshot.visibleCount)
                assertEquals(result.unavailableCount,page.snapshot.unavailableCount)
                assertEquals(result.completeScope,page.snapshot.completeScope)
                assertEquals("game.m3u",page.cards.single().displayTitle)
                assertFalse(page.updatePending)
            } finally { reader.close() }
        }
    }

    @Test fun failedBrowseReplacementKeepsOldHeadAndReportsPendingView() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            suspend fun scan()=f.controller(
                preparation={ LibraryPreparationCoordinator.forStore(f.store,verifier) },
                publication={ LibraryPublicationCoordinator.forStore(f.store) }).scanGames()
            assertTrue(scan() is LibraryScanStatus.Published)
            val old=f.store.assetTransaction { requireNotNull(LibraryBrowseQueries.head(this)) }
            f.store.assetTransaction { execSQL("CREATE TRIGGER browse_refuse_replacement BEFORE INSERT ON library_browse_entry BEGIN SELECT RAISE(IGNORE); END") }
            f.extraOrdinaryDocuments=1
            assertEquals(LibraryScanStatus.UpdatedViewPending,scan())
            val retained=f.store.assetTransaction { requireNotNull(LibraryBrowseQueries.head(this)) }
            assertEquals(old,retained)
            val source=LibraryPublishedReader.forStore(f.store)
            try { assertEquals(2L,(source.begin() as LibraryPublishedResult.Page).snapshot.all.entryCount) }
            finally { source.close() }
            val browse=LibraryBrowseReader.forStore(f.store,Locale.getDefault().toLanguageTag())
            try {
                val page=browse.begin() as LibraryBrowseRead.Page
                assertEquals(1L,page.snapshot.visibleCount)
                assertTrue(page.updatePending)
                assertEquals("game.m3u",page.cards.single().displayTitle)
            } finally { browse.close() }
            f.store.assetTransaction { execSQL("DROP TRIGGER browse_refuse_replacement") }
        }
    }

    @Test fun browseConstructionFailureAfterSourceCommitReportsPendingView() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            val result=f.controller(
                preparation={ LibraryPreparationCoordinator.forStore(f.store,verifier) },
                publication={ LibraryPublicationCoordinator.forTesting(
                    LibraryProjectionProgress.forStore(f.store),
                    { LibraryPublishedReader.forStore(f.store) },
                    { throw IOException("browse unavailable") },
                    { LibraryBrowseReader.forStore(f.store,it) }) }).scanGames()
            assertEquals(LibraryScanStatus.UpdatedViewPending,result)
            val source=LibraryPublishedReader.forStore(f.store)
            try { assertTrue(source.begin() is LibraryPublishedResult.Page) }
            finally { source.close() }
            assertEquals(0L,f.count("library_browse_head"))
        }
    }

    @Test fun explicitForegroundScanRestartsOnlyTheExactStaleBrowseCandidate() = runBlocking {
        withLibraryScanFixture { f ->
            f.extraOrdinaryDocuments=40; f.roots(1)
            suspend fun scan()=f.controller(
                preparation={ LibraryPreparationCoordinator.forStore(f.store,verifier) },
                publication={ LibraryPublicationCoordinator.forStore(f.store) }).scanGames()
            assertTrue(scan() is LibraryScanStatus.Published)
            val stopped=LibraryBrowseProgress.forTesting(f.store,Locale.getDefault().toLanguageTag()) { page ->
                if(page==1) throw kotlinx.coroutines.CancellationException("fixture stop")
            }.publish()
            assertEquals(LibraryBrowseResult.Cancelled,stopped)
            val active=f.store.assetTransaction { requireNotNull(LibraryBrowseQueries.active(this)) }
            val result=scan()
            assertTrue("Result: $result",result is LibraryScanStatus.Published)
            f.store.assetTransaction {
                assertEquals("abandoned",LibraryBrowseQueries.read(this,java.util.UUID.fromString(active.browseId))?.phase)
                assertEquals("published",LibraryBrowseQueries.read(this,
                    java.util.UUID.fromString(requireNotNull(LibraryBrowseQueries.head(this)).browseId))?.phase)
            }
        }
    }

    @Test fun completeScanPublishesAndReadsTheActualHead() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            val result = f.controller(
                preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) },
                publication = { LibraryPublicationCoordinator.forStore(f.store) }).scanGames()
            assertTrue("Result: $result", result is LibraryScanStatus.Published)
            assertTrue((result as LibraryScanStatus.Published).completeScope)
            val pinned = LibraryPublishedReader.forStore(f.store)
            try {
                val page = pinned.begin() as LibraryPublishedResult.Page
                assertEquals(result.gameCount, page.snapshot.all.entryCount)
                // The review figure is what Needs review lists: here the one published game that needs a system. It
                // was 0 before baseline 46, the Flip 2 defect D2, while preparation's own unresolved count is 0.
                assertEquals(page.snapshot.needsReview, result.reviewCount)
                assertEquals(1L, result.reviewCount)
                assertEquals(0L, page.snapshot.reviewObservations)
            } finally { pinned.close() }
        }
    }

    @Test fun firstEmptyActionPublishesAnEmptyCompleteSnapshot() = runBlocking {
        withLibraryScanFixture { f ->
            val result = f.controller(
                preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) },
                publication = { LibraryPublicationCoordinator.forStore(f.store) }).scanGames()
            assertEquals(LibraryScanStatus.Published(true, 0, 0, 0), result)
        }
    }

    @Test fun unavailablePeerPublishesTruthfulPartialScope() = runBlocking {
        withLibraryScanFixture { f ->
            f.separateAuthorities = true
            f.roots(2)
            f.deniedRoots = setOf("root-1")
            val result = f.controller(
                preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) },
                publication = { LibraryPublicationCoordinator.forStore(f.store) }).scanGames()
            assertTrue("Result: $result", result is LibraryScanStatus.Published)
            assertTrue(!(result as LibraryScanStatus.Published).completeScope)
            val pinned = LibraryPublishedReader.forStore(f.store)
            try {
                val page = pinned.begin() as LibraryPublishedResult.Page
                assertEquals(false, page.snapshot.completeScope)
                assertEquals(result.gameCount, page.snapshot.all.entryCount)
            } finally { pinned.close() }
        }
    }

    @Test fun allUnavailableRootsStillPublishPartialWithoutInventedGames() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            f.deniedRoots = setOf("root-0")
            val result = f.controller(
                preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) },
                publication = { LibraryPublicationCoordinator.forStore(f.store) }).scanGames()
            assertEquals(LibraryScanStatus.Published(false, 0, 0, 0), result)
            assertEquals(0, f.opens.get())
        }
    }

    @Test fun explicitSecondScanReplacesHeadAndReadsNewPin() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            suspend fun scan() = f.controller(
                preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) },
                publication = { LibraryPublicationCoordinator.forStore(f.store) }).scanGames()
            val first = scan()
            assertTrue("First: $first", first is LibraryScanStatus.Published)
            val firstPin = LibraryPublishedReader.forStore(f.store)
            val firstPage = try { firstPin.begin() as LibraryPublishedResult.Page } finally { firstPin.close() }
            val second = scan()
            assertTrue("Second: $second", second is LibraryScanStatus.Published)
            val secondPin = LibraryPublishedReader.forStore(f.store)
            val secondPage = try { secondPin.begin() as LibraryPublishedResult.Page } finally { secondPin.close() }
            assertTrue(secondPage.snapshot.headRevision > firstPage.snapshot.headRevision)
            assertEquals((first as LibraryScanStatus.Published).gameCount,
                (second as LibraryScanStatus.Published).gameCount)
        }
    }

    @Test fun readerFailureAfterHeadCommitReportsViewPending() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            val result = f.controller(
                preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) },
                publication = { LibraryPublicationCoordinator.forTesting(
                    LibraryProjectionProgress.forStore(f.store),
                    { LibraryPublishedReader.forTesting(f.store, beforeRead = { throw IOException("injected") }) }) }
            ).scanGames()
            assertEquals(LibraryScanStatus.UpdatedViewPending, result)
            val pinned = LibraryPublishedReader.forStore(f.store)
            try { assertTrue(pinned.begin() is LibraryPublishedResult.Page) } finally { pinned.close() }
        }
    }

    @Test fun stopDuringPinnedReadKeepsSharedGateAndReportsPendingView() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val controller = f.controller(
                preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) },
                publication = { LibraryPublicationCoordinator.forTesting(
                    LibraryProjectionProgress.forStore(f.store),
                    { LibraryPublishedReader.forTesting(f.store, beforeRead = {
                        entered.complete(Unit); release.await()
                    }) }) })
            val pending = async { controller.scanGames() }
            entered.await()
            assertEquals(LibraryScanStatus.Busy, f.controller().scanGames())
            controller.stop()
            release.complete(Unit)
            assertEquals(LibraryScanStatus.UpdatedViewPending, pending.await())
            val pinned = LibraryPublishedReader.forStore(f.store)
            try { assertTrue(pinned.begin() is LibraryPublishedResult.Page) } finally { pinned.close() }
        }
    }

    @Test fun explicitScanRestartsAnOldActiveBuild() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            assertEquals(LibraryScanStatus.PreparationFinished, f.controller(
                preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) }).scanGames())
            val active = StoreLibraryScanActions.open(f.store).active() as ScanActionMembershipResult.Found
            val oldWriter = LibraryProjectionProgress.forStore(f.store)
            val oldBuild = (oldWriter.begin(active.action.actionId) as LibraryProjectionResult.Found).state
            oldWriter.close()
            val result = f.controller(
                preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) },
                publication = { LibraryPublicationCoordinator.forStore(f.store) }).scanGames()
            assertTrue("Result: $result", result is LibraryScanStatus.Published)
            val old = LibraryProjectionProgress.forStore(f.store)
            try {
                val abandoned = (old.inspect(java.util.UUID.fromString(oldBuild.buildId)) as LibraryProjectionResult.Found).state
                assertEquals("abandoned", abandoned.phase)
            } finally { old.close() }
        }
    }

    @Test fun cancelledWriterDoesNotClaimAnUnchangedOrPublishedLibrary() = runBlocking {
        withLibraryScanFixture { f ->
            f.roots(1)
            lateinit var writer: LibraryProjectionProgress
            writer = LibraryProjectionProgress.forTesting(f.store, checkpoint = { _, phase ->
                if (phase == "root") writer.close()
            })
            val result = f.controller(
                preparation = { LibraryPreparationCoordinator.forStore(f.store, verifier) },
                publication = { LibraryPublicationCoordinator.forTesting(writer,
                    { LibraryPublishedReader.forStore(f.store) }) }).scanGames()
            assertEquals(LibraryScanStatus.PublicationUncertain, result)
            val pinned = LibraryPublishedReader.forStore(f.store)
            try { assertEquals(LibraryPublishedResult.NoSnapshot, pinned.begin()) } finally { pinned.close() }
        }
    }
}
