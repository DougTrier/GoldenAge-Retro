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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Only publication metadata on disk. No roots, game records, mock providers or device storage grants. */
@RunWith(AndroidJUnit4::class)
class PartitionUnifiedRepairTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val titles = LibraryBrowseTitles("en-US")

    @Test fun settingsRechecksTheExactLocalHeadAfterRestartAndAfterRepair() = withStore {
        val first = localSummary()
        assertEquals(false, PartitionUnifiedRepair.pending(this, first, titles))
        val restart = interrupt()
        assertEquals(true, PartitionUnifiedRepair.pending(this, first, titles))
        assertTrue(publishEmpty().needsProviderUnifiedRebuild)
        assertNull(PartitionUnifiedRepair.pending(this, first, titles))
        val current = localSummary()
        assertNull(PartitionUnifiedRepair.pending(this, current.copy(sourceBuildId = UUID.randomUUID()), titles))
        assertEquals(true, PartitionUnifiedRepair.pending(this, current, titles))
        assertTrue(writer().publish(restart) is UnifiedLibraryPublication.Published)
        assetTransaction { execSQL("UPDATE store_meta SET revision=revision+1 WHERE id=1") }
        assertEquals(false, PartitionUnifiedRepair.pending(this, current, titles))
    }

    @Test fun interruptedBrowseOnlyRetirementNeedsRepairEvenWhenBothHeadsAreUnchanged() = withStore {
        val superseded = localSummary()
        assertFalse(publishEmpty().needsProviderUnifiedRebuild)
        val current = localSummary()
        val complete = head()
        assertNotEquals(superseded.browseId, current.browseId)
        assertNull(repair())
        assetTransaction { meta ->
            // Exercise the same browse-only clock advance as a later retirement batch, using metadata alone.
            usePrepared("UPDATE library_browse_build SET phase=phase WHERE browseId=? AND phase='published'") {
                it.bindText(1, superseded.browseId.toString())
                it.step()
            }
            val pin = checkNotNull(UnifiedLibraryViewAuthority.read(this, meta, titles))
            assertEquals(current.browseId, pin.currentSource.browseId)
            assertEquals(complete, pin.head)
            assertEquals(pin.build.outputRevision, pin.outputClock)
            assertEquals(pin.build.sourceBrowseClock + 1, pin.currentSource.browseClock)
            assertTrue(pin.updatePending)
        }
        assertEquals(true, PartitionUnifiedRepair.pending(this, current, titles))
        val required = checkNotNull(repair())
        assertNull(required.restart)
        assertTrue(writer().publish(required.restart) is UnifiedLibraryPublication.Published)
        assertEquals(complete.revision + 1, head().revision)
        assertNull(repair())
        assertEquals(false, PartitionUnifiedRepair.pending(this, current, titles))
    }

    @Test fun clearAndUndoRestoreBothHeadsButAdvanceOnlyTheBrowseSourceClock() = withStore {
        val clear = LibraryClear.forTesting(this)
        val summary = localSummary()
        val before = assetTransaction { meta -> checkNotNull(UnifiedLibraryViewAuthority.read(this, meta, titles)) }
        assertFalse(before.updatePending)
        assertEquals(LibraryClearResult.Cleared, clear.clear(forgetChoices = false))
        assertNull(PartitionUnifiedRepair.pending(this, summary, titles))
        assertTrue(clear.undoAvailable())
        assertTrue(clear.undo())
        val after = assetTransaction { meta -> checkNotNull(UnifiedLibraryViewAuthority.read(this, meta, titles)) }
        assertEquals(before.head, after.head)
        assertEquals(before.outputClock, after.outputClock)
        assertEquals(before.currentSource.copy(browseClock = before.currentSource.browseClock + 2), after.currentSource)
        assertTrue(after.updatePending)
        assertEquals(true, PartitionUnifiedRepair.pending(this, summary, titles))
        assertTrue(writer().publish(checkNotNull(repair()).restart) is UnifiedLibraryPublication.Published)
        assertEquals(false, PartitionUnifiedRepair.pending(this, summary, titles))
    }

    @Test fun sameBrowseHeadNeedsOneExplicitRepairEvenWhenTheOldHeadIsComplete() = withStore {
        val old = head()
        assertNull(repair())
        val candidate = interrupt()
        assertEquals(UnifiedLibraryRefresh.Outcome.LEFT_FOR_SCAN, UnifiedLibraryRefresh.outcome(writer().publish()))
        assertEquals(old, head())
        val restart = checkNotNull(repair()?.restart)
        assertEquals(candidate, restart)
        val result = writer().publish(restart) as UnifiedLibraryPublication.Published
        assertEquals(0L, result.gameCount)
        assertEquals(result.indexId.toString(), head().indexId)
        assertEquals(old.revision + 1L, head().revision)
        assetTransaction {
            assertNull(UnifiedLibraryQueries.active(this))
            assertEquals("abandoned", UnifiedLibraryQueries.read(this, candidate.activeId)?.phase)
        }
        assertNull(repair())
        val complete = head()
        assetTransaction { execSQL("UPDATE store_meta SET revision=revision+1 WHERE id=1") }
        assertNull(repair())
        assertEquals(complete, head())
    }

    @Test fun anOverlappingScanCannotTakeTheLivePublishersExactCandidateOrReplayItsRestart() = withStore {
        val old = head()
        val store = this
        val summary = localSummary()
        val restart = interrupt()
        val reached = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        coroutineScope {
            val owner = async {
                writer {
                    reached.complete(Unit)
                    resume.await()
                }.publish(restart)
            }
            try {
                withTimeout(10_000) {
                    reached.await()
                    assertNull(PartitionUnifiedRepair.pending(store, summary, titles))
                    assertEquals(restart, repair()?.restart)
                    assertEquals(UnifiedLibraryPublication.Changed, writer().publish(restart))
                    assertEquals(old, head())
                    assertEquals(restart, repair()?.restart)
                }
            } finally {
                resume.complete(Unit)
            }
            assertTrue(owner.await() is UnifiedLibraryPublication.Published)
        }
        val complete = head()
        assertNotEquals(old.indexId, complete.indexId)
        assertEquals(UnifiedLibraryPublication.Changed, writer().publish(restart))
        assertEquals(complete, head())
        assertNull(repair())
    }

    @Test fun localSqlPublicationPreservesAnInterruptedCandidateUntilTheGuardedRestart() = withStore {
        val old = head()
        val restart = interrupt()
        assertTrue(publishEmpty().needsProviderUnifiedRebuild)
        assertEquals(old, head())
        assertEquals(restart, repair()?.restart)
        assertTrue(writer().publish(restart) is UnifiedLibraryPublication.Published)
        assertNull(repair())
    }

    @Test fun cancellingBeforeCommitReleasesThePublisherWithoutAbandoningTheCandidate() = withStore {
        val old = head()
        val restart = interrupt()
        val stopped = writer { throw CancellationException("Stop before the next page") }
        assertEquals(UnifiedLibraryPublication.Cancelled, stopped.publish(restart))
        assertEquals(old, head())
        assertEquals(restart, repair()?.restart)
        assertTrue(writer().publish(restart) is UnifiedLibraryPublication.Published)
        assertNull(repair())
    }

    private fun DurableStore.writer(beforeCommit: suspend (Int) -> Unit = {}) =
        UnifiedLibraryPublicationProgress.forStore(this, "en-US", beforeCommit)

    private suspend fun DurableStore.head() = assetTransaction { checkNotNull(UnifiedLibraryQueries.head(this)) }

    private suspend fun DurableStore.localSummary(): LibraryBrowseSummary {
        val catalog = LibraryBrowseCatalog.forTesting(this, "en-US")
        return try {
            (catalog.firstScoped(LibraryBrowseScope.LIBRARY_VISIBLE) as LibraryBrowseView.Page).summary
        } finally {
            catalog.close()
        }
    }

    private suspend fun DurableStore.repair() = assetTransaction { meta ->
        val browse = checkNotNull(LibraryBrowseQueries.head(this))
        PartitionUnifiedRepair.required(this, meta, browse.browseId, titles)
    }

    /** Leave a separate, clocked candidate with precisely the same source metadata as the published head. */
    private suspend fun DurableStore.interrupt(): UnifiedLibraryRestart = assetTransaction {
        val id = UUID.randomUUID()
        usePrepared(
            "INSERT INTO unified_library_build(indexId,ownerGeneration,sourceEpoch,sourceStoreRevision," +
                "sourceBrowseId,sourceBrowseHeadRevision,sourceBrowseClock,sourceMembershipRevision,localeTag," +
                "sortVersion,normalizerVersion,phase,activeSlot,afterGameId,buildRevision,outputRevision," +
                "gameCount,localCount,providerOnlyCount,providerKindCount) " +
                "SELECT ?,ownerGeneration,sourceEpoch,sourceStoreRevision,sourceBrowseId,sourceBrowseHeadRevision," +
                "sourceBrowseClock,sourceMembershipRevision,localeTag,sortVersion,normalizerVersion," +
                "'building',1,NULL,1,outputRevision+1,0,0,0,0 FROM unified_library_build " +
                "WHERE indexId=(SELECT indexId FROM unified_library_head WHERE scopeKind='unified_library')"
        ) {
            it.bindText(1, id.toString())
            it.step()
        }
        val active = checkNotNull(UnifiedLibraryQueries.active(this))
        assertEquals(id.toString(), active.indexId)
        assertEquals(UnifiedLibraryEpoch.current(this), active.outputRevision)
        UnifiedLibraryRestart(id, active.buildRevision)
    }

    private suspend fun DurableStore.publishEmpty() = bulkScanTransaction { meta ->
        PartitionedLibraryCommitter.commitAndPublish(this, meta, UUID.randomUUID().toString(),
            emptyList(), emptyMap(), emptyList(), emptySet(), titles)
    }

    private fun withStore(test: suspend DurableStore.() -> Unit) = runBlocking {
        val name = "persistence-test-provider-repair-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            assertFalse(store.publishEmpty().needsProviderUnifiedRebuild)
            store.test()
        } finally {
            store.close()
            deleteTestDatabase(context, name)
        }
    }
}
