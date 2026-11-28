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
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Baseline710: real actor/owned local relay/file writes; no selected READY, Android or Internet claim. */
class BbsRelaySaveTest {
    @get:Rule val temp = TemporaryFolder()
    private val endpoint = "wss://example.invalid/files?r=1"
    private class Fixture(val engine: BbsEngine, val state: BbsState,
        val sync: AtomicReference<(() -> Unit)?>, val clock: AtomicReference<(() -> Unit)?>,
        val entered: CountDownLatch, val release: CountDownLatch)

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(7)
        while (!condition()) {
            assertTrue(what, System.nanoTime() < end)
            Thread.sleep(10)
        }
    }
    private fun worker(engine: BbsEngine) = BbsEngine::class.java.getDeclaredField("worker").let {
        it.isAccessible = true; it.get(engine) as Thread
    }
    private fun reserve(state: BbsState, address: String = endpoint) =
        (state.reserveRelayEdit(address, BbsState.RelayConsent.PERMIT) as BbsState.RelayEditRequest.Reserved).edit
    private fun rejected(receipt: BbsEngine.RelaySaveReceipt): Throwable {
        assertTrue("rejection has actually settled", receipt.isDone)
        try { receipt.result(); throw AssertionError("receipt must retain failure") }
        catch (failure: ExecutionException) { return checkNotNull(failure.cause) }
    }
    private fun hold(f: Fixture) {
        f.entered.countDown()
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        var interrupted = false
        try {
            while (true) {
                val remaining = end - System.nanoTime()
                if (remaining <= 0) throw IOException("owned hold deadline")
                try { if (f.release.await(remaining, TimeUnit.NANOSECONDS)) return }
                catch (_: InterruptedException) { interrupted = true }
            }
        } finally { if (interrupted) Thread.currentThread().interrupt() }
    }
    private fun afterBoundedClose(f: Fixture, body: () -> Unit) {
        val closed = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        val closer = Thread({
            try { f.engine.close() } catch (problem: Throwable) { failure.set(problem) }
            finally { closed.countDown() }
        }, "owned-relay-settings-close")
        var primary: Throwable? = null
        try {
            closer.start()
            assertTrue("bounded join really returned", closed.await(7, TimeUnit.SECONDS))
            failure.get()?.let { throw it }
            body()
        } catch (problem: Throwable) { primary = problem; throw problem }
        finally {
            f.release.countDown()
            try {
                closer.join(2_000)
                assertFalse("owned closer retired", closer.isAlive)
            } catch (cleanup: Throwable) {
                val original = primary
                if (original == null) throw cleanup else if (original !== cleanup) original.addSuppressed(cleanup)
            }
        }
    }

    private fun fixture(start: Boolean = true, body: (Fixture) -> Unit) {
        val relay = TestRelay()
        val sync = AtomicReference<(() -> Unit)?>(null)
        val clock = AtomicReference<(() -> Unit)?>(null)
        val initialTurn = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var engine: BbsEngine? = null
        var primary: Throwable? = null
        try {
            val state = BbsState.open(BbsStateStore(temp.root, syncFolder = { sync.get()?.invoke() }), { 0L })
            state.persist()
            val made = BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(), state, listOf(relay.uri),
                "Owned BBS", "Owned", { clock.get()?.invoke(); initialTurn.countDown(); 0L }, candidates = { emptyList() },
                allowLoopback = true, wall = System::currentTimeMillis)
            engine = made
            if (start) {
                made.start()
                assertTrue("initial action drain reached the real actor clock", initialTurn.await(7, TimeUnit.SECONDS))
                // This new action runs on a later turn, after the initial periodic persistence completed.
                made.inspect { _, _ -> Unit }
            }
            body(Fixture(made, state, sync, clock, entered, release))
        } catch (failure: Throwable) { primary = failure; throw failure }
        finally {
            var cleanupFailure: Throwable? = null
            fun clean(action: () -> Unit) {
                try { action() } catch (failure: Throwable) {
                    val before = cleanupFailure
                    if (before == null) cleanupFailure = failure else if (before !== failure) before.addSuppressed(failure)
                }
            }
            release.countDown(); sync.set(null); clock.set(null)
            val owned = engine
            if (owned != null) {
                clean { owned.close() }
                clean {
                    if (worker(owned).state != Thread.State.NEW) await("actual owned worker termination") {
                        owned.relaySettingsOwnerEnded && !worker(owned).isAlive
                    }
                }
            }
            clean { relay.close() }
            cleanupFailure?.let { failure ->
                val original = primary
                if (original == null) throw failure else if (original !== failure) original.addSuppressed(failure)
            }
        }
    }

    @Test(timeout = 20_000) fun receiptCompletesOnlyAfterActualActorApplyAndPersistence() = fixture { f ->
        val receipt = f.engine.saveRelayEdit(reserve(f.state))
        await("actual actor persistence receipt") { receipt.isDone }
        assertTrue(receipt.result())
        assertEquals(endpoint, f.state.relayEndpointForNewActor()?.uri?.toASCIIString())
        val restored = BbsState.open(BbsStateStore(temp.root, syncFolder = {}), { 0L })
        assertEquals(endpoint, restored.relayEndpointForNewActor()?.uri?.toASCIIString())
        f.engine.inspectRelay { _, _, routes ->
            assertFalse("existing actor was constructed without an endpoint", routes.configured)
            assertFalse("saving next policy never retargeted this actor", routes.matchesNext)
            assertTrue(routes.peers.isEmpty())
        }
    }

    @Test(timeout = 20_000) fun failedActorWriteRetainsItsExactIoRatherThanSuccessfulReceipt() = fixture { f ->
        val expected = IOException("owned sync refusal")
        val actualIoFailed = CountDownLatch(1)
        f.sync.set {
            f.sync.set(null)
            try { throw expected } finally { actualIoFailed.countDown() }
        }
        val receipt = f.engine.saveRelayEdit(reserve(f.state))
        await("actual failed receipt") { receipt.isDone }
        assertTrue("actual IO exception was thrown before receipt validation", actualIoFailed.await(7, TimeUnit.SECONDS))
        assertSame(expected, rejected(receipt))
        assertSame(expected, f.state.relayPolicy().problem)
        assertEquals(BbsState.RelayWrite.FAILED, f.state.relayPolicy().write)
        assertNull(f.state.relayEndpointForNewActor())
    }

    @Test(timeout = 30_000) fun aSecondSubmissionIsRefusedWhileTheFirstRealWriteIsHeld() = fixture { f ->
        f.sync.set { f.sync.set(null); hold(f) }
        val first = f.engine.saveRelayEdit(reserve(f.state))
        assertTrue("first receipt is inside actual folder sync", f.entered.await(7, TimeUnit.SECONDS))
        assertFalse(first.isDone)
        val newer = reserve(f.state, "wss://second.invalid/files")
        assertTrue(rejected(f.engine.saveRelayEdit(newer)) is IllegalStateException)
        assertFalse("busy rejection never completes the first owner", first.isDone)
        f.release.countDown()
        await("first actual write ended") { first.isDone }
        assertTrue(first.result())
        assertEquals(BbsState.RelayWrite.PENDING, f.state.relayPolicy().write)
        val next = f.engine.saveRelayEdit(newer)
        await("later admitted revision actually saved") { next.isDone }
        assertTrue(next.result())
        assertEquals("wss://second.invalid/files", f.state.relayEndpointForNewActor()?.uri?.toASCIIString())
    }

    @Test(timeout = 30_000) fun boundedCloseReturnDoesNotSettleAStillRunningFileWrite() = fixture { f ->
        f.sync.set { f.sync.set(null); hold(f) }
        val receipt = f.engine.saveRelayEdit(reserve(f.state))
        assertTrue(f.entered.await(7, TimeUnit.SECONDS))
        afterBoundedClose(f) {
            assertFalse(f.engine.isOn)
            assertTrue("actual worker still held", worker(f.engine).isAlive)
            assertFalse("join timeout is not terminal finalization", f.engine.relaySettingsOwnerEnded)
            assertFalse("join timeout is not a save result", receipt.isDone)
        }
        await("real write and terminal finalizer") { receipt.isDone && f.engine.relaySettingsOwnerEnded && !worker(f.engine).isAlive }
        assertTrue(receipt.result())
    }

    @Test(timeout = 30_000) fun unexecutedReceiptSettlesAtRealFinalizationAndLateAdmissionIsRefused() = fixture { f ->
        val edit = reserve(f.state)
        val receipt = AtomicReference<BbsEngine.RelaySaveReceipt?>(null)
        // This real actor clock runs AFTER this turn's action drain. The new receipt is genuinely queued for next turn.
        f.clock.set {
            f.clock.set(null)
            receipt.set(f.engine.saveRelayEdit(edit))
            hold(f)
        }
        assertTrue("receipt actually admitted after this turn's action drain", f.entered.await(7, TimeUnit.SECONDS))
        val accepted = checkNotNull(receipt.get())
        afterBoundedClose(f) {
            assertFalse(accepted.isDone)
            assertFalse(f.engine.relaySettingsOwnerEnded)
        }
        await("actual worker retires independently of receipt settlement") {
            f.engine.relaySettingsOwnerEnded && !worker(f.engine).isAlive
        }
        assertTrue("actual terminal worker must settle its admitted receipt", accepted.isDone)
        await("actual finalizer settles the unexecuted receipt") {
            accepted.isDone && f.engine.relaySettingsOwnerEnded && !worker(f.engine).isAlive
        }
        assertTrue(rejected(accepted) is IllegalStateException)
        assertEquals(BbsState.RelayWrite.PENDING, f.state.relayPolicy().write)
        assertNull(f.state.relayEndpointForNewActor())
        assertTrue(rejected(f.engine.saveRelayEdit(edit)) is IllegalStateException)
    }

    @Test(timeout = 30_000) fun admissionAfterTerminalFinalizerIsRefusedEvenWhileTheOwnedThreadIsStillAlive() = fixture { f ->
        val owned = worker(f.engine)
        val previous = owned.uncaughtExceptionHandler
        val expected = IllegalStateException("owned actor clock failure")
        val observed = AtomicReference<Throwable?>(null)
        var primary: Throwable? = null
        try {
            // The handler holds only this owned failing test thread AFTER the real terminal finalizer.
            owned.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, failure ->
                observed.set(failure)
                hold(f)
            }
            f.clock.set { f.clock.set(null); throw expected }
            assertTrue("owned handler really reached after finalization", f.entered.await(7, TimeUnit.SECONDS))
            assertSame(expected, observed.get())
            assertTrue("the terminal handler still owns the actual test thread", owned.isAlive)
            assertTrue("actual finalizer precedes the still-live owned handler", f.engine.relaySettingsOwnerFinalized)
            assertFalse("terminal bookkeeping alone is not actual thread exit", f.engine.relaySettingsOwnerEnded)
            assertTrue(rejected(f.engine.saveRelayEdit(reserve(f.state))) is IllegalStateException)
        } catch (failure: Throwable) { primary = failure; throw failure }
        finally {
            f.release.countDown()
            try {
                await("owned handler and actual worker exit") { !owned.isAlive && f.engine.relaySettingsOwnerEnded }
                owned.uncaughtExceptionHandler = previous
            } catch (cleanup: Throwable) {
                val original = primary
                if (original == null) throw cleanup else if (original !== cleanup) original.addSuppressed(cleanup)
            }
        }
    }

    @Test(timeout = 20_000) fun aReceiptBeforeWorkerStartIsRefusedWithoutLosingItsEdit() = fixture(start = false) { f ->
        val edit = reserve(f.state)
        assertTrue(rejected(f.engine.saveRelayEdit(edit)) is IllegalStateException)
        assertEquals(BbsState.RelayWrite.PENDING, f.state.relayPolicy().write)
        f.engine.start()
        val receipt = f.engine.saveRelayEdit(edit)
        await("same edit accepted by actual live worker") { receipt.isDone }
        assertTrue(receipt.result())
        assertEquals(endpoint, f.state.relayEndpointForNewActor()?.uri?.toASCIIString())
    }
}
