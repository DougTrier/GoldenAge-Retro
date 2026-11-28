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
import android.os.Bundle
import android.os.SystemClock
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * PD-16 navigation load: the measured bound this project has been missing.
 *
 * [docs/critical/PERSISTENCE-DESIGN.md] requires continuous scrolling and typing to stay within a measured
 * bound under healthy storage while a background import runs. Every other PD-16 behaviour already
 * has an asserting test; only the measurement did not exist, which is why PD-16 stood as PARTIAL
 * in [docs/critical/PD-FIXTURE-MAPPING.md] while IMP-15.06 stayed open.
 *
 * The fixture runs a writer thread importing library rows in IMMEDIATE transactions, the way a
 * background scan publishes, while the measured thread writes navigation checkpoints the way a
 * moving cursor does. Both contend for the same WAL database, so the checkpoint write competes
 * with the import for the write lock rather than running on an idle file.
 *
 * **The background load is bounded to exactly one import batch per measured sample.** A first
 * version let the writer run freely until stopped, which was wrong in a way worth recording: a
 * slower measured thread lengthened the window, which let the writer import more, which increased
 * contention further. The load became a function of the measurement's own slowness, so the result
 * depended on host load rather than on the code. Observed 2026-09-24 — a run sharing the machine
 * with six booting emulators imported six times as much and reported a 2,458 ms worst case against
 * 539.9 ms on an idle host. Pacing the writer makes the contention constant and the result
 * comparable between runs.
 *
 * Bounded load is also the realistic model: real scans are bounded by provider budgets and
 * backpressure under SCANNING-AND-PROVIDER-BUDGETS.md, not free-running. The unbounded variant
 * remains interesting as ABUSE-class telemetry under the owner qualification directive, but it
 * cannot serve as a gate while its result depends on the host.
 *
 * Scope: SQL and write-lock contention only. No Room, session, provider, UI or frame cost is
 * included, so this is not a frame-time or input-latency result and does not qualify a
 * requirement. Healthy storage means an ordinary emulator or device filesystem with no injected
 * fault; PD-07 owns the faulted cases. Numbers are reported as telemetry and the assertion is
 * deliberately the design bound, not a tightened regression threshold tuned to one machine.
 *
 * Accounting (baseline 145): measured progress counts only batches completed in the measured window beyond the
 * warm-up permits, so warm-up work alone can never prove it. The writer's own failure is raised, not lost on its
 * thread, and the task's database is deleted only once the writer has actually ended. BEGIN IMMEDIATE, the
 * transaction's statements and COMMIT are timed inside the unchanged whole-operation time, as telemetry only.
 */
@RunWith(AndroidJUnit4::class)
class NavigationLoadScaleTest {
    private val boundNanos = 500_000_000L
    private val ceilingNanos = 1_000_000_000L
    private val samples = 201
    private val importBatch = 250

