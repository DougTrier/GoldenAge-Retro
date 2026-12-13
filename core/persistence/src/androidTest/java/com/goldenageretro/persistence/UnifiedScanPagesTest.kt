/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.room.PooledConnection
import androidx.room.execSQL
import androidx.sqlite.SQLiteException
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** Real on-disk transactions on empty stores. The transaction probes use only the singleton metadata row. */
@RunWith(AndroidJUnit4::class)
class UnifiedScanPagesTest {
    private val stopped = AtomicBoolean()
    private val scan = UnifiedScanPages(stopped)

    @Test fun onlyAnIntermediateFullLocalPageAfterRetirementCanStartAPair() {
        assertTrue(scan.canStartPair(true, false, true, 48))
        assertFalse("first page", scan.canStartPair(false, false, true, 48))
        assertFalse("history still retiring", scan.canStartPair(true, true, true, 48))
        assertFalse("full terminal page", scan.canStartPair(true, false, false, 48))
        for (count in 0..47) {
            assertFalse("mixed, skipped or short", scan.canStartPair(true, false, true, count))
        }
    }

    @Test fun scanPublishesEmptyHeadOnceAndStopKeepsThatExactHead() = withStore { store ->
        fun writer() = UnifiedLibraryPublicationProgress.forScan(store, "en-US", UnifiedLibraryLeftOut.NONE, stopped)
        val before = store.assetTransaction { it }
        val publisher = writer()
        val result = publisher.publish() as UnifiedLibraryPublication.Published
        assertEquals(0L, result.gameCount)
        assertEquals(UnifiedLibraryPublication.Closed, publisher.publish())
        stopped.set(true)
        assertEquals(UnifiedLibraryPublication.Cancelled, writer().publish())
        store.assetTransaction { meta ->
            assertEquals(before, meta)
            assertEquals(result.indexId.toString(), UnifiedLibraryQueries.head(this)?.indexId)
            assertNull(UnifiedLibraryQueries.active(this))
            assertEquals(2L, UnifiedLibraryQueries.read(this, result.indexId)?.buildRevision)
        }
    }

    @Test fun firstResultAndUncommittedWritesReachSecondBeforeOneDurableCommit() = withStore { store ->
        val before = store.assetTransaction { it }
        val result = scan.commitPair(store, { meta ->
            assertEquals(before, meta)
            advance()
        }, { meta, prior ->
            assertEquals(before, meta)
            assertEquals(before.revision + 1, prior)
            assertEquals(prior, revision())
            advance()
        })
        assertEquals(before.revision + 2, result)
        assertEquals(before.copy(revision = result), store.assetTransaction { it })
    }

    @Test fun stopBetweenPagesRollsBackFirstAndNeverStartsSecond() = withStore { store ->
        val before = store.assetTransaction { it }
        try {
            scan.commitPair(store, {
                val result = advance()
                stopped.set(true)
                result
            }, { _, _ -> error("Second page started despite Stop") })
            fail("Stop was ignored")
        } catch (_: CancellationException) {
            assertTrue(stopped.get())
        }
        assertEquals(before, store.assetTransaction { it })
    }

    @Test fun callerCancellationInsideNonCancellableWriterRollsBackBeforeSecondPage() = withStore { store ->
        val before = store.assetTransaction { it }
        val child = launch {
            val caller = currentCoroutineContext().job
            scan.commitPair<Unit>(store, {
                advance()
                caller.cancel()
            }, { _, _ -> error("Second page started despite cancellation") })
        }
        child.join()
        assertTrue(child.isCancelled)
        assertEquals(before, store.assetTransaction { it })
    }

    @Test fun secondPageConstraintFailureRollsBackBothUpdates() = withStore { store ->
        val before = store.assetTransaction { it }
        try {
            scan.commitPair(store, { advance() }, { _, prior ->
                assertEquals(prior + 1, advance())
                execSQL("INSERT INTO store_meta SELECT * FROM store_meta WHERE id=1")
                prior
            })
            fail("Duplicate metadata key was accepted")
        } catch (failure: SQLiteException) {
            assertTrue(failure.message.orEmpty().contains("store_meta.id"))
        }
        assertEquals(before, store.assetTransaction { it })
    }

    private suspend fun PooledConnection.advance(): Long {
        execSQL("UPDATE store_meta SET revision=revision+1 WHERE id=1")
        return revision()
    }

    private suspend fun PooledConnection.revision(): Long =
        usePrepared("SELECT revision FROM store_meta WHERE id=1") { check(it.step()); it.getLong(0) }

    private fun withStore(exercise: suspend CoroutineScope.(DurableStore) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-scan-pages-${UUID.randomUUID()}.db"
        val store = DurableStore.open(context, name)
        try {
            exercise(store)
        } finally {
            store.close()
            deleteTestDatabase(context, name)
        }
    }
}
