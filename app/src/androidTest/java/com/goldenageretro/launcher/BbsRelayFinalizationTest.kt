/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.bbs.BbsEngine
import com.goldenageretro.bbs.BbsState
import com.goldenageretro.bbs.BbsStateStore
import com.goldenageretro.bbs.android.AndroidBbs
import com.goldenageretro.bbs.android.AndroidBbsTestStorage
import com.goldenageretro.bbs.android.BbsCallService
import com.goldenageretro.bbs.android.BbsService
import com.goldenageretro.bbs.android.LocalNetworkAccess
import com.goldenageretro.peer.SoftwareIdentity
import com.goldenageretro.peer.TestRelay
import com.goldenageretro.peer.noise.P256Dh
import com.goldenageretro.peer.relay.RelayPool
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith

/** Actual shared Android state/service/coordinator; one fresh disposable proof-pair method only. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class BbsRelayFinalizationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private var storage: AndroidBbsTestStorage.Lease? = null
    private var cleanupEstablished = false
    private var methodFailure: Throwable? = null

    @get:Rule(order = 0) val isolatedStorage = object : ExternalResource() {
        override fun before() {
            check(context.packageName == "com.goldenageretro.launcher.proof") { "710 fresh proof package required" }
            check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish") { "710 disposable AVD only" }
            storage = AndroidBbsTestStorage.open(context)
        }
        override fun after() {
            try {
                check(cleanupEstablished) { "710 finalization cleanup unknown; host full-pair retirement required" }
                await(10_000, "activity disposed before fixture storage restoration") {
                    !AndroidBbs.inFront && AndroidBbs.call == null && !BbsCallService.running && BbsService.current == null
                }
                storage?.close()
            } catch (cleanup: Throwable) {
                val primary = methodFailure
                if (primary == null) throw cleanup
                if (primary !== cleanup) primary.addSuppressed(cleanup)
            }
        }
    }
    @get:Rule(order = 1) val ui = createAndroidComposeRule<MainActivity>()

    private fun await(ms: Long, what: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (!condition()) {
            assertTrue(what, SystemClock.elapsedRealtime() < end)
            Thread.sleep(10)
        }
    }
    private fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name).let {
        it.isAccessible = true
        it.get(owner)
    }
    private fun submitted(): Any? = synchronized(checkNotNull(field(AndroidBbs, "relaySaves"))) {
        field(AndroidBbs, "submittedRelayEdit")
    }
    private fun coordinatorIdle(): Boolean = synchronized(checkNotNull(field(AndroidBbs, "relaySaves"))) {
        field(AndroidBbs, "submittedRelayEdit") == null && field(AndroidBbs, "pendingRelayEdit") == null
    }
    private fun waiting(): Boolean = AndroidBbs.javaClass.getDeclaredMethod("relaySettingsWaiting").let {
        it.isAccessible = true
        it.invoke(AndroidBbs) as Boolean
    }
    /** Test-owned cooperative gate: an interrupt is retained, never treated as release. */
    private fun hold(gate: CountDownLatch, seconds: Long) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        var interrupted = false
        try {
            while (true) {
                val remaining = end - System.nanoTime()
                check(remaining > 0) { "710 owned gate expired" }
                try { if (gate.await(remaining, TimeUnit.NANOSECONDS)) return }
                catch (_: InterruptedException) { interrupted = true }
            }
        } finally { if (interrupted) Thread.currentThread().interrupt() }
    }

    @Test(timeout = 90_000)
    fun finalizedLiveOwnerKeepsFacadeWaitingAndRetainsExactReceiptUntilRetirement() {
        val clockHook = AtomicReference<(() -> Unit)?>(null)
        val initialTurn = CountDownLatch(1)
        val clockEntered = CountDownLatch(1)
        val clockRelease = CountDownLatch(1)
        val handlerEntered = CountDownLatch(1)
        val handlerRelease = CountDownLatch(1)
        val observed = AtomicReference<Throwable?>(null)
        val made = AtomicReference<BbsEngine?>(null)
        val expected = IllegalStateException("710 owned actor clock failure")
        val endpoint = "wss://example.invalid/finalization?r=710"
        val previousFactory = BbsService.factory
        val priorWatchers = Thread.getAllStackTraces().keys.filter { it.name == BbsService.WATCHER_NAME }.toSet()
        var relay: TestRelay? = null
        var worker: Thread? = null
        var pool: RelayPool? = null
        var poolThreads = emptyList<Thread>()
        var previousHandler: Thread.UncaughtExceptionHandler? = null
        var primary: Throwable? = null
        try {
            assertTrue(ui.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            ui.waitUntil(15_000) {
                AndroidBbs.inFront && ui.activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                    ui.activity.hasWindowFocus() &&
                    ui.onAllNodesWithText(context.getString(R.string.bbs_tab)).filter(hasClickAction()).onFirst().isDisplayed() &&
                    listOf(R.string.recovery_starting_title, R.string.recovery_title, R.string.restoring_title)
                        .none { ui.onAllNodesWithText(context.getString(it)).fetchSemanticsNodes().isNotEmpty() }
            }
            check(BbsService.current == null && AndroidBbs.call == null && !BbsCallService.running && previousFactory == null) {
                "710 no retained own service/call/factory"
            }
            if (Build.VERSION.SDK_INT >= 33) check(context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED) { "710 own fresh notification permission prerequisite" }
            check(LocalNetworkAccess.allowed(context)) { "710 own local-relay permission prerequisite; no runtime grant here" }
            val shared = AndroidBbs.state(context) // Off-main initial IO; factory must return this SAME authority.
            val localRelay = TestRelay().also { relay = it }
            BbsService.factory = { app ->
                val actual = AndroidBbs.state(app)
                check(actual === shared) { "710 factory changed shared state owner" }
                BbsEngine(SoftwareIdentity(), P256Dh.generateKeyPair(), actual, listOf(localRelay.uri), "Owned", "Owned",
                    clock = { clockHook.getAndSet(null)?.invoke(); initialTurn.countDown(); SystemClock.elapsedRealtime() },
                    candidates = { emptyList() }, allowLoopback = true, wall = System::currentTimeMillis).also { made.set(it) }
            }
            assertTrue("actual foreground-service submission", BbsService.turnOn(context))
            await(10_000, "actual service publishes owned real Engine") { made.get() != null && BbsService.current === made.get() }
            val engine = checkNotNull(made.get())
            assertSame(shared, engine.state)
            assertTrue(initialTurn.await(5, TimeUnit.SECONDS))
            engine.inspect { _, _ -> Unit } // Later action follows initial periodic persist.
            engine.inspectRelay { _, _, route -> assertFalse("no selected endpoint is activated", route.configured) }
            val ownedPool = field(engine, "pool") as RelayPool
            pool = ownedPool
            poolThreads = (field(ownedPool, "relays") as List<*>).map { field(checkNotNull(it), "thread") as Thread }
            val ownedWorker = field(engine, "worker") as Thread
            worker = ownedWorker
            previousHandler = ownedWorker.uncaughtExceptionHandler
            ownedWorker.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, failure ->
                observed.set(failure)
                handlerEntered.countDown()
                hold(handlerRelease, 20)
            }
            clockHook.set {
                clockEntered.countDown()
                hold(clockRelease, 15)
                throw expected
            }
            assertTrue("actual clock gate entered after action drain", clockEntered.await(5, TimeUnit.SECONDS))
            assertEquals(AndroidBbs.RelayEditResult.ACCEPTED,
                AndroidBbs.editRelayPolicy(endpoint, BbsState.RelayConsent.PERMIT))
            await(4_000, "real debounce/coordinator submits queued receipt") {
                AndroidBbs.retryPendingWrite()
                submitted() != null
            }
            val exactSubmitted = checkNotNull(submitted())
            val receipt = field(exactSubmitted, "receipt") as BbsEngine.RelaySaveReceipt
            assertFalse("actual actor still holds unexecuted save", receipt.isDone)
            clockRelease.countDown()
            assertTrue("real shutdown/finalizer precedes owned handler", handlerEntered.await(7, TimeUnit.SECONDS))
            assertSame(expected, observed.get())
            assertSame(engine, BbsService.current)
            assertTrue("legacy flag deliberately not altered by this test", engine.isOn)
            assertTrue("actual finalization observed", engine.relaySettingsOwnerFinalized)
            assertTrue("actual owner thread still alive", ownedWorker.isAlive)
            assertFalse("finalized is not actual retirement", engine.relaySettingsOwnerEnded)
            assertTrue(receipt.isDone)
            try { receipt.result(); throw AssertionError("actual unexecuted receipt must be rejected") }
            catch (failure: ExecutionException) { assertTrue(failure.cause is BbsEngine.RelaySaveRejected) }
            assertTrue("facade must report waiting for finalized live settings owner", waiting())
            AndroidBbs.retryPendingWrite()
            assertSame("actual facade drain must retain finalized live submitted owner", exactSubmitted, submitted())
            assertTrue("handler remains held across both facade observations", ownedWorker.isAlive)
            assertFalse(engine.relaySettingsOwnerEnded)
            handlerRelease.countDown()
            await(7_000, "actual settings owner thread retires") { engine.relaySettingsOwnerEnded && !ownedWorker.isAlive }
            BbsService.turnOff(context)
            await(7_000, "normal service off publishes no current Engine") {
                BbsService.current == null && !BbsService.finishing
            }
            assertSame("offline continuation uses original actual shared state", shared, AndroidBbs.state(context))
            await(7_000, "actual offline autosave consumes same reserved edit") {
                AndroidBbs.retryPendingWrite()
                coordinatorIdle() && shared.relayPolicy().write == BbsState.RelayWrite.DURABLE
            }
            assertEquals(endpoint, shared.relayEndpointForNewActor()?.uri?.toASCIIString())
            val restored = BbsState.open(BbsStateStore(File(checkNotNull(storage).directory, "bbs"),
                syncFolder = AndroidBbs::syncFolder), SystemClock::elapsedRealtime)
            assertEquals("actual durable file reopen", endpoint, restored.relayEndpointForNewActor()?.uri?.toASCIIString())
        } catch (failure: Throwable) {
            primary = failure
            methodFailure = failure
            throw failure
        } finally {
            // Never close/join while either owned latch is held, including intended predicate-control reds.
            clockRelease.countDown(); handlerRelease.countDown(); clockHook.set(null)
            var cleanupFailure: Throwable? = null
            fun clean(action: () -> Unit) {
                try { action() } catch (failure: Throwable) {
                    val before = cleanupFailure
                    if (before == null) cleanupFailure = failure else if (before !== failure) before.addSuppressed(failure)
                }
            }
            clean { made.get()?.close() }
            clean { made.get()?.let { engine ->
                val owned = worker ?: (field(engine, "worker") as Thread)
                if (owned.state != Thread.State.NEW) await(7_000, "owned actual worker exit before restoration") {
                    !owned.isAlive && engine.relaySettingsOwnerEnded
                }
                if (worker != null) owned.uncaughtExceptionHandler = previousHandler
            } }
            clean { await(2_000, "owned actual pool threads and endpoint states retired") {
                poolThreads.none { it.isAlive } && pool?.status()?.all { it.state == RelayPool.State.CLOSED } != false
            } }
            clean { BbsService.turnOff(context) }
            clean { await(7_000, "service current cleared") { BbsService.current == null && !BbsService.finishing } }
            clean { await(7_000, "owned coordinator drained rather than force-cleared") {
                AndroidBbs.retryPendingWrite()
                coordinatorIdle()
            } }
            clean { AndroidBbs.hangUp() }
            clean { await(3_000, "all introduced BBS watcher threads retired") {
                Thread.getAllStackTraces().keys.none { it.isAlive && it.name == BbsService.WATCHER_NAME && it !in priorWatchers }
            } }
            BbsService.factory = previousFactory
            relay?.let { owned -> clean { owned.close() }; clean { assertTrue("owned TestRelay threads retired", owned.awaitOwnedThreads()) } }
            cleanupEstablished = cleanupFailure == null
            cleanupFailure?.let { cleanup ->
                val original = primary
                if (original == null) { methodFailure = cleanup; throw cleanup }
                if (original !== cleanup) original.addSuppressed(cleanup)
            }
        }
    }
}