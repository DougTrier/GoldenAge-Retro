/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/**
 * Debug-only scan trace: which stage ended a scan and why, as fixed tags. Never a file name, path, URI or count of a
 * user's games (CODE-QUALITY logging rule). Added 2026-09-25 to locate the Odin nested-folder refusal.
 */
internal object ScanTrace {
    private data class DetailMark(val wallMs: Long, val cpuMs: Long, val allocated: Long,
        val gcCount: Long?, val gcMs: Long?, val blockingCount: Long?, val blockingMs: Long?)
    @Volatile private var detailMark: DetailMark? = null
    private val detailCounts = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    private val explained = HashSet<String>()
    private val providerActive = java.util.concurrent.atomic.AtomicInteger()
    private val providerPeak = java.util.concurrent.atomic.AtomicInteger()

    fun providerStart() {
        val active = providerActive.incrementAndGet()
        providerPeak.accumulateAndGet(active, ::maxOf)
    }

    fun providerEnd() {
        providerActive.decrementAndGet()
    }

    fun providerGrantBucket(): String = when (providerActive.get()) {
        in 0..8 -> "01_08"
        in 9..16 -> "09_16"
        in 17..24 -> "17_24"
        in 25..32 -> "25_32"
        in 33..40 -> "33_40"
        else -> "41_48"
    }

    private fun runtimeCounter(name: String): Long? = android.os.Debug.getRuntimeStat(name)?.toLongOrNull()

    private fun mark(): DetailMark = DetailMark(android.os.SystemClock.elapsedRealtime(),
        android.os.Process.getElapsedCpuTime(), runtimeCounter("art.gc.bytes-allocated") ?: 0,
        runtimeCounter("art.gc.gc-count"), runtimeCounter("art.gc.gc-time"),
        runtimeCounter("art.gc.blocking-gc-count"), runtimeCounter("art.gc.blocking-gc-time"))

    fun formatInspectionWorkers(cache: java.io.File): Int =
        listOf(2, 4, 8, 32, 48, 64).singleOrNull { java.io.File(cache, "ga-inspection-workers-$it").isFile } ?: 1

    fun formatWriteGroup(cache: java.io.File): Int =
        when {
            java.io.File(cache, "ga-format-write-group-16").isFile -> 16
            java.io.File(cache, "ga-format-write-group-12").isFile -> 12
            else -> 8
        }

    fun formatWriteBudget(cache: java.io.File): Long =
        if (java.io.File(cache, "ga-format-write-budget-100").isFile) 100L else 200L

    fun maxDetail(label: String, value: Long) {
        if (detailMark != null) {
            detailCounts.getOrPut(label) { java.util.concurrent.atomic.AtomicLong() }.accumulateAndGet(value, ::maxOf)
        }
    }

    inline fun <T> formatBatchTransaction(enabled: Boolean, block: () -> T): T {
        if (!enabled) return block()
        val start = System.nanoTime()
        var committed = false
        try {
            val result = block()
            committed = true
            return result
        } finally {
            val spent = (System.nanoTime() - start) / 1_000
            android.util.Log.i("GoldenageScan", "format-batch-transaction us=$spent committed=$committed")
        }
    }

    fun detailStart() {
        detailCounts.clear()
        providerPeak.set(0)
        synchronized(explained) { explained.clear() }
        detailMark = mark()
    }

    fun detail(label: String, count: Long = 1) {
        if (detailMark != null) detailCounts.getOrPut(label) { java.util.concurrent.atomic.AtomicLong() }.addAndGet(count)
    }

    @Volatile private var walking = false

    fun walkStarted(): Long = if (walking) System.nanoTime() else 0L

    fun walkElapsed(label: String, startNs: Long) {
        if (startNs != 0L) duration(label, System.nanoTime() - startNs)
    }

    fun walkBatch(kind: String, rows: Int, children: Int) {
        if (walking) {
            detail("walk.batch.$kind.$rows")
            detail("walk.batch_children.$kind", children.toLong())
        }
    }

