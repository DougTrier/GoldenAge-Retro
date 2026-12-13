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
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise real local and combined publications on disk with only empty output metadata. */
@RunWith(AndroidJUnit4::class)
class PlatformScanCheckpointTest {
    private val locale = Locale.getDefault().toLanguageTag()

    @Test fun unchangedFinishMatchesTheDisplayedPinOnlyAfterPublication() = withStore { shelf ->
        val empty = checkNotNull(shelf.platformScanCheckpoint())
        assertNull(empty.local.browseId)
        assertNull(empty.unified)
        publishEmpty()
        val catalog = UnifiedLibraryCatalog.forStore(this, locale)
        val shown = try {
            (catalog.first() as UnifiedLibraryView.Page).summary.stamp
        } finally {
            catalog.close()
        }
        val local = shelf.changeStamp()
        repeat(2) {
            val checkpoint = checkNotNull(shelf.platformScanCheckpoint())
            assertEquals(local, LibraryChangeRead.Current(checkpoint.local))
            assertTrue(shown.sameView(checkNotNull(checkpoint.unified)))
        }
    }

    @Test fun overlappingPublisherAndRepairedHeadNeverReuseTheOriginalAnswer() = withStore { shelf ->
        publishEmpty()
        val original = checkNotNull(shelf.platformScanCheckpoint())
        val previous = checkNotNull(original.unified)
        val paused = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val publisher = UnifiedLibraryPublicationProgress.forStore(this, locale) {
            paused.complete(Unit)
            resume.await()
        }
        coroutineScope {
            val job = async { publisher.publish() }
            try {
                withTimeout(10_000) {
                    paused.await()
                    assertEquals(original.copy(unified = null), shelf.platformScanCheckpoint())
                }
            } finally {
                resume.complete(Unit)
            }
            assertTrue(job.await() is UnifiedLibraryPublication.Published)
        }
        val after = checkNotNull(shelf.platformScanCheckpoint())
        assertEquals(original.local, after.local)
        assertFalse(previous.sameView(checkNotNull(after.unified)))
    }

    @Test fun unrelatedRevisionCanLeaveTheIndexBehindWithoutChangingLocalGames() = withStore { shelf ->
        publishEmpty()
        val before = checkNotNull(shelf.platformScanCheckpoint())
        checkNotNull(before.unified)
        assetTransaction { execSQL("UPDATE store_meta SET revision=revision+1 WHERE id=1") }
        val after = checkNotNull(shelf.platformScanCheckpoint())
        assertEquals(LibraryChange.Unchanged, after.local.against(before.local))
        assertEquals(before.local.storeRevision + 1, after.local.storeRevision)
        assertNull(after.unified)
    }

    @Test fun advancedOutputClockCorruptOrMissingHeadKeepOnlyTheLocalReset() = withStore { shelf ->
        publishEmpty()
        val before = checkNotNull(shelf.platformScanCheckpoint())
        checkNotNull(before.unified)
        val localOnly = before.copy(unified = null)
        assetTransaction { execSQL("UPDATE unified_library_epoch SET revision=revision+1 WHERE id=1") }
        assertEquals(localOnly, shelf.platformScanCheckpoint())
        assetTransaction { execSQL("UPDATE unified_library_head SET revision=0") }
        assertEquals(localOnly, shelf.platformScanCheckpoint())
        assetTransaction { execSQL("DELETE FROM unified_library_head") }
        assertEquals(localOnly, shelf.platformScanCheckpoint())
        assetTransaction { execSQL("DROP TRIGGER library_browse_clock_guard_delete") }
        assertNull(shelf.platformScanCheckpoint())
    }

    private suspend fun DurableStore.publishEmpty() {
        val output = bulkScanTransaction { meta ->
            PartitionedLibraryCommitter.commitAndPublish(this, meta, UUID.randomUUID().toString(),
                emptyList(), emptyMap(), emptyList(), emptySet(), LibraryBrowseTitles(locale))
        }
        assertFalse(output.needsProviderUnifiedRebuild)
    }

    private fun withStore(test: suspend DurableStore.(LibraryShelf) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-platform-check-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            store.test(LibraryShelf.forTesting(store))
        } finally {
            store.close()
            deleteTestDatabase(context, name)
        }
    }
}
