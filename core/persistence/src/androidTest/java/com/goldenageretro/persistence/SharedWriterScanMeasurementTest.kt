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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Actual-consumer measurement (baseline 200, labeled): real NavigationQueue tickets on the store-owned lane while a
 * real background scan, preparation and publication runs over the large library. Closed-loop sampling: each sample
 * awaits only its own ticket. End-to-end admission-to-durable latency and the two probe-visible phases are reported
 * apart, with real writer policy, exact readback and owned cleanup. Query/queue-only emulator debug evidence: no UI,
 * frame, provider, throughput, physical or release equivalence, and no SQL wait inferred from end-to-end latency.
 *
 * Baseline 201: the existing conservative regression limits (p95 ≤ 500 ms, max ≤ 1000 ms) are asserted unchanged over
 * ALL planned samples, the first included once (B200-1); the first and subsequent samples are still reported apart.
 * Scan progress is bound to the sampling interval only through the passive debug counter ScanTrace "e.reused" (the
 * projection stage reusing an unchanged prior entry), captured inside the sampled span (202, B201-1: just after the
 * first sample's start and just before the last sample's end, credited only on a strict interval, with the bounded
 * passive capture overhead included in those samples' latency); it is reported credited or UNQUALIFIED, never asserted
 * as qualified (B200-2), and a JUnit PASS never implies progress or latency qualification. Store progress counts are
 * post-run context, not interval-bound. Without overlap the run is a named prerequisite red (BLOCKED), never qualified.
 */
@RunWith(AndroidJUnit4::class)
class SharedWriterScanMeasurementTest {
    private fun emit(scale: Int, line: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("stream", "\nSHARED_WRITER_200 scale=$scale $line scope=actual_consumer_emulator_debug\n")
        })
    }

    private fun series(label: String, values: List<Long>): LargeSamples =
        LargeSamples(label, values.first(), values.drop(1).toLongArray())

    private fun line(samples: LargeSamples) = "series=${samples.label} firstNanos=${samples.first} " +
        "samples=${samples.rest.size} quantile=${LargeSamples.CONVENTION} p50Nanos=${samples.p50} " +
        "p95Nanos=${samples.p95} maxNanos=${samples.max}"

    private fun measure(scale: Int) = runBlocking {
        withLargeLibrary(scale) { library ->
            val w = SharedWriter(library)
            val policy = w.store.snapshot().writerPolicy
            assertEquals("prerequisite: the real writer is FULL, foreign keys on, WAL", Triple(2L, 1L, "wal"),
                Triple(policy.synchronous, policy.foreignKeys, policy.journal))
            val queue = w.store.checkpoints()
            val slot = w.slot()
            val handle = w.open(queue, slot)
            val before = w.progress()
            val (taken, run) = coroutineScope {
                val scan = async { w.scan(ADDED) }
                val sampled = SharedWriterSampler(w, queue, handle) { reused() }.run(PLANNED, scan)
                sampled to scan.await()
            }
            val samples = taken.samples
            val overlapped = samples.count { it.overlapped }
            emit(scale, "policy=$policy preScan=$before postRunNotIntervalBound=${w.progress()} " +
                "scan=${run.status::class.simpleName} browse=${run.browse::class.simpleName} overlapped=$overlapped " +
                "planned=$PLANNED kept=${samples.size} added=$ADDED " +
                "scanNanos=${run.finishedNanos - run.startedNanos} " +
                taken.window.describe(REUSED_MEANING))
            assertEquals("every planned sample is kept", PLANNED, samples.size)
            val account = AcceptanceAccount("admission_to_durable", samples.map { it.endToEndNanos }, PLANNED)
            account.subsequent?.let { emit(scale, line(it)) }
            emit(scale, account.describe())
            samples.mapNotNull { it.toPreconditionsNanos }.takeIf { it.size >= 2 }?.let {
                emit(scale, line(series("admission_to_preconditions_queue_writer_begin", it)))
            }
            samples.mapNotNull { it.inTransactionNanos }.takeIf { it.size >= 2 }?.let {
                emit(scale, line(series("preconditions_to_commit", it)))
            }
            assertTrue("prerequisite: samples overlapped the real scan ($overlapped)", overlapped > 0)
            assertTrue("the scan published (${run.status})", run.status is LibraryScanStatus.Published)
            assertEquals("the last sample reads back exactly", samples.last().query, w.query(w.store.navigation(slot)))
            assertTrue("regression limit: p95 <= 500 ms over all samples (${account.population.p95} ns)",
                account.p95Within(P95_LIMIT_NANOS))
            assertTrue("regression limit: max <= 1000 ms over all samples (${account.population.max} ns)",
                account.maxWithin(MAX_LIMIT_NANOS))
        }
    }

    /** The passive, never-cleared scan-only debug counter; zero before its first increment. */
    private fun reused(): Long = ScanTrace.counters["e.reused"]?.get() ?: 0L

    /** M01: actual navigation consumer beside a real scan over the 10,000-game library. */
    @Test fun m01ActualNavigationBesideARealScanAtTenThousand() = measure(TEN_THOUSAND)

    /** M02: actual navigation consumer beside a real scan over the 100,000-game library. */
    @Test fun m02ActualNavigationBesideARealScanAtHundredThousand() = measure(HUNDRED_THOUSAND)

    private companion object {
        const val TEN_THOUSAND = 10_000
        const val HUNDRED_THOUSAND = 100_000
        const val ADDED = 256
        /** One first sample and twenty subsequent ones; all twenty-one are the acceptance population. */
        const val PLANNED = 21
        /** The existing conservative regression limits, unchanged. */
        const val P95_LIMIT_NANOS = 500_000_000L
        const val MAX_LIMIT_NANOS = 1_000_000_000L
        const val REUSED_MEANING = "scantrace_e_reused_projection_reuse_only"
    }
}
