/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.content.Context
import androidx.sqlite.SQLiteConnection
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Common database capture boundary for portable backup records. Callback data must remain private until return.
 * Ordinary writes may continue; any intervening commit rejects the capture. No SQL transaction spans the callback.
 */
object LibraryBackupCapture {
    /** Rejects a changed capture with IOException; cancellation and callback failures propagate after cleanup. */
    suspend fun <T> capture(context: Context, read: suspend () -> T): T =
        DurableStore.open(context.applicationContext, "goldenage-retro.db").backupCapture(read)
}

/** Same open read-only connection for both stamps; store replacement/close is fenced by the caller's reader lease. */
internal object BackupDatabaseFence {
    suspend fun <T> capture(file: File, read: suspend () -> T): T = DatabaseGenerations.readOnly(file).use { monitor ->
        val before = version(monitor)
        coroutineContext.ensureActive()
        val value = read()
        coroutineContext.ensureActive()
        if (version(monitor) != before) throw IOException("Database changed during backup capture")
        value
    }
    private fun version(connection: SQLiteConnection): Long = connection.prepare("PRAGMA main.data_version").use {
        check(it.step() && !it.isNull(0)) { "Backup data version unavailable" }
        val value = it.getLong(0)
        check(value >= 0 && !it.step()) { "Invalid backup data version" }
        value
    }
}
