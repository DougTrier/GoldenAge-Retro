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
import androidx.room.PooledConnection

/** The production search path does not run diagnostic SQL or profiling. */
@Suppress("UNUSED_PARAMETER")
internal object OdinSearchProfile {
    fun seedOptions(context: Context) = LibraryIndexedSearch.SeedOptions()
    suspend fun <T> run(name: String, work: suspend () -> T): T = work()
    suspend inline fun <T> time(label: String, work: () -> T): T = work()
    suspend fun plan(db: PooledConnection, label: String, sql: String) = Unit
    suspend fun sqlite(db: PooledConnection) = Unit
}
