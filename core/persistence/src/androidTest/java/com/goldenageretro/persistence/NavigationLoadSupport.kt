/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.SystemClock
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * Test-only support for the PD-16 navigation load measurement (baseline 145; INV-09/40/41/49/90/91): which import
 * batches belong to the measured window, a paced background writer whose failure and end are observed, and per-phase
 * timing of the measured write. Nothing here changes the workload, a limit or any product behaviour.
 */

/** One writer connection's work: a paced import batch from row [from], closed once when the writer ends. */
internal interface WriterSession : AutoCloseable {
    fun importBatch(from: Int)
}

/**
 * Import batches completed by the writer at the measured window's start and end. Permits are interchangeable, so a
 * batch completed in the window may still spend a warm-up permit: the [warmUps] permits not yet spent at the start are
 * taken first, and only batches beyond them count as measured progress. Warm-up work alone never proves progress.
 */
internal class ImportWindow(val startBatches: Long, val endBatches: Long, private val warmUps: Int,
    private val rowsPerBatch: Int) {
    val windowBatches: Long get() = endBatches - startBatches
    val measuredBatches: Long get() = (endBatches - maxOf(startBatches, warmUps.toLong())).coerceAtLeast(0L)
    val measuredRows: Long get() = measuredBatches * rowsPerBatch
}

/**
 * The background import: one batch per released permit, never more, on its own thread. Any Throwable it raises is
 * kept, the first one, for the owner to raise; [stop] signals it, wakes it and reports whether it actually ended.
 */
internal class PacedWriter(private val rowsPerBatch: Int, private val pollMillis: Long = POLL_MILLIS,
    private val open: () -> WriterSession) {
    private val running = AtomicBoolean(true)
    private val pace = Semaphore(0)
    private val batches = AtomicLong(0)
    private val failure = AtomicReference<Throwable?>(null)
    private val thread = Thread(::run, "navigation-load-writer")

    val completedBatches: Long get() = batches.get()
    val failed: Throwable? get() = failure.get()
    /** Whether the writer is waiting, timed, for its next permit (or in another timed wait). */
    val parked: Boolean get() = thread.state == Thread.State.TIMED_WAITING

    fun start() = thread.start()
    fun release() = pace.release()

    /** Raises the writer's own failure, the same Throwable, when it has failed. */
    fun rethrowFailure() { failure.get()?.let { throw it } }

    /** Waits up to [timeoutMillis] for [count] completed batches; returns early once the writer has failed. */
    fun awaitBatches(count: Long, timeoutMillis: Long): Boolean {
        val started = SystemClock.elapsedRealtime()
        while (batches.get() < count && failure.get() == null &&
            SystemClock.elapsedRealtime() - started < timeoutMillis) {
            Thread.sleep(AWAIT_STEP_MILLIS)
        }
        return batches.get() >= count
    }

    /** Signals the writer to stop, wakes it from its permit wait and waits up to [joinMillis]: true once it ended. */
    fun stop(joinMillis: Long): Boolean {
        running.set(false)
        pace.release()
        thread.join(joinMillis)
        return !thread.isAlive
    }

    private fun run() {
        try {
            open().use { session -> paced(session) }
        } catch (thrown: Throwable) {
            failure.compareAndSet(null, thrown)
        }
    }

    private fun paced(session: WriterSession) {
        var index = 0
        while (running.get()) {
            // A permit taken after a stop (the stop's own wake-up) is never an import; the loop then ends.
            if (pace.tryAcquire(pollMillis, TimeUnit.MILLISECONDS) && running.get()) {
                session.importBatch(index)
                index += rowsPerBatch
                batches.incrementAndGet()
            }
        }
    }

    private companion object {
        const val POLL_MILLIS = 2_000L
        const val AWAIT_STEP_MILLIS = 25L
    }
}

/**
 * Runs [body] owning [writer], then stops it and deletes the task's database through [delete] only once the writer's
 * end is confirmed. A writer still alive after [joinMillis], or whose end could not be confirmed because stopping
 * failed (an interrupted join), is a failure and its [fixture] is kept, never deleted under it.
 *
 * A failure of [body] always stays the raised failure: every cleanup problem (the writer's own failure, the stop or
 * join failure, the unconfirmed end, a failed deletion) is attached to it as suppressed. When [body] passed, the
 * writer's own failure is raised as the same Throwable, else the unconfirmed end naming the kept fixture, else a
 * failed deletion, with the rest suppressed on it. An interrupted join keeps the thread's interrupt status.
 */
