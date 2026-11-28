/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.Bundle
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID

/*
 * Interruptions for the bulk Library tests of IMPLEMENTATION-BASELINE-512, over LibraryBulkFixture's real scanned
 * library. Nothing here replaces a store, owner or answer: a reopen is the store's own close followed by
 * DurableStore.open on the same disposable files, and a busy writer or a long reader is a second real SQLite connection
 * on the store's active file, as StorageFailureTest's independent writer and LibraryCollectionScopeQueriesTest's
 * fixture connection are. Every helper writes nothing to the store itself.
 */

/**
 * The state a process death leaves (baseline 512): this fixture's owner is closed, so every in-memory gate, execution
 * permit, capture lease and run it held is gone with it, and a fresh owner opens the same disposable database. [test]
 * gets a fixture over the fresh owner, which is closed again afterwards, before the fixture deletes the database.
 * This is a close, not a kill: SQLite checkpoints and removes the WAL when the last connection closes, so replaying a
 * WAL after a real kill is not exercised here.
 */
internal suspend fun LibraryBulkFixture.reopened(test: suspend (LibraryBulkFixture) -> Unit) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val old = store
    old.close()
    val fresh = DurableStore.open(context, f.name)
    check(fresh !== old) { "a closed owner is never handed out again" }
    try { test(LibraryBulkFixture(LibraryScanFixture(fresh, f.name))) } finally { fresh.close() }
}

/** The store's active database file: SQLite's write lock is taken on it and its WAL is [activePath]`-wal`. */
internal val LibraryBulkFixture.activePath: String
    get() = DatabaseGenerations.activeFile(InstrumentationRegistry.getInstrumentation().targetContext, f.name).path

/** The active database's WAL file, the one the capture reader measures against its 64 MiB limit. */
internal val LibraryBulkFixture.wal: File get() = File("$activePath-wal")

/** How many rows of [table] belong to [id] through [column], in one read. */
internal suspend fun LibraryBulkFixture.rowsOf(table: String, column: String, id: UUID): Long =
    f.count(table, "$column='$id'")

/** Every game stored as Favorite, in one read. */
internal suspend fun LibraryBulkFixture.favoriteIds(): Set<UUID> = store.assetTransaction {
    usePrepared("SELECT gameId FROM library_game_state WHERE favorite=1") { row ->
        buildSet { while (row.step()) add(UUID.fromString(row.getText(0))) }
    }
}

/**
 * A second writer on the store's active file, as another process holding SQLite's one write lock would be (baseline
 * 512): [hold] begins an IMMEDIATE transaction, so the store's next BEGIN IMMEDIATE waits out its own 250 ms busy timeout
 * and fails with SQLITE_BUSY; [release] rolls it back. It never writes a row. Its own 2 s busy timeout bounds only this
 * fixture's lock acquisition, as StorageFailureTest's does; the store's policy is unchanged.
 */
internal class Bulk512Writer(path: String) : AutoCloseable {
    private val connection: SQLiteConnection = BundledSQLiteDriver().open(path)

    /** True from [hold] until [release]; read from the test and from the store's probe thread. */
    @Volatile var holding = false
        private set

    init {
        try { connection.execSQL("PRAGMA busy_timeout = 2000") } catch (failure: Throwable) { connection.close(); throw failure }
    }

    fun hold() {
        check(!holding) { "already holding the write lock" }
        connection.execSQL("BEGIN IMMEDIATE")
        holding = true
    }

    fun release() {
        if (!holding) return
        connection.execSQL("ROLLBACK")
        holding = false
    }

    override fun close() {
        try { release() } finally { connection.close() }
    }
}

/**
 * A reader on the store's active file that keeps one snapshot open from construction until [release], as a long read
 * by another connection would (baseline 512): SQLite cannot checkpoint past it or restart the WAL, so every write made
 * meanwhile stays in the WAL. It never writes.
 */
internal class Bulk512Reader(path: String) : AutoCloseable {
    private val connection: SQLiteConnection = BundledSQLiteDriver().open(path)
    private var open = false

    init {
        try {
            connection.execSQL("PRAGMA busy_timeout = 2000")
            connection.execSQL("BEGIN")
            connection.prepare("SELECT COUNT(*) FROM store_meta").use { check(it.step()) }
            open = true
        } catch (failure: Throwable) { connection.close(); throw failure }
    }

    fun release() {
        if (!open) return
        connection.execSQL("ROLLBACK")
        open = false
    }

    override fun close() {
        try { release() } finally { connection.close() }
    }
}

/** One PASSIVE checkpoint by a separate connection: SQLite's (busy, log frames, checkpointed frames) row, as read. */
internal fun bulk512Checkpoint(path: String): List<Long> = BundledSQLiteDriver().open(path).use { connection ->
    connection.prepare("PRAGMA wal_checkpoint(PASSIVE)").use { row ->
        check(row.step())
        listOf(row.getLong(0), row.getLong(1), row.getLong(2))
    }
}

/** A capture result for a telemetry line: the record's state, failure and counts, or the bare answer. */
internal fun bulk512Describe(result: LibraryCaptureResult): String = when (result) {
    is LibraryCaptureResult.Recorded -> with(result.snapshot) {
        "result=Recorded state=$state failure=$failure expected=$expectedCount captured=$capturedCount visited=$visitedCount"
    }
    is LibraryCaptureResult.Unknown -> "result=Unknown operation=${result.operationId}"
    else -> "result=${result::class.simpleName}"
}

/** One telemetry line for the root to read from the instrumentation stream; an observation, never a pass. */
internal fun bulk512Emit(line: String) = InstrumentationRegistry.getInstrumentation()
    .sendStatus(0, Bundle().apply { putString("stream", "\nBULK512 $line\n") })
