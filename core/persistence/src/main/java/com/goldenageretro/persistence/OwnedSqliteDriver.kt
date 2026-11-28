/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_FULLMUTEX
import androidx.sqlite.driver.bundled.SQLITE_OPEN_NOFOLLOW
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READWRITE

/**
 * Owns native connections even when Room fails before admitting them to its pool.
 * Close Room first, then this owner, after operations/leases drain. No SQL interception,
 * extra pool, schema repair or changed transaction policy; INV-89/INV-113 recovery stays fenced.
 * Public only for the existing persistence/security module boundary, not a consumer database API.
 * Existing-only mode requires a caller-validated canonical path and refuses creation/final symlinks.
 */
class OwnedSqliteDriver(private val existingOnly: Boolean = false) : SQLiteDriver, AutoCloseable {
    private val driver = BundledSQLiteDriver()
    private val guard = Any()
    private val connections = mutableSetOf<OwnedConnection>()
    private var closed = false

    /** Open under this lifetime owner; reject closure/connection pressure before native allocation. */
    override fun open(fileName: String): SQLiteConnection = synchronized(guard) {
        check(!closed) { "Owned database driver is closed" }
        check(connections.size < MAX_CONNECTIONS) { "Owned database connection bound reached" }
        val connection = if (existingOnly) driver.open(fileName,
            SQLITE_OPEN_READWRITE or SQLITE_OPEN_NOFOLLOW or SQLITE_OPEN_FULLMUTEX) else driver.open(fileName)
        ScanTrace.detail("sql.connection_open")
        OwnedConnection(connection).also { connections.add(it) }
    }

    /** Attempt every owned close; preserve the first error and allow retry of failed closes. */
    override fun close(): Unit = synchronized(guard) {
        closed = true
        var failure: Exception? = null
        for (connection in connections.toList()) {
            try { connection.close() } catch (error: Exception) {
                if (failure == null) failure = error else failure.addSuppressed(error)
            }
        }
        failure?.let { throw it }
    }

    /** Pool closure and final driver drainage share exactly one successful native close. */
    private inner class OwnedConnection(private val delegate: SQLiteConnection) : SQLiteConnection by delegate {
        override fun prepare(sql: String): androidx.sqlite.SQLiteStatement = ScanTrace.statement(delegate.prepare(sql), sql)

        override fun close() = synchronized(guard) {
            if (this in connections) {
                delegate.close()
                connections.remove(this)
            }
            Unit
        }
    }

    private companion object {
        // One writer/four Room readers plus bounded failed-open margin; never accumulate orphan connections.
        const val MAX_CONNECTIONS = 8
    }
}