internal fun <T> withOwnedWriter(writer: PacedWriter, joinMillis: Long, fixture: String, delete: () -> Unit,
    body: () -> T): T {
    val result = try {
        body()
    } catch (primary: Throwable) {
        finish(writer, joinMillis, fixture, delete).filter { it !== primary }.forEach(primary::addSuppressed)
        throw primary
    }
    val problems = finish(writer, joinMillis, fixture, delete)
    problems.firstOrNull()?.let { first ->
        problems.drop(1).forEach(first::addSuppressed)
        throw first
    }
    return result
}

/**
 * Stops [writer] without letting any stop or join failure escape, deletes only after its end was confirmed and
 * returns every problem, distinct, in raising order: its own failure, the unconfirmed end, the stop failure, deletion.
 */
private fun finish(writer: PacedWriter, joinMillis: Long, fixture: String, delete: () -> Unit): List<Throwable> {
    val stopping = runCatching { writer.stop(joinMillis) }
    val stopFailure = stopping.exceptionOrNull()
    if (stopFailure is InterruptedException) Thread.currentThread().interrupt()
    val ended = stopping.getOrDefault(false)
    val unconfirmed = if (ended) null else AssertionError("Background writer's end was not confirmed within " +
        "${joinMillis}ms after it was stopped${stopFailure?.let { " ($it)" }.orEmpty()}; the fixture was kept, " +
        "not deleted under a live writer: $fixture")
    val deletion = if (ended) runCatching(delete).exceptionOrNull() else null
    val problems = mutableListOf<Throwable>()
    listOfNotNull(writer.failed, unconfirmed, stopFailure, deletion).forEach { problem ->
        if (problems.none { it === problem }) problems += problem
    }
    return problems
}

/**
 * Runs [body]; when it throws, runs [cleanup] (a ROLLBACK, a close) and raises [body]'s own Throwable, with any
 * failure of [cleanup] attached to it as suppressed, never in its place. Nothing runs or waits on success.
 */
internal inline fun <T> keepingFailure(cleanup: () -> Unit, body: () -> T): T = try {
    body()
} catch (failure: Throwable) {
    runCatching(cleanup).exceptionOrNull()?.let { if (it !== failure) failure.addSuppressed(it) }
    throw failure
}

/**
 * The measured write's phases, one record per sample: acquiring BEGIN IMMEDIATE, the transaction's statements and
 * COMMIT. Purely diagnostic: no phase has a limit, and no phase is taken to be a checkpoint or any other cause. Its
 * size is fixed at [capacity] samples.
 */
internal class PhaseTimes(private val capacity: Int) {
    private val begin = LongArray(capacity) { UNSET }
    private val work = LongArray(capacity) { UNSET }
    private val commit = LongArray(capacity) { UNSET }

    fun record(sample: Int, beginNanos: Long, workNanos: Long, commitNanos: Long) {
        require(sample in 0 until capacity) { "phase sample $sample is outside 0 until $capacity" }
        begin[sample] = beginNanos
        work[sample] = workNanos
        commit[sample] = commitNanos
    }

    /** Every sample has all three phases, none negative, and together they fit inside that sample's [whole] time. */
    fun assertAccounted(whole: LongArray) {
        assertEquals("phase samples", capacity, whole.size)
        for (sample in whole.indices) {
            val phases = longArrayOf(begin[sample], work[sample], commit[sample])
            assertTrue("sample $sample lacks a phase: begin=${phases[0]} work=${phases[1]} commit=${phases[2]}",
                phases.all { it >= 0L })
            assertTrue("sample $sample phases ${phases.sum()}ns exceed its whole time ${whole[sample]}ns",
                phases.sum() <= whole[sample])
        }
    }

    /** Each phase's p50, p95 and maximum, and the phases of the sample whose [whole] time was longest. */
    fun summary(whole: LongArray): String {
        val slowest = whole.indices.maxByOrNull { whole[it] } ?: return "phases=none"
        val outside = whole[slowest] - begin[slowest] - work[slowest] - commit[slowest]
        return "${spread("begin", begin)} ${spread("work", work)} ${spread("commit", commit)} " +
            "slowestSample=$slowest slowestBeginNanos=${begin[slowest]} slowestWorkNanos=${work[slowest]} " +
            "slowestCommitNanos=${commit[slowest]} slowestOutsidePhasesNanos=$outside"
    }

    private fun spread(name: String, values: LongArray): String {
        val sorted = values.sortedArray()
        val last = sorted.size - 1
        return "${name}P50Nanos=${sorted[sorted.size / 2]} ${name}P95Nanos=${sorted[(last * 95) / 100]} " +
            "${name}MaxNanos=${sorted[last]}"
    }

    private companion object {
        const val UNSET = -1L
    }
}
