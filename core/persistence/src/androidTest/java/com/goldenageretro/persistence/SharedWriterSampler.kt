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
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals

/**
 * One closed-loop sample of the actual navigation consumer (baseline 200): admission (just before submit) to durable
 * (its own ticket's await), and the two phases the debug transaction probe can see. The first phase spans the queue,
 * the writer admission wait and BEGIN IMMEDIATE together; SQL wait is never inferred from it. The probe phases are
 * attributed to this single navigation consumer only because no other consumer in this fixture reaches them (no id).
 */
internal data class SharedWriterSample(val endToEndNanos: Long, val toPreconditionsNanos: Long?,
    val inTransactionNanos: Long?, val overlapped: Boolean, val revision: Long, val query: String,
    val startNanos: Long, val endNanos: Long)

/** Every kept sample and the passive progress window around them (baseline 201). */
internal data class SampledWindow(val samples: List<SharedWriterSample>, val window: ProgressWindow)

/**
 * Real tickets on [handle] of the store-owned [queue] while [scan] runs (baseline 200). Each sample awaits only its own
 * ticket, never a scan batch; nothing is drained between samples and no sample is discarded. The probe is installed
 * for the sampled interval only and restored in finally. Baseline 201 (B200-2): [counter] is read passively, with no
 * store read, suspension or wait between a capture and its boundary, and never after sampling completes.
 *
 * Baseline 202 (B201-1): the first sample takes its start timestamp, then the before-capture, then submits; the last
 * sample takes the after-capture after its durable completion and before its end timestamp. Both captures therefore lie
 * inside the sampled span, and their bounded passive overhead (one counter read and one clock read each) is included in
 * the first and last samples' admission-to-durable latency; it is never SQL time. The probe found on entry is restored
 * exactly, on success, failure or cancellation.
 */
internal class SharedWriterSampler(private val writer: SharedWriter, private val queue: NavigationQueue,
    private val handle: NavigationHandle, private val counter: () -> Long = { 0L }) {
    @Volatile private var preconditions = 0L
    @Volatile private var committed = 0L
    private var before: CounterCapture? = null
    private var after: CounterCapture? = null
    private val admitted = CopyOnWriteArrayList<NavigationTicket>()

    /**
     * Every ticket the queue accepted for this sampler, in submission order, each recorded once before its durable wait
     * (baseline 215). The store worker owns each one: cancelling this sampler's wait never finishes a ticket, so a
     * caller observes an accepted write through the ticket's own outcome, never through the cancelled waiter.
     */
    val accepted: List<NavigationTicket> get() = admitted.toList()

    suspend fun run(count: Int, scan: Job): SampledWindow {
        val samples = ArrayList<SharedWriterSample>(count)
        val previous = TransactionProbe.onStep
        TransactionProbe.onStep = { step, _ ->
            val now = SystemClock.elapsedRealtimeNanos()
            if (step == TransactionStep.AfterPreconditions && preconditions == 0L) preconditions = now
            if (step == TransactionStep.AfterCommitBeforeReply && committed == 0L) committed = now
        }
        try {
            repeat(count) { index -> samples += sample(index, index == count - 1, scan) }
        } finally {
            TransactionProbe.onStep = previous
        }
        val kept = samples.toList()
        val window = ProgressWindow(requireNotNull(before), requireNotNull(after), kept.first().startNanos,
            kept.maxOf { it.endNanos })
        return SampledWindow(kept, window)
    }

    private fun capture() = CounterCapture(counter(), SystemClock.elapsedRealtimeNanos())

    private suspend fun sample(index: Int, last: Boolean, scan: Job): SharedWriterSample {
        preconditions = 0L
        committed = 0L
        val query = "sample-$index"
        val active = scan.isActive
        val start = SystemClock.elapsedRealtimeNanos()
        if (index == 0) before = capture()
        val ticket = writer.accepted(queue.submit(handle, writer.plan(handle, query)))
        admitted += ticket
        val durable = writer.durable(ticket)
        if (last) after = capture()
        val end = SystemClock.elapsedRealtimeNanos()
        val outcome = requireNotNull(ticket.outcome)
        assertEquals("each sample reads back its own durable revision", durable.revision, outcome.snapshot?.revision)
        assertEquals("and its own exact payload", query, writer.query(outcome.snapshot))
        val toPreconditions = preconditions.takeIf { it != 0L }?.let { it - start }
        val inTransaction = if (preconditions != 0L && committed != 0L) committed - preconditions else null
        return SharedWriterSample(end - start, toPreconditions, inTransaction, active && scan.isActive,
            durable.revision, query, start, end)
    }
}
