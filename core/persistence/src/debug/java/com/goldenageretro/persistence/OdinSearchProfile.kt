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
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.room.PooledConnection
import java.io.File
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/** Temporary diagnostic in the isolated Odin test package. */
internal class OdinSearchProfile : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<OdinSearchProfile> {
        private const val TAG = "GaOdinProfile"

        fun seedOptions(context: Context) = LibraryIndexedSearch.SeedOptions(
            shareSource = !File(context.cacheDir, "ga-profile-batch-only").isFile,
            setBased = !File(context.cacheDir, "ga-set-use-pages").isFile,
            proveNoTargets = !File(context.cacheDir, "ga-set-read-targets").isFile,
        )

        suspend fun <T> run(name: String, work: suspend () -> T): T {
            val stats = OdinSearchProfile()
            val before = Debug.getRuntimeStats()
            val begin = SystemClock.elapsedRealtimeNanos()
            Log.i(TAG, "begin $name ns=$begin")
            try { return withContext(stats) { work() } }
            finally {
                val end = SystemClock.elapsedRealtimeNanos()
                val after = Debug.getRuntimeStats()
                val runtime = listOf("art.gc.bytes-allocated", "art.gc.bytes-freed", "art.gc.gc-count",
                    "art.gc.gc-time", "art.gc.blocking-gc-count", "art.gc.blocking-gc-time").mapNotNull { key ->
                    val start = before[key]?.toLongOrNull()
                    val stop = after[key]?.toLongOrNull()
                    if (start == null || stop == null) null else "$key=${stop-start}"
                }
                Log.i(TAG, "end $name ns=$end elapsedNs=${end-begin} ${runtime.joinToString(" ")}")
                for ((label, value) in stats.data.entries.sortedBy { it.key }) {
                    Log.i(TAG, "metric $name $label count=${value[0]} elapsedNs=${value[1]} maxNs=${value[2]}")
                }
            }
        }

        suspend inline fun <T> time(label: String, work: () -> T): T {
            val stats = currentCoroutineContext()[Key] ?: return work()
            val begin = SystemClock.elapsedRealtimeNanos()
            return try { work() } finally { stats.record(label, SystemClock.elapsedRealtimeNanos() - begin) }
        }

        suspend fun plan(db: PooledConnection, label: String, sql: String) {
            val stats = currentCoroutineContext()[Key] ?: return
            if (!stats.plans.add(label)) return
            val rows = db.usePrepared("EXPLAIN QUERY PLAN $sql") { stmt ->
                buildList { while (stmt.step()) add(stmt.getText(3)) }
            }
            Log.i(TAG, "plan $label ${rows.joinToString(" | ")}")
        }

        suspend fun sqlite(db: PooledConnection) {
            if (currentCoroutineContext()[Key] == null) return
            val journal = db.usePrepared("PRAGMA journal_mode") { row -> if (row.step()) row.getText(0) else "unknown" }
            val sqlite = db.usePrepared("SELECT sqlite_version()") { row -> if (row.step()) row.getText(0) else "unknown" }
            Log.i(TAG, "sqlite version=$sqlite journal=$journal")
        }
    }

    private val plans = HashSet<String>()
    private val data = HashMap<String, LongArray>()
    @PublishedApi internal fun record(label: String, ns: Long) {
        val value = data.getOrPut(label) { LongArray(3) }
        value[0]++
        value[1] += ns
        value[2] = maxOf(value[2], ns)
    }
}
