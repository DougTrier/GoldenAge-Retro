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
import android.os.SystemClock
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * One measured series (baseline 197): the first sample kept apart from the subsequent [samples], which are copied and
 * sorted here, never trusted or changed in the caller's order. Observations only: no budget is a threshold here, and
 * an emulator debug run qualifies nothing.
 *
 * Quantiles use the nearest-rank convention (baseline 198, B-197-2): the p-th value is the sorted sample at rank
 * ceil(N·p/100), so p95 of five samples is the fifth. Durations are Long nanoseconds (finite by type) and must be
 * nonnegative, with at least one subsequent sample.
 */
internal class LargeSamples(val label: String, val first: Long, samples: LongArray) {
    val rest: LongArray = samples.copyOf().also { it.sort() }

    init {
        require(rest.isNotEmpty()) { "A series needs at least one subsequent sample" }
        require(first >= 0 && rest.all { it >= 0 }) { "A duration cannot be negative" }
    }

    val p50: Long get() = nearestRank(MEDIAN)
    val p95: Long get() = nearestRank(TAIL)
    val max: Long get() = rest.last()

    private fun nearestRank(percent: Int): Long = rest[(rest.size * percent + PERCENT - 1) / PERCENT - 1]

    companion object {
        /** The disclosed convention, reported with every series. */
        const val CONVENTION = "nearest_rank"
        private const val PERCENT = 100
        private const val MEDIAN = 50
        private const val TAIL = 95
    }
}

/** [action] timed once first, then [count] more times; [verify] binds every sample's outcome before it counts. */
internal suspend fun <T> largeSamples(label: String, count: Int, action: suspend () -> T,
    verify: (T) -> Unit): LargeSamples {
    suspend fun one(): Long {
        val start = SystemClock.elapsedRealtimeNanos()
        val result = action()
        val elapsed = SystemClock.elapsedRealtimeNanos() - start
        verify(result)
        return elapsed
    }
    val first = one()
    val rest = LongArray(count) { 0L }
    for (index in 0 until count) rest[index] = one()
    rest.sort()
    return LargeSamples(label, first, rest)
}

/**
 * The executed plan of one bounded out-of-view statement exactly as the reader runs it (production text through
 * [LibraryBrowseReader.boundedIdsSql], cap bound). EXPLAIN shows structure, never the rows actually visited.
 */
internal suspend fun largePlan(store: DurableStore, predicate: String): List<String> = store.assetTransaction {
    usePrepared("EXPLAIN QUERY PLAN ${LibraryBrowseReader.boundedIdsSql(predicate)}") {
        it.bindLong(1, LibraryBoundedRead.MAX_IDS + 1L)
        buildList { while (it.step()) add(it.getText(3)) }
    }
}

/** The rows the executed statement returns at [cap]: its own output bound, counted, never its internal work. */
internal suspend fun largeStatementRows(store: DurableStore, predicate: String, cap: Long): Long =
    store.assetTransaction {
        usePrepared(LibraryBrowseReader.boundedIdsSql(predicate)) {
            it.bindLong(1, cap)
            var rows = 0L
            while (it.step()) rows++
            rows
        }
    }

/**
 * The bounded REMOVED shape (193 C1, F4) on a large fixture: starts from the shown head, searches its entries by
 * browse id through an index, and never scans every build's entries. Retained other-head rows keep a scan visible.
 */
internal fun assertLargeHeadFirst(plan: List<String>) {
    fun uses(line: String, table: String, alias: String) =
        table in line || Regex("^(SCAN|SEARCH) $alias( |$)").containsMatchIn(line)
    val cte = Regex("^(SCAN|SEARCH) (ids|up|u)( |$)")
    val tables = plan.filter { it.startsWith("SCAN") || it.startsWith("SEARCH") }.filterNot(cte::containsMatchIn)
    assertTrue("the executed REMOVED read starts from the shown list's head: $plan",
        tables.firstOrNull()?.let { uses(it, "library_browse_head", "h") } == true)
    assertTrue("its entries are searched by browse id through an index: $plan", tables.any {
        it.startsWith("SEARCH") && uses(it, "library_browse_entry", "e") && "browseId=" in it &&
            ("INDEX" in it || "PRIMARY KEY" in it)
    })
    assertTrue("never a scan of every build's entries: $plan",
        tables.none { it.startsWith("SCAN") && uses(it, "library_browse_entry", "e") })
}

/**
 * Damages exactly one owned head entry's id on a separate raw connection whose foreign keys are off for that
 * connection only (192/193 C1 pattern), keeping its length; a refused damage is a prerequisite red.
 */
internal fun largeDamage(library: LargeLibrary, row: Long) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val file = DatabaseGenerations.activeFile(context, library.f.name)
    BundledSQLiteDriver().open(file.path).use { db ->
        db.execSQL("PRAGMA busy_timeout=5000")
        db.execSQL("PRAGMA foreign_keys=OFF")
        db.prepare("UPDATE library_browse_entry SET gameId=substr(gameId,1,35)||'z' WHERE rowid=?").use {
            it.bindLong(1, row); it.step()
        }
        assertEquals("prerequisite: exactly one owned row is damaged", 1L,
            db.prepare("SELECT changes()").use { check(it.step()); it.getLong(0) })
    }
}

/**
 * Scoped telemetry lines for root to bind (baseline 197): every value is an observation of one run, labeled
 * synthetic, query-only, emulator or debug as it is; the bundled driver exposes no scanstatus, so none is reported.
 */
internal class LargeLibraryReport(private val library: LargeLibrary) {
    fun emit(line: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("stream", "\nLARGE_LIBRARY_197 scale=${library.shape.scale} $line\n")
        })
    }

    fun series(samples: LargeSamples) = emit("query=${samples.label} firstNanos=${samples.first} " +
        "samples=${samples.rest.size} quantile=${LargeSamples.CONVENTION} p50Nanos=${samples.p50} " +
        "p95Nanos=${samples.p95} maxNanos=${samples.max} scope=query_only_emulator_debug")

    fun plan(label: String, plan: List<String>) = emit("plan=$label explain=${plan.joinToString(" | ")} " +
        "scanstatus=UNAVAILABLE")

    /** Driver SQLite version, writer PRAGMAs, file bytes and row counts, read without changing any of them. */
    suspend fun environment(stage: String) {
        val pragmas = library.store.assetTransaction {
            listOf("SELECT sqlite_version()", "PRAGMA journal_mode", "PRAGMA synchronous", "PRAGMA foreign_keys",
                "PRAGMA page_size", "PRAGMA page_count", "PRAGMA wal_autocheckpoint").map { sql ->
                usePrepared(sql) { check(it.step()); it.getText(0) }
            }
        }
        val file = DatabaseGenerations.activeFile(InstrumentationRegistry.getInstrumentation().targetContext,
            library.f.name)
        emit("stage=$stage sqlite=${pragmas[0]} journal=${pragmas[1]} synchronous=${pragmas[2]} " +
            "foreignKeys=${pragmas[3]} pageSize=${pragmas[4]} pages=${pragmas[5]} walAutocheckpoint=${pragmas[6]} " +
            "dbBytes=${file.length()} walBytes=${File(file.path + "-wal").length()} " +
            "headRows=${library.headCount()} allEntryRows=${library.f.count("library_browse_entry")} " +
            "clock=${library.clock()} syntheticPreparationNanos=${library.preparationNanos} " +
            "preparation=synthetic_not_scanner_throughput")
    }
}
