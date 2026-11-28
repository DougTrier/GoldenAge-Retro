/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.sqlite

import android.system.Os
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_FULLMUTEX
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeDriverTest {
    private val driver = BundledSQLiteDriver()

    @Test fun loadedEngineHasExactIdentityAndFeatures() = memory { db ->
        assertEquals("3.53.4", text(db, "SELECT sqlite_version()"))
        assertEquals("2026-07-24 19:02:57 bf7c7f30031888f4e796e429ab3978879485813aaca6f641c7b33e4e09459bcc",
            text(db, "SELECT sqlite_source_id()"))
        assertEquals(2, driver.threadingMode)
        exec(db, "CREATE VIRTUAL TABLE terms USING fts5(value)")
        exec(db, "INSERT INTO terms VALUES('goldenage')")
        assertEquals(1L, number(db, "SELECT count(*) FROM terms WHERE terms MATCH 'goldenage'"))
        assertEquals(9L, number(db, "SELECT json_extract('{\"v\":9}', '$.v')"))
        assertEquals(3L, number(db, "SELECT sqrt(9)"))
    }

    @Test fun typedBindingsResetAndNullRetainValues() = memory { db ->
        db.prepare("SELECT ?1, ?2, ?3, ?4, ?5").use { statement ->
            statement.bindLong(1, 9223372036854770000L)
            statement.bindDouble(2, 1.25)
            statement.bindText(3, "日本語 🎮")
            statement.bindBlob(4, byteArrayOf(0, 1, -1))
            statement.bindNull(5)
            assertTrue(statement.step())
            assertEquals(9223372036854770000L, statement.getLong(0))
            assertEquals(1.25, statement.getDouble(1), 0.0)
            assertEquals("日本語 🎮", statement.getText(2))
            assertArrayEquals(byteArrayOf(0, 1, -1), statement.getBlob(3))
            assertTrue(statement.isNull(4))
            statement.reset()
            statement.clearBindings()
            assertTrue(statement.step())
            repeat(5) { assertTrue(statement.isNull(it)) }
        }
    }

    @Test fun rollbackDoesNotPublishRows() = memory { db ->
        exec(db, "CREATE TABLE edits(value INTEGER)")
        exec(db, "BEGIN IMMEDIATE")
        assertTrue(db.inTransaction())
        exec(db, "INSERT INTO edits VALUES(7)")
        exec(db, "ROLLBACK")
        assertFalse(db.inTransaction())
        assertEquals(0L, number(db, "SELECT count(*) FROM edits"))
    }

    @Test fun closedStatementAndConnectionRejectUse() {
        val db = driver.open(":memory:")
        val statement = db.prepare("SELECT 1")
        statement.close()
        statement.close()
        assertThrows(SQLiteException::class.java) { statement.step() }
        db.close()
        db.close()
        assertThrows(SQLiteException::class.java) { db.prepare("SELECT 1") }
        assertThrows(SQLiteException::class.java) { db.inTransaction() }
    }

    @Test fun missingReadOnlyDatabaseIsNeverCreated() = fixture { file ->
        val error = assertThrows(SQLiteException::class.java) {
            driver.open(file.absolutePath, SQLITE_OPEN_READONLY).close()
        }
        assertEquals("Error code: 14", error.message)
        assertFalse(file.exists())
    }

    @Test fun noFollowRefusesOwnedSymbolicLink() = fixture { file ->
        driver.open(file.absolutePath).close()
        val link = File(file.parentFile, "link.sqlite")
        Os.symlink(file.absolutePath, link.absolutePath)
        assertThrows(SQLiteException::class.java) {
            driver.open(link.absolutePath, SQLITE_OPEN_READWRITE or SQLITE_OPEN_NOFOLLOW).close()
        }
        assertTrue(file.isFile)
    }

    @Test fun acknowledgedWalFullRowsSurviveReopen() = fixture { file ->
        val expected = (1..64).map { "receipt-$it" }
        driver.open(file.absolutePath).use { db ->
            wal(db)
            exec(db, "CREATE TABLE receipts(id INTEGER PRIMARY KEY, value TEXT)")
            expected.forEachIndexed { index, value ->
                exec(db, "BEGIN IMMEDIATE")
                db.prepare("INSERT INTO receipts VALUES(?1, ?2)").use {
                    it.bindLong(1, index.toLong()); it.bindText(2, value); assertFalse(it.step())
                }
                exec(db, "COMMIT")
            }
        }
        driver.open(file.absolutePath).use { db ->
            val actual = mutableListOf<String>()
            db.prepare("SELECT value FROM receipts ORDER BY id").use { while (it.step()) actual += it.getText(0) }
            assertEquals(expected, actual)
        }
    }

    @Test fun fullMutexUsesTheSamePinnedEngine() {
        driver.open(":memory:", SQLITE_OPEN_READWRITE or SQLITE_OPEN_FULLMUTEX).use {
            assertEquals("3.53.4", text(it, "SELECT sqlite_version()"))
        }
    }

    @Test fun readOnlyExistingDatabaseRefusesWrites() = fixture { file ->
        driver.open(file.absolutePath).use { exec(it, "CREATE TABLE records(value INTEGER)") }
        driver.open(file.absolutePath, SQLITE_OPEN_READONLY).use { db ->
            assertThrows(SQLiteException::class.java) { exec(db, "INSERT INTO records VALUES(1)") }
            assertEquals(0L, number(db, "SELECT count(*) FROM records"))
        }
    }

    @Test fun invalidStatementAndColumnAccessReportErrors() = memory { db ->
        assertThrows(SQLiteException::class.java) { db.prepare("SELECT FROM invalid") }
        db.prepare("SELECT 1").use {
            assertThrows(SQLiteException::class.java) { it.getLong(0) }
            assertTrue(it.step())
            assertThrows(SQLiteException::class.java) { it.getLong(1) }
        }
    }

    @Test fun concurrentAcknowledgedRowsSurviveOverlappingCheckpoints() = fixture { file ->
        driver.open(file.absolutePath).use { db -> wal(db); exec(db, "CREATE TABLE receipts(id INTEGER PRIMARY KEY)") }
        val state = NativeConcurrencyState()
        val workers = (0..1).map { writer -> thread { writeRows(file, writer, state) } }
        val checkpoint = thread { checkpointRows(file, workers, state) }
        state.start.countDown()
        try { (workers + checkpoint).forEach { it.join(60_000) } } finally {
            state.stop.set(true)
            (workers + checkpoint).forEach { it.join(15_000) }
        }
        assertTrue("bounded native workers", (workers + checkpoint).none { it.isAlive })
        state.failure.get()?.let { throw AssertionError("native worker failed", it) }
        assertEquals(1024, state.acknowledgments.get())
        assertEquals((0..1023).toSet(), state.acknowledgedIds)
        assertTrue("checkpoint must overlap acknowledged writes", state.checkpoints.get() > 0)
        driver.open(file.absolutePath).use { db ->
            assertEquals(1024L, number(db, "SELECT count(*) FROM receipts"))
            val reopened = mutableSetOf<Int>()
            db.prepare("SELECT id FROM receipts").use { while (it.step()) reopened += it.getLong(0).toInt() }
            assertEquals(state.acknowledgedIds, reopened)
        }
    }

    private fun writeRows(file: File, writer: Int, state: NativeConcurrencyState) {
        try {
            driver.open(file.absolutePath).use { db ->
                wal(db); assertTrue(state.start.await(10, TimeUnit.SECONDS))
                for (index in 0..511) {
                    if (state.stop.get()) break
                    val id = writer * 512 + index
                    exec(db, "BEGIN IMMEDIATE")
                    exec(db, "INSERT INTO receipts VALUES($id)")
                    exec(db, "COMMIT")
                    state.acknowledgedIds.add(id); state.acknowledgments.incrementAndGet()
                    if (index == 255) {
                        state.midpoint.countDown()
                        assertTrue(state.firstCheckpoint.await(10, TimeUnit.SECONDS))
                    }
                }
            }
        } catch (error: Throwable) { state.failure.compareAndSet(null, error); state.stop.set(true) }
    }
    private fun checkpointRows(file: File, workers: List<Thread>, state: NativeConcurrencyState) {
        try {
            driver.open(file.absolutePath).use { db ->
                wal(db); assertTrue(state.start.await(10, TimeUnit.SECONDS))
                assertTrue(state.midpoint.await(10, TimeUnit.SECONDS))
                assertTrue(state.acknowledgments.get() in 1..1023)
                fullCheckpoint(db, state)
                state.firstCheckpoint.countDown()
                while (!state.stop.get() && workers.any { it.isAlive }) {
                    exec(db, "PRAGMA wal_checkpoint(FULL)")
                }
            }
        } catch (error: Throwable) { state.failure.compareAndSet(null, error); state.stop.set(true) } finally {
            state.firstCheckpoint.countDown()
        }
    }

    private fun fullCheckpoint(db: SQLiteConnection, state: NativeConcurrencyState) {
        db.prepare("PRAGMA wal_checkpoint(FULL)").use {
            assertTrue(it.step()); assertEquals(0L, it.getLong(0))
            assertTrue("real WAL frames", it.getLong(1) > 0)
            assertEquals(it.getLong(1), it.getLong(2))
            state.checkpoints.incrementAndGet()
        }
    }

    private fun memory(action: (SQLiteConnection) -> Unit) { driver.open(":memory:").use(action) }
    private fun exec(db: SQLiteConnection, sql: String) { db.prepare(sql).use { while (it.step()) { /* consume */ } } }
    private fun text(db: SQLiteConnection, sql: String): String = db.prepare(sql).use {
        assertTrue(it.step()); it.getText(0)
    }
    private fun number(db: SQLiteConnection, sql: String): Long = db.prepare(sql).use {
        assertTrue(it.step()); it.getLong(0)
    }
    private fun wal(db: SQLiteConnection) {
        // Install the wait before journal-mode inspection can encounter another connection's WAL recovery.
        exec(db, "PRAGMA busy_timeout=10000")
        assertEquals("wal", text(db, "PRAGMA journal_mode=WAL"))
        exec(db, "PRAGMA synchronous=FULL"); assertEquals(2L, number(db, "PRAGMA synchronous"))
        exec(db, "PRAGMA wal_autocheckpoint=0")
    }
    private fun fixture(action: (File) -> Unit) {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val directory = File(cache, "native-${UUID.randomUUID()}")
        check(directory.mkdir())
        try { action(File(directory, "fixture.sqlite")) } finally { check(directory.deleteRecursively()) }
    }
}

private class NativeConcurrencyState {
    val start = CountDownLatch(1)
    val midpoint = CountDownLatch(1)
    val firstCheckpoint = CountDownLatch(1)
    val stop = AtomicBoolean()
    val acknowledgments = AtomicInteger()
    val acknowledgedIds = ConcurrentHashMap.newKeySet<Int>()
    val checkpoints = AtomicInteger()
    val failure = AtomicReference<Throwable>()
}