    @Test fun navigationCheckpointsStayWithinBoundWhileABackgroundImportWrites() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "navigation-load-scale-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        // One permit released per measured sample: the writer performs exactly as much work as
        // there are measurements, so contention cannot scale with how slow the measurement is.
        val writer = writerFor(file, autocheckpoint = true)
        withOwnedWriter(writer, JOIN_MILLIS, file.path, { context.deleteDatabase(name) }) {
            BundledSQLiteDriver().open(file.path).use { db ->
                execute(db, "PRAGMA journal_mode=WAL")
                schema(db)
                assertEquals("WAL expected", "wal", singleText(db, "PRAGMA journal_mode"))
            }
            writer.start()
            val result = measureUnderLoad(file, writer, autocheckpoint = true) { db, measured ->
                report(db, file, measured)
            }
            assertWithinBound(result.sorted)
        }
    }

    /**
     * Diagnostic for the tail observed by the measurement above: a sub-millisecond median beside a
     * near-second maximum looks like an occasional blocking event rather than general slowness.
     * WAL auto-checkpointing is one candidate: SQLite checkpoints automatically at roughly 1000 WAL
     * pages, run by a committing connection, so a sustained import crosses that threshold
     * repeatedly. Busy waits on the write lock, the scheduling of the two connections, the host
     * and the storage are others, and they can act together.
     *
     * This runs the same paced workload with `wal_autocheckpoint` on and then off and reports both
     * distributions, each with its BEGIN IMMEDIATE, statement and COMMIT phase times. These are
     * observations, not proof of a cause: a tail that shrinks or persists with auto-checkpoint
     * off, or a phase that dominates, neither confirms nor excludes checkpointing or any other
     * cause, because concurrency and host effects still vary between and within runs.
     *
     * Deliberately asserts nothing about the bound. It is a measurement that exists to answer a
     * question, and a diagnostic that fails the build would be tuned rather than read. Disabling
     * auto-checkpoint here is a property of the fixture connection only; no product behaviour is
     * changed by this test. Its load preconditions are the measurement's own (baseline 145): the import progressed
     * in warm-up and in the measured window, stayed paced, and its writer neither failed nor outlived the run.
     * Since baseline 145 it also waits, as the measurement does, for the writer's first batch before measuring, so
     * its results are not comparable with diagnostic results recorded before that change.
     */
    @Test fun walAutocheckpointIsOrIsNotTheSourceOfTheTail() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (autocheckpoint in listOf(true, false)) diagnose(context, autocheckpoint)
    }

    private fun diagnose(context: Context, autocheckpoint: Boolean) {
        val name = "navigation-load-diag-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        val writer = writerFor(file, autocheckpoint)
        withOwnedWriter(writer, JOIN_MILLIS, file.path, { context.deleteDatabase(name) }) {
            BundledSQLiteDriver().open(file.path).use { db ->
                execute(db, "PRAGMA journal_mode=WAL")
                schema(db)
            }
            writer.start()
            val result = measureUnderLoad(file, writer, autocheckpoint) { _, measured ->
                diagnosticReport(file, autocheckpoint, measured)
            }
            assertTrue("diagnostic collected no samples", result.sorted.isNotEmpty())
        }
    }

    /** The background import on its own connection, as before: busy timeout 5000 ms, auto-checkpoint as asked. */
    private fun writerFor(file: File, autocheckpoint: Boolean) = PacedWriter(importBatch) {
        SqliteWriter(BundledSQLiteDriver().open(file.path), autocheckpoint)
    }

    private inner class SqliteWriter(private val db: SQLiteConnection, autocheckpoint: Boolean) : WriterSession {
        init {
            // A pragma failure stays the raised failure; a failed close travels with it as suppressed.
            keepingFailure(cleanup = { db.close() }) {
                execute(db, "PRAGMA busy_timeout=5000")
                if (!autocheckpoint) execute(db, "PRAGMA wal_autocheckpoint=0")
            }
        }

        override fun importBatch(from: Int) = this@NavigationLoadScaleTest.importBatch(db, from)
        override fun close() = db.close()
    }

    /** The measured samples, each sample's whole time in sample order, the import window and the phase times. */
    private class MeasuredRun(val whole: LongArray, val window: ImportWindow, val phases: PhaseTimes) {
        val sorted: LongArray = whole.sortedArray()
    }

    /**
     * Five discarded warm-up writes, then [samples] measured checkpoint writes, one writer permit each, on the
     * measuring connection. The import must have progressed in warm-up and beyond its warm-up permits in the
     * measured window, stayed paced and not failed; every sample's phases must be accounted. [report] runs on the
     * still-open connection.
     */
    private fun measureUnderLoad(file: File, writer: PacedWriter, autocheckpoint: Boolean,
        report: (SQLiteConnection, MeasuredRun) -> Unit): MeasuredRun =
        BundledSQLiteDriver().open(file.path).use { db ->
            execute(db, "PRAGMA busy_timeout=5000")
            if (!autocheckpoint) execute(db, "PRAGMA wal_autocheckpoint=0")
            // Discard the first writes so connection warm-up is not charged to the bound.
            repeat(WARM_UPS) { writer.release(); checkpoint(db, it, warmUp = true) }
            awaitWarmUpProgress(writer)
            val start = writer.completedBatches
            val phases = PhaseTimes(samples)
            val whole = LongArray(samples) { sample ->
                writer.release()
                val begin = SystemClock.elapsedRealtimeNanos()
                checkpoint(db, sample, warmUp = false, phases)
                SystemClock.elapsedRealtimeNanos() - begin
            }
            val result = MeasuredRun(whole, ImportWindow(start, writer.completedBatches, WARM_UPS, importBatch), phases)
            writer.rethrowFailure()
            assertMeasuredLoad(result.window)
            phases.assertAccounted(whole)
            report(db, result)
            result
        }

    private fun awaitWarmUpProgress(writer: PacedWriter) {
        // Releasing a permit is not the same as the writer having written. The writer
        // opens with a five-second busy timeout, so if this connection holds the write
        // lock for the whole window it can block throughout and finish nothing, leaving
        // the bound measured against an idle database. Observed on API 37 while API 30
        // happened to win the race. Wait for real progress before measuring anything.
        writer.awaitBatches(1L, PROGRESS_WAIT_MILLIS)
        writer.rethrowFailure()
        assertTrue("Background import never completed a batch during warm-up; the bound " +
            "would be measured against an idle database", writer.completedBatches > 0L)
    }

    private fun assertMeasuredLoad(window: ImportWindow) {
        // The original message; the window's batches are in the report line.
        assertTrue("Background import made no progress during the measured window; " +
            "the bound would be measured against an idle database", window.measuredRows > 0)
        // The load is paced, so the work done must be within one batch of the sample
        // count. A large excess would mean the pacing broke and the run is not comparable.
        val batches = window.endBatches
        assertTrue("Paced import ran away: $batches batches for ${samples + 5} permits. " +
            "The measurement is only comparable between runs while the load is bounded",
            batches <= samples + 5L)
    }

    private fun assertWithinBound(measured: LongArray) {
        val last = measured.size - 1
        val p95 = measured[(last * 95) / 100]
        assertTrue("PD-16 navigation bound exceeded under background import: " +
            "p95=${p95 / 1_000_000}ms max=${measured[last] / 1_000_000}ms bound=" +
            "${boundNanos / 1_000_000}ms", p95 < boundNanos)
        // The owner reviewed the first run and accepted it: p50 0.081ms, p95 0.240ms, and a
        // single outlier of 539.9ms against the 500ms design bound — "39.9 ms difference is
        // not a deal breaker, that is a pass". Asserting only p95 would let a future
        // regression push the worst case to any value at all, so the accepted outlier is
        // fenced by an explicit ceiling. This is not the design bound and must never be
        // presented as one; it is a regression guard around a reviewed exception.
        assertTrue("PD-16 worst-case regression ceiling exceeded: " +
            "max=${measured[last] / 1_000_000}ms ceiling=${ceilingNanos / 1_000_000}ms. " +
            "p95 is still within the ${boundNanos / 1_000_000}ms design bound, so this is a " +
            "tail regression rather than a general slowdown; investigate WAL checkpointing " +
            "and write-lock handoff before raising this number",
            measured[last] < ceilingNanos)
    }

    /**
     * One navigation checkpoint write as the real slot update does it: an immediate transaction
     * advancing the slot revision and its receipt together, so the measurement includes the
     * durable receipt rather than a bare row update. [phases], when given, receives this write's BEGIN IMMEDIATE,
     * statement and COMMIT times once it has committed. A statement or COMMIT failure stays the raised failure; a
     * failed ROLLBACK travels with it as suppressed.
     */
    private fun checkpoint(db: SQLiteConnection, sample: Int, warmUp: Boolean, phases: PhaseTimes? = null) {
        val surface = if (sample % 2 == 0) "left" else "right"
        val beginning = SystemClock.elapsedRealtimeNanos()
        execute(db, "BEGIN IMMEDIATE")
        val working = SystemClock.elapsedRealtimeNanos()
        val committing = keepingFailure(cleanup = { execute(db, "ROLLBACK") }) {
            db.prepare("INSERT INTO navigation_checkpoint VALUES ('w',?,'reading',?,?) " +
                "ON CONFLICT(workspaceId,surface,kind) DO UPDATE SET revision=excluded.revision," +
                "payload=excluded.payload").use { statement ->
                statement.bindText(1, surface)
                statement.bindLong(2, sample.toLong() + 1)
                statement.bindBlob(3, payload(sample))
                statement.step()
            }
            db.prepare("INSERT INTO navigation_receipt VALUES (?,?,1,?,?)").use { statement ->
                statement.bindText(1, "${if (warmUp) "warm" else "op"}-$surface-$sample")
                statement.bindText(2, "d$sample")
                statement.bindLong(3, sample.toLong() + 1)
                statement.bindLong(4, payload(sample).size.toLong())
                statement.step()
            }
            val commitStarted = SystemClock.elapsedRealtimeNanos()
            execute(db, "COMMIT")
            commitStarted
        }
        val committed = SystemClock.elapsedRealtimeNanos()
        phases?.record(sample, working - beginning, committing - working, committed - committing)
    }

    /**
     * A background publication batch, contending for the same write lock. A statement or COMMIT failure stays the
     * raised failure; a failed ROLLBACK travels with it as suppressed.
     */
    private fun importBatch(db: SQLiteConnection, from: Int) {
        execute(db, "BEGIN IMMEDIATE")
        keepingFailure(cleanup = { execute(db, "ROLLBACK") }) {
            db.prepare("INSERT OR REPLACE INTO library_browse_entry VALUES ('b',?,'o','g','d'," +
                "'psx','classified',0,?,'source-label',?,'E',0,?)").use { entry ->
                for (index in from until from + importBatch) {
                    val id = "%036d".format(index)
                    entry.bindText(1, id)
                    entry.bindText(2, "Game-$id"); entry.bindText(3, "Game-$id")
                    entry.bindBlob(4, key(index))
                    entry.step(); entry.reset()
                }
            }
            execute(db, "COMMIT")
        }
    }

    private fun report(db: SQLiteConnection, file: File, run: MeasuredRun) {
        val nanos = run.sorted
        val last = nanos.size - 1
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("stream", "\nNAVIGATION_LOAD_WAL procedure=PD-16 samples=${nanos.size} " +
                "importedDuringWindow=${run.window.measuredRows} boundNanos=$boundNanos " +
                "p50Nanos=${nanos[nanos.size / 2]} p95Nanos=${nanos[(last * 95) / 100]} " +
                "p99Nanos=${nanos[(last * 99) / 100]} maxNanos=${nanos[last]} " +
                "mainBytes=${file.length()} pages=${singleLong(db, "PRAGMA page_count")} " +
                "pageBytes=${singleLong(db, "PRAGMA page_size")} ${window(run)} " +
                "${run.phases.summary(run.whole)}\n")
        })
    }

    private fun diagnosticReport(file: File, autocheckpoint: Boolean, run: MeasuredRun) {
        val nanos = run.sorted
        val last = nanos.size - 1
        val walBytes = File(file.path + "-wal").length()
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("stream", "\nNAVIGATION_LOAD_DIAGNOSTIC autocheckpoint=$autocheckpoint " +
                "samples=${nanos.size} p50Nanos=${nanos[nanos.size / 2]} " +
                "p95Nanos=${nanos[(last * 95) / 100]} p99Nanos=${nanos[(last * 99) / 100]} " +
                "maxNanos=${nanos[last]} walBytes=$walBytes ${window(run)} " +
                "${run.phases.summary(run.whole)}\n")
        })
    }

    private fun window(run: MeasuredRun) = "windowStartBatches=${run.window.startBatches} " +
        "windowEndBatches=${run.window.endBatches} measuredBatches=${run.window.measuredBatches} " +
        "measuredRows=${run.window.measuredRows}"

    private fun schema(db: SQLiteConnection) {
        execute(db, "CREATE TABLE navigation_checkpoint (workspaceId TEXT NOT NULL," +
            "surface TEXT NOT NULL,kind TEXT NOT NULL,revision INTEGER NOT NULL,payload BLOB NOT NULL," +
            "PRIMARY KEY(workspaceId,surface,kind))")
        execute(db, "CREATE TABLE navigation_receipt (operationId TEXT NOT NULL PRIMARY KEY," +
            "digest TEXT NOT NULL,epoch INTEGER NOT NULL,revision INTEGER NOT NULL," +
            "encodedBytes INTEGER NOT NULL)")
        execute(db, "CREATE TABLE library_browse_entry (browseId TEXT NOT NULL,gameId TEXT NOT NULL," +
            "originBuildId TEXT NOT NULL,sourceGenerationId TEXT NOT NULL,sourceDocumentId TEXT NOT NULL," +
            "platformId TEXT,classification TEXT NOT NULL,unavailable INTEGER NOT NULL,displayTitle TEXT," +
            "titleOrigin TEXT NOT NULL,normalizedTitle TEXT,alphaGroup TEXT,unknownOrder INTEGER NOT NULL," +
            "sortKey BLOB,PRIMARY KEY(browseId,gameId))")
    }

    private fun execute(db: SQLiteConnection, sql: String) { db.prepare(sql).use { it.step() } }
    private fun singleLong(db: SQLiteConnection, sql: String) = db.prepare(sql).use {
        assertTrue(it.step()); it.getLong(0)
    }
    private fun singleText(db: SQLiteConnection, sql: String) = db.prepare(sql).use {
        assertTrue(it.step()); it.getText(0)
    }
    private fun payload(sample: Int) = ByteArray(96) { (sample + it).toByte() }
    private fun key(value: Int) = byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(),
        (value ushr 8).toByte(), value.toByte())

    private companion object {
        const val WARM_UPS = 5
        /** The original bounded join before the task's database is removed. */
        const val JOIN_MILLIS = 30_000L
        /** The original wait for the writer's first completed batch. */
        const val PROGRESS_WAIT_MILLIS = 30_000L
    }
}
