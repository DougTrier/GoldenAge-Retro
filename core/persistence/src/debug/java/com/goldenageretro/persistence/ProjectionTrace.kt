/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.util.Log
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext

/** Process-local timing IDs, with no file, game, action or store identities in the log. */
internal object ProjectionTrace {
    private class Timing(var calls: Int = 0, var nanos: Long = 0, var maxNanos: Long = 0)
    private data class ReadKey(val sql: String, val arguments: List<String>)
    private class QueryCensus {
        val keys = HashSet<ReadKey>()
        val timings = linkedMapOf<String, Timing>()
        var omitted = 0
    }
    private class Sample(val id: Long) {
        var phase = "unqualified"
        val timings = linkedMapOf<String, Timing>()
        var census: QueryCensus? = null
    }
    private val sequence = AtomicLong()
    private val current = ThreadLocal<Sample>()
    private val phases = setOf("select_seed", "select_expand", "select_graph", "select_validate", "suppress")

    suspend fun <T> transaction(block: suspend () -> T): T {
        val sample = Sample(sequence.incrementAndGet())
        var returned = false
        try {
            return withContext(current.asContextElement(sample)) { block() }.also { returned = true }
        } finally {
            val writer = sample.timings["writer.transaction"]?.maxNanos ?: 0L
            if (sample.phase in phases || writer >= 500_000_000L) {
                val timings = sample.timings.entries.joinToString(" ") { (label, t) ->
                    "$label=${t.calls},${t.nanos / 1000},${t.maxNanos / 1000}"
                }
                Log.i("GoldenageScan", "projection.tx id=${sample.id} phase=${sample.phase} returned=$returned $timings")
            }
        }
    }

    fun phase(phase: String) { current.get()?.phase = phase }

    inline fun <T> graph(block: () -> T): T {
        beginGraph()
        try { return block() } finally { finishGraph() }
    }

    fun beginGraph() { current.get()?.census = QueryCensus() }

    fun finishGraph() {
        val sample = current.get() ?: return
        val census = sample.census ?: return
        sample.census = null
        val timings = census.timings.entries.joinToString(" ") { (label, timing) ->
            "$label=${timing.calls},${timing.nanos / 1000},${timing.maxNanos / 1000}"
        }
        Log.i("GoldenageScan", "projection.queries id=${sample.id} distinct=${census.keys.size} omitted=${census.omitted} $timings")
    }

    inline fun <T> graphRead(table: String, sql: String, arguments: List<String>, block: () -> T): T {
        val repeat = classifyRead(sql, arguments) ?: return block()
        val started = System.nanoTime()
        try { return block() } finally { finishRead(table, repeat, System.nanoTime() - started) }
    }

    fun classifyRead(sql: String, arguments: List<String>): Boolean? {
        val census = current.get()?.census ?: return null
        val key = ReadKey(sql, arguments.toList())
        if (key in census.keys) return true
        if (census.keys.size == 4096) {
            census.omitted++
            return false
        }
        census.keys.add(key)
        return false
    }

    fun finishRead(table: String, repeat: Boolean, duration: Long) {
        val census = current.get()?.census ?: return
        record(census.timings, "$table.all", duration)
        if (repeat) record(census.timings, "$table.repeat", duration)
    }

    inline fun <T> time(label: String, block: () -> T): T {
        val started = start()
        try { return block() } finally { elapsed(label, started) }
    }

    fun start(): Long = if (current.get() == null) 0L else System.nanoTime()

    fun elapsed(label: String, started: Long) {
        if (started == 0L) return
        val sample = current.get() ?: return
        val duration = System.nanoTime() - started
        record(sample.timings, label, duration)
    }

    private fun record(timings: MutableMap<String, Timing>, label: String, duration: Long) {
        val timing = timings.getOrPut(label) { Timing() }
        timing.calls++
        timing.nanos += duration
        timing.maxNanos = maxOf(timing.maxNanos, duration)
    }

    /** Room can prepare transaction statements before a particular advance. Classify once, time at step. */
    fun sqliteOperation(sql: String): String? = when {
        sql.startsWith("BEGIN ", ignoreCase = true) -> "sqlite.begin"
        sql.startsWith("END ", ignoreCase = true) || sql.equals("END", ignoreCase = true) ||
            sql.startsWith("COMMIT", ignoreCase = true) -> "sqlite.commit"
        sql.startsWith("ROLLBACK", ignoreCase = true) -> "sqlite.rollback"
        else -> null
    }
}
