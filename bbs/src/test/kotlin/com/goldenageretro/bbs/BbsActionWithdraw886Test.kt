/*
 * Goldenage Private BBS
 * A Trier OS Technology
 *
 * Copyright © 2026 Doug Trier
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * SPDX-License-Identifier: MPL-2.0
 */

package com.goldenageretro.bbs

import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.noise.P256Dh
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * INV-886 (baseline 1175): a SYSOP action the worker never started is withdrawn when its wait runs out, so it never
 * applies later behind a "timed out" answer; turning the BBS off answers every action still queued at once; an action
 * already running when the wait runs out still gives its own result. A real engine on an owned local relay, its worker
 * held in a slow turn as in BbsStopTest.
 */
class BbsActionWithdraw886Test {
    @get:Rule val temp = TemporaryFolder()
    private val relay = TestRelay()
    private val holding = AtomicBoolean(false)
    private val entered = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private lateinit var engine: BbsEngine

    private fun start(): BbsEngine {
        val state = BbsState.open(BbsStateStore(temp.root, syncFolder = { }), { 0L }).also { it.persist() }
        engine = BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(), state, listOf(relay.uri), "Owned BBS", "Owned",
            {
                if (holding.get()) {
                    entered.countDown()
                    val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
                    while (System.nanoTime() < end) {
                        try { if (release.await(50, TimeUnit.MILLISECONDS)) break } catch (_: InterruptedException) { }
                    }
                }
                0L
            }, candidates = { emptyList() }, allowLoopback = true, wall = System::currentTimeMillis)
        engine.start()
        return engine
    }

    @After fun end() {
        release.countDown()
        if (::engine.isInitialized) engine.close()
        relay.close()
    }

    /** Runs [call] on its own thread; what it returned or threw, and after how long. */
    private fun <T> timed(call: () -> T): Pair<Result<T>, Long> {
        val out = AtomicReference<Result<T>>()
        val started = System.nanoTime()
        val thread = Thread { out.set(runCatching(call)) }.apply { start() }
        thread.join(40_000)
        check(!thread.isAlive) { "the call never returned" }
        return out.get() to TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
    }

    @Test fun anActionThatNeverStartedIsWithdrawnWhenItsWaitRunsOutAndNeverAppliesLater() {
        val bbs = start()
        val before = bbs.inspect { _, host -> host.limit }
        holding.set(true)
        assertTrue("the worker reached the held turn", entered.await(7, TimeUnit.SECONDS))

        val (result, _) = timed { bbs.setLimit(before + 2) }
        assertTrue("the SYSOP is told it timed out", result.exceptionOrNull() is TimeoutException)

        release.countDown()
        holding.set(false)
        // A later action runs after anything still queued; the withdrawn limit must not have applied.
        assertEquals("the withdrawn action never ran", before, bbs.inspect { _, host -> host.limit })
        assertEquals(before, bbs.state.limit)
    }

    @Test fun anActionQueuedWhenTheBbsTurnsOffIsAnsweredAtOnceNotAfterItsWait() {
        val bbs = start()
        holding.set(true)
        assertTrue("the worker reached the held turn", entered.await(7, TimeUnit.SECONDS))
        val out = AtomicReference<Result<Unit>>()
        val waiting = Thread { out.set(runCatching { bbs.setLimit(3) }) }.apply { start() }
        Thread.sleep(500)
        assertTrue("the action is waiting in the queue", waiting.isAlive)
        val stopped = System.nanoTime()
        bbs.stop()
        waiting.join(5_000)
        val ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - stopped)
        assertTrue("the queued action was answered when the BBS turned off ($ms ms)", ms < 1_000 && !waiting.isAlive)
        assertTrue(out.get().exceptionOrNull() is IllegalStateException)
    }

    /**
     * INV-898 (baseline 1176): an action the worker claims after turning off began, before turning off reached it, is
     * answered as off and never applied.
     */
    @Test fun anActionClaimedAfterTurningOffBeganIsAnsweredOffAndNeverApplied() {
        val bbs = start()
        val before = bbs.inspect { _, host -> host.limit }
        val busy = CountDownLatch(1)
        val letGo = CountDownLatch(1)
        val first = Thread { runCatching { bbs.sysop { _, _ -> busy.countDown(); letGo.await(10, TimeUnit.SECONDS) } } }
        first.start()
        assertTrue("the worker is busy with an earlier action", busy.await(5, TimeUnit.SECONDS))
        val out = AtomicReference<Result<Unit>>()
        val queued = Thread { out.set(runCatching { bbs.setLimit(before + 2) }) }.apply { start() }
        Thread.sleep(300)
        bbs.closeAdmission()
        letGo.countDown()
        queued.join(5_000)
        first.join(5_000)
        assertTrue("answered as off: ${out.get()}", out.get()?.exceptionOrNull() is IllegalStateException)
        bbs.stop()
        assertTrue(bbs.awaitStopped(7_000))
        assertEquals("never applied after turning off began", before, bbs.state.limit)
    }

    @Test fun anActionAlreadyRunningWhenItsWaitRunsOutStillGivesItsOwnResult() {
        val bbs = start()
        val running = CountDownLatch(1)
        val (result, ms) = timed {
            bbs.sysop { _, _ ->
                running.countDown()
                // Longer than the ordinary wait, shorter than the second one a started action gets.
                Thread.sleep(TimeUnit.SECONDS.toMillis(BbsEngine.ACTION_WAIT_S) + 2_000)
                7
            }
        }
        assertTrue(running.count == 0L)
        assertEquals("the started action's own result", 7, result.getOrNull())
        assertTrue("it took longer than the ordinary wait ($ms ms)",
            ms > TimeUnit.SECONDS.toMillis(BbsEngine.ACTION_WAIT_S))
    }
}
