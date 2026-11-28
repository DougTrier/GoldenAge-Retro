/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Navigation bursts beside a real background scan on the same store and writer (baseline 204): a small real provider
 * library (root-0, three valid cartridges) is published through the 200 SharedWriter scan route, then a second real
 * scan adding 16 cartridges runs while bursts are submitted without awaiting. Because the scan's transactions
 * interleave, the exact coalescing pattern is not fixed; the expectations are the contract's own bounds, stated before
 * observation: a chained burst is never rejected and coalesces only into its own successor; an unchained burst is
 * accepted or refused CannotReplace only, and only accepted requests can write. No synthetic amplification; no timing
 * is reported.
 *
 * Baseline 205 (B204-1): overlap is proven from actual events, never from scheduling or Job activity. The fixture's
 * existing provider hook marks the scan body's first real provider query (on the provider's IO thread) and holds the
 * scan there on a finite gate; the burst is submitted only after that entry, with queue submissions alone, and the gate
 * is released before any outcome is awaited. The recorded event order must be "overlapped"; handles and every store
 * read are prepared before the scan starts.
 */
@RunWith(AndroidJUnit4::class)
class NavigationBurstScanTest {
    /**
     * The small real library, published once; [prepare] before the scan, [submit] while the scan body is held after its
     * actual entry, then [verify] after the real scan that adds [ADDED] cartridges has published.
     */
    private fun <P, T> withScan(prepare: suspend (BurstStore, NavigationQueue) -> P,
        submit: suspend (BurstStore, NavigationQueue, P) -> T, verify: suspend (BurstStore, P, T) -> Unit) =
        withBurstStore { bs ->
            val f = bs.writer.library.f
            val bytes = LargeLibrary.cartridge()
            f.treeFiles = mapOf("root-0" to (0 until INITIAL).associate { "System 0/Game $it.gbc" to bytes })
            f.roots(1)
            val first = bs.writer.scan(0)
            assertTrue("prerequisite: the small real library is published (${first.status})",
                first.status is LibraryScanStatus.Published)
            val queue = bs.queue()
            val prepared = prepare(bs, queue)
            val recorder = ScanOverlapRecorder()
            val gate = CountDownLatch(1)
            f.beforeQuery = { _, _, _ ->
                if (recorder.scanEntered()) {
                    check(gate.await(GATE_SECONDS, TimeUnit.SECONDS)) { "scan gate never released" }
                }
            }
            val (submitted, run) = try {
                coroutineScope {
                    val scan = async { bs.writer.scan(ADDED, first = INITIAL).also { recorder.scanFinished() } }
                    val result = try {
                        recorder.awaitEntered(BurstStore.PREMISE_MILLIS)
                        recorder.submitting { submit(bs, queue, prepared) }
                    } finally { gate.countDown() }
                    result to scan.await()
                }
            } finally { f.beforeQuery = { _, _, _ -> } }
            val account = recorder.account()
            assertTrue("the burst overlapped the actual scan body (${account.verdict})", account.proven)
            verify(bs, prepared, submitted)
            assertTrue("the real scan published (${run.status})", run.status is LibraryScanStatus.Published)
            assertEquals("the real scan published every added cartridge", ADDED.toLong(), bs.writer.addedInHead())
        }

    /** S01: chained bursts on two handles during a real scan: never rejected; coalesced only into their successors. */
    @Test fun s01ChainedBurstsDuringARealScanCoalesceOnlyIntoTheirSuccessors() = withScan(
        prepare = { bs, queue -> bs.handles(queue, 2) },
        submit = { bs, queue, (h1, h2) -> listOf(bs.chain(queue, h1, BURST, "a"), bs.chain(queue, h2, BURST, "b")) },
    ) { bs, handles, chains ->
        val w = bs.writer
        assertEquals("every planned burst request is submitted", 2 * BURST, chains.sumOf { it.size })
        chains.map(::acceptedBurst).forEachIndexed { index, chain ->
            val last = w.durable(chain.last())
            val outcomes = chain.map { it.await().result }
            outcomes.dropLast(1).zip(chain.drop(1)).forEach { (outcome, successor) ->
                assertTrue("a predecessor is durable or coalesced only by its own successor ($outcome)",
                    outcome is NavigationResult.Durable || outcome == NavigationResult.Coalesced(successor.operationId))
            }
            val revisions = outcomes.filterIsInstance<NavigationResult.Durable>().map { it.revision }
            assertEquals("durable revisions rise in chain order", revisions.sorted(), revisions)
            assertEquals("the last durable revision is the chain's own last", last.revision, revisions.last())
            assertEquals("each slot reads back its last request", "${"ab"[index]}-${BURST - 1}",
                w.query(bs.store.navigation(handles[index].slot)))
        }
    }

    /** S02: unchained bursts during a real scan: accepted or CannotReplace only; only accepted requests write. */
    @Test fun s02UnchainedBurstsDuringARealScanWriteOnlyAcceptedRequests() = withScan(
        prepare = { bs, queue -> bs.handles(queue, 2) to bs.store.navigationStatus().revision },
        submit = { bs, queue, (handles, _) ->
            handles.mapIndexed { index, h ->
                (0 until BURST).map { n -> "u$index-$n" to queue.submit(h, bs.writer.plan(h, "u$index-$n")) }
            }
        },
    ) { bs, (handles, before), accepted ->
        val w = bs.writer
        val all = accepted.flatten()
        assertTrue("every unchained request is accepted or refused CannotReplace only", all.all { (_, admission) ->
            admission is NavigationAdmission.Accepted ||
                admission == NavigationAdmission.Rejected(NavigationResult.CannotReplace)
        })
        val outcomes = accepted.map { perHandle ->
            perHandle.mapNotNull { (query, admission) ->
                (admission as? NavigationAdmission.Accepted)?.let { query to it.ticket.await().result }
            }
        }
        assertTrue("accepted requests end durable or in a named conflict only", outcomes.flatten().all { (_, r) ->
            r is NavigationResult.Durable || r is NavigationResult.Conflict
        })
        val durable = outcomes.flatten().count { it.second is NavigationResult.Durable }
        assertEquals("the meta revision advanced exactly once per durable request", before + durable,
            bs.store.navigationStatus().revision)
        handles.forEachIndexed { index, h ->
            val lastDurable = outcomes[index].lastOrNull { it.second is NavigationResult.Durable }?.first
            assertEquals("each slot reads back its last durable request", lastDurable,
                w.query(bs.store.navigation(h.slot)))
        }
    }

    private companion object {
        const val INITIAL = 3
        const val ADDED = 16
        const val BURST = 4
        /** A finite gate bound so a mutated deadlock ends; it is never credited. */
        const val GATE_SECONDS = 20L
    }
}
