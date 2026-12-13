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
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise the production writer on disk. Only the real singleton metadata row changes. */
@RunWith(AndroidJUnit4::class)
class BulkScanTransactionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun coldCacheIsScopedToTheWriterAndRestoredOnEveryExit() = withStore(1) { store, _, _ ->
        store.assetTransaction { execSQL("PRAGMA main.cache_size = -3072") }
        store.bulkScanTransaction {
            assertEquals(-3072L, cacheSetting())
        }
        store.bulkScanTransaction(largeInitialScan = true) {
            assertWriterPolicy()
            assertEquals(-16384L, cacheSetting())
            advance()
        }
        assertEquals(-3072L, store.assetTransaction { cacheSetting() })
        try {
            store.bulkScanTransaction<Unit>(largeInitialScan = true) {
                assertEquals(-16384L, cacheSetting())
                advance()
                throw CancellationException("Stop inside the cold writer")
            }
            fail("Stop was lost")
        } catch (stopped: CancellationException) {
            assertEquals("Stop inside the cold writer", stopped.message)
        }
        assertEquals(-3072L, store.assetTransaction { cacheSetting() })
        try {
            store.bulkScanTransaction(largeInitialScan = true) {
                advance()
                execSQL("INSERT INTO store_meta SELECT * FROM store_meta WHERE id=1")
            }
            fail("Constraint was ignored")
        } catch (failure: SQLiteException) {
            assertTrue(failure.message.orEmpty().contains("store_meta.id"))
        }
        assertEquals(-3072L, store.assetTransaction { cacheSetting() })
    }

    @Test fun coldCachePreservesExplicitPageCountsAndLargerCaches() = withStore(0) { store, _, _ ->
        for (setting in listOf(256L, -24576L)) {
            store.assetTransaction { execSQL("PRAGMA main.cache_size = $setting") }
            store.bulkScanTransaction(largeInitialScan = true) {
                assertEquals(setting, cacheSetting())
            }
            assertEquals(setting, store.assetTransaction { cacheSetting() })
        }
    }

    private suspend fun PooledConnection.cacheSetting() =
        usePrepared("PRAGMA main.cache_size") { check(it.step()); it.getLong(0) }

    @Test
    fun aPinnedReaderSeesTheOldRevisionWhileFreshReadersSeeTheWholeCommit() = withStore(2) { store, path, initial ->
        BundledSQLiteDriver().open(path).use { pinned ->
            BundledSQLiteDriver().open(path).use { observer ->
                pinned.prepare("BEGIN DEFERRED").use { it.step() }
                try {
                    assertEquals(initial.revision, pinned.revision())
                    val staged = CompletableDeferred<Unit>()
                    val finish = CompletableDeferred<Unit>()
                    val writer = launch(Dispatchers.IO) {
                        store.bulkScanTransaction { meta ->
                            assertEquals(initial, meta)
                            assertWriterPolicy()
                            advance()
                            staged.complete(Unit)
                            finish.await()
                            advance()
                        }
                    }
                    try {
                        staged.await()
                        assertEquals("no partial publication", initial.revision, observer.revision())
                    } finally {
                        finish.complete(Unit)
                    }
                    writer.join()
                    assertFalse(writer.isCancelled)
                    assertEquals(initial.revision + 2, observer.revision())
                    assertEquals(initial.revision, pinned.revision())
                    observer.prepare("PRAGMA wal_checkpoint(PASSIVE)").use { row ->
                        check(row.step())
                        assertEquals(0L, row.getLong(0))
                        assertTrue("the reader still pins WAL frames", row.getLong(1) > row.getLong(2))
                    }
                } finally {
                    pinned.prepare("ROLLBACK").use { it.step() }
                }
                assertEquals(initial.revision + 2, pinned.revision())
            }
        }
    }

    @Test fun cancellingAQueuedBulkCallerNeverEntersItsTransaction() = withStore(1) { store, _, initial ->
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.IO) {
            store.bulkScanTransaction {
                advance()
                held.complete(Unit)
                release.await()
            }
        }
        val queued = try {
            held.await()
            // Same IO dispatcher as the store. The first suspension is the held admission mutex.
            launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                store.bulkScanTransaction {
                    entered.complete(Unit)
                    advance()
                }
            }.also {
                assertTrue(it.isActive)
                it.cancel()
            }
        } finally {
            release.complete(Unit)
        }
        holder.join()
        queued.join()
        assertFalse(holder.isCancelled)
        assertTrue(queued.isCancelled)
        assertFalse("a cancelled waiter ran its write block", entered.isCompleted)
        assertEquals(initial.revision + 1, store.snapshot().revision)
    }

    @Test fun cancellingTheCallerAfterBeginStillPublishesBothWrites() = withStore(2) { store, path, initial ->
        val staged = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val writer = launch(Dispatchers.IO) {
            store.bulkScanTransaction {
                advance()
                staged.complete(Unit)
                finish.await()
                advance()
            }
        }
        try {
            staged.await()
            writer.cancel()
            BundledSQLiteDriver().open(path).use { assertEquals(initial.revision, it.revision()) }
        } finally {
            finish.complete(Unit)
        }
        writer.join()
        assertTrue(writer.isCancelled)
    }

    @Test fun cancellationThrownInsideTheTransactionRollsBack() = withStore(0) { store, _, initial ->
        try {
            store.bulkScanTransaction<Unit> {
                advance()
                throw CancellationException("cancel from inside publication")
            }
            fail("transaction ignored cancellation from its body")
        } catch (failure: CancellationException) {
            currentCoroutineContext().ensureActive()
            assertEquals("cancel from inside publication", failure.message)
        }
        store.bulkScanTransaction { meta ->
            assertEquals(initial, meta)
            assertWriterPolicy()
        }
    }

    @Test fun aRealConstraintFailureRollsBackTheEarlierWrite() = withStore(0) { store, _, initial ->
        try {
            store.bulkScanTransaction {
                advance()
                execSQL("INSERT INTO store_meta SELECT * FROM store_meta WHERE id=1")
            }
            fail("the duplicate metadata primary key was accepted")
        } catch (failure: SQLiteException) {
            assertTrue(failure.message.orEmpty(), failure.message.orEmpty().contains("store_meta.id"))
        }
        store.bulkScanTransaction { meta ->
            assertEquals(initial, meta)
            assertWriterPolicy()
        }
    }

    private suspend fun PooledConnection.advance() {
        execSQL("UPDATE store_meta SET revision=revision+1 WHERE id=1")
        assertEquals(1L, usePrepared("SELECT changes()") { check(it.step()); it.getLong(0) })
    }

    private suspend fun PooledConnection.assertWriterPolicy() {
        assertEquals(2L, usePrepared("PRAGMA synchronous") { check(it.step()); it.getLong(0) })
        assertEquals(1L, usePrepared("PRAGMA foreign_keys") { check(it.step()); it.getLong(0) })
        assertEquals("wal", usePrepared("PRAGMA journal_mode") { check(it.step()); it.getText(0) })
    }

    private fun SQLiteConnection.revision(): Long =
        prepare("SELECT revision FROM store_meta WHERE id=1").use { check(it.step()); it.getLong(0) }

    private fun withStore(
        advances: Long,
        exercise: suspend CoroutineScope.(DurableStore, String, StoreMeta) -> Unit,
    ) = runBlocking {
        val name = "persistence-test-bulk-wal-${UUID.randomUUID()}.db"
        var store = DurableStore.open(context, name)
        try {
            val initial = store.assetTransaction { it }
            val expected = initial.copy(revision = initial.revision + advances)
            val path = DatabaseGenerations.activeFile(context, name).path
            withTimeout(30_000) { exercise(store, path, initial) }
            assertEquals(expected, store.assetTransaction { it })
            store.close()
            store = DurableStore.open(context, name)
            assertEquals("exact metadata after reopen", expected, store.assetTransaction { it })
        } finally {
            store.close()
            deleteTestDatabase(context, name)
        }
    }
}