    fun statement(native: androidx.sqlite.SQLiteStatement, sql: String): androidx.sqlite.SQLiteStatement {
        detail("sql.prepare")
        val projectionOperation = ProjectionTrace.sqliteOperation(sql)
        val operation = if (walking) when {
            sql.startsWith("BEGIN", ignoreCase = true) -> "walk.sql.begin"
            sql.startsWith("END ", ignoreCase = true) || sql.equals("END", true) ||
                sql.startsWith("COMMIT", ignoreCase = true) -> "walk.sql.commit"
            sql.startsWith("ROLLBACK", ignoreCase = true) -> "walk.sql.rollback"
            sql.startsWith("PRAGMA wal_checkpoint", ignoreCase = true) -> "walk.sql.checkpoint_explicit"
            sql.startsWith("PRAGMA wal_autocheckpoint", ignoreCase = true) -> "walk.sql.configure_autocheckpoint"
            sql.startsWith("INSERT INTO scan_observation(") -> "walk.sql.insert_observation"
            sql.startsWith("INSERT INTO scan_frontier(") -> "walk.sql.insert_frontier"
            sql.startsWith("UPDATE scan_frontier SET state = 'complete'") -> "walk.sql.complete_frontier"
            sql.startsWith("UPDATE scan_frontier SET state = ?, leaseToken = ?") -> "walk.sql.claim_frontier"
            sql.startsWith("INSERT INTO scan_admission_checkpoint") ||
                sql.startsWith("UPDATE scan_admission_checkpoint") ||
                sql.startsWith("DELETE FROM scan_admission_checkpoint") -> "walk.sql.admission_checkpoint_write"
            else -> null
        } else null
        return object : androidx.sqlite.SQLiteStatement by native {
            private var first = true
            override fun step(): Boolean {
                if (first) {
                    first = false
                    detail("sql.execution")
                }
                return if (projectionOperation != null) ProjectionTrace.time(projectionOperation) {
                    if (operation != null) time(operation) { native.step() } else native.step()
                } else if (operation != null) time(operation) { native.step() } else native.step()
            }
            override fun reset() {
                native.reset()
                first = true
            }
        }
    }

    suspend fun plan(db: androidx.room.PooledConnection, name: String, sql: String) {
        if (detailMark == null || !synchronized(explained) { explained.add(name) }) return
        db.usePrepared("EXPLAIN QUERY PLAN $sql") { stmt ->
            while (stmt.step()) android.util.Log.i("GoldenageScan", "plan $name " + stmt.getText(3))
        }
    }

    private fun detailReport(stage: String) {
        val before = detailMark ?: return
        val now = mark()
        val stats = detailCounts.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}=${it.value.getAndSet(0)}" }
        fun delta(after: Long?, prior: Long?) = if (after == null || prior == null) "unavailable" else (after - prior).toString()
        android.util.Log.i("GoldenageScan", "$stage art gcCount=${delta(now.gcCount, before.gcCount)}" +
            " gcMs=${delta(now.gcMs, before.gcMs)} blockingCount=${delta(now.blockingCount, before.blockingCount)}" +
            " blockingMs=${delta(now.blockingMs, before.blockingMs)}")
        android.util.Log.i("GoldenageScan", "$stage detail wallMs=${now.wallMs - before.wallMs}" +
            " cpuMs=${now.cpuMs - before.cpuMs} allocatedBytes=${now.allocated - before.allocated}" +
            " format.provider_peak=${providerPeak.getAndSet(providerActive.get())} $stats")
        detailMark = now
    }

    fun detailEnd() {
        walking = false
        detailReport("tail")
        detailMark = null
    }

    /** Stage start, for per-stage throughput on real devices (Doug: "a true throughput rate on the odin"). */
    fun elapsed(label: String, start: Long) = duration(label, System.nanoTime() - start)

    fun writerHeld(start: Long) {
        val spent = System.nanoTime() - start
        duration("writer.lock_scope", spent)
        maxDetail("writer.strict_hold_us", (spent + 999) / 1000)
    }

    fun began(stage: String) {
        if (stage == "staging") walking = true
        android.util.Log.i("GoldenageScan", "$stage begin")
    }

    fun ended(stage: String, outcome: Any) {
        android.util.Log.w("GoldenageScan", "$stage -> $outcome")
    }

    /** Where a stage's time goes (IMP-06.09 profiling): calls and total time per fixed label, logged by [report]. */
    @PublishedApi internal val totals = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLongArray>()

    inline fun <T> time(label: String, block: () -> T): T {
        val start = System.nanoTime()
        try { return block() } finally {
            duration(label, System.nanoTime() - start)
        }
    }

    @PublishedApi internal fun duration(label: String, spent: Long) {
        val row = totals.getOrPut(label) { java.util.concurrent.atomic.AtomicLongArray(3) }
        row.incrementAndGet(0); row.addAndGet(1, spent)
        // The longest single call: a scan transaction's length bounds how long a navigation write can wait (PD-16).
        row.accumulateAndGet(2, spent) { old, new -> maxOf(old, new) }
    }

    /** Event counts a test can read after a scan; unlike [totals], a stage report never clears them. */
    val counters = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()

    fun count(label: String) { counters.getOrPut(label) { java.util.concurrent.atomic.AtomicLong() }.incrementAndGet() }

    fun report(stage: String) {
        if (stage == "walk") walking = false
        for ((label, row) in totals.entries.sortedBy { it.key })
            android.util.Log.i("GoldenageScan", "$stage time $label calls=${row.get(0)} ms=${row.get(1) / 1_000_000} maxMs=${row.get(2) / 1_000_000}")
        totals.clear()
        detailReport(stage)
    }
}
