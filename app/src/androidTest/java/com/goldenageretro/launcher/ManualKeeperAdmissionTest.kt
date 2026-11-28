/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.ManualSearchHarness.Companion.FACTS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.WAIT_MS
import com.goldenageretro.persistence.ManualKeepAdmission
import com.goldenageretro.persistence.ManualKeepResult
import com.goldenageretro.persistence.ManualKeepTicket
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualPlaces
import com.goldenageretro.persistence.ManualPlacesOpen
import com.goldenageretro.persistence.ManualRestored
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The keeper's admission thread (baseline 210; INV-89/90/91), on the real facade and store with owned test slots.
 * A keeper's scope must use a Main dispatcher, and keep() must run on the Android main thread: anything else is a
 * programmer error refused before it opens, starts or admits anything, never a fabricated keep status. Restore and
 * close stay usable from a background thread, and closing or refusing a keeper never ends its caller's parent job.
 * The test thread is the instrumentation thread, never the main one; gates and keepers are owned by [OwnedKeepers],
 * slots by [ManualFixtures].
 */
@RunWith(AndroidJUnit4::class)
class ManualKeeperAdmissionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = ManualFixtures(context)
    private val owned = OwnedKeepers()

    /**
     * Every owned actor is ended and confirmed terminal first; only then are the test slots drained and released
     * (baseline 211). Both failures are kept, the first with the second suppressed.
     */
    @After fun dispose() {
        owned.conclude(owned.dispose(), fixtures::dispose)?.let { throw it }
    }

    private fun session(workspace: UUID): ManualPlaces = runBlocking {
        (ManualPlaces.open(context, fixtures.slot(workspace)) as ManualPlacesOpen.Opened).places
    }

    /** Sets [workspace]'s place through the facade and proves it kept, so every case starts from a known place. */
    private fun start(workspace: UUID, place: ManualPlace) = runBlocking {
        val admission = session(workspace).keep(place, FACTS, false)
        val result = (admission as ManualKeepAdmission.Accepted).ticket.await()
        assertTrue("prerequisite: the starting place is kept ($result)", result is ManualKeepResult.Kept)
    }

    private fun stored(workspace: UUID): ManualPlace? = runBlocking {
        (session(workspace).restore(FACTS) as? ManualRestored.Place)?.place
    }

    /** The facade's own open of [workspace], counting each call. */
    private fun counted(workspace: UUID, opens: AtomicInteger): suspend () -> ManualPlacesOpen = {
        opens.incrementAndGet()
        ManualPlaces.open(context, fixtures.slot(workspace))
    }

    /**
     * The facade's own open of [workspace], counted, with the first open held at an owned gate (baselines 211 and
     * 212): a cached session answers without suspending, so without the gate a Main.immediate worker could pass Queued
     * before the same call's status is read.
     */
    private inner class HeldOpen(private val workspace: UUID) {
        val opens = AtomicInteger()
        val reached = CompletableDeferred<Unit>()
        val release = owned.gate()

        suspend fun open(): ManualPlacesOpen {
            if (opens.getAndIncrement() == 0) {
                reached.complete(Unit)
                release.await()
            }
            return ManualPlaces.open(context, fixtures.slot(workspace))
        }
    }

    private fun mainScope(dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate) =
        owned.scope(owned.parent(), dispatcher)

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    /** Runs [block] on this test thread, which must not be the main one, and answers what it threw. */
    private fun offMain(block: () -> Unit): Throwable? {
        check(!Looper.getMainLooper().isCurrentThread) { "prerequisite: the test thread is not the main thread" }
        return runCatching(block).exceptionOrNull()
    }

    private fun <T> within(what: String, block: suspend () -> T): T = runBlocking {
        try { withTimeout(WAIT_MS) { block() } } catch (_: TimeoutCancellationException) {
            throw AssertionError("$what within $WAIT_MS ms")
        }
    }

    private fun status(keeper: ManualPlaceKeeper): ManualKeepStatus {
        var status: ManualKeepStatus? = null
        onMain { status = keeper.keep.value.status }
        return checkNotNull(status)
    }

    /** [keeper] keeps [query] on the main thread; answers the status the same call left. */
    private fun keepOnMain(keeper: ManualPlaceKeeper, query: String): ManualKeepStatus {
        var admitted: ManualKeepStatus? = null
        onMain {
            keeper.keep(ManualPlace(query), FACTS, false)
            admitted = keeper.keep.value.status
        }
        return checkNotNull(admitted)
    }

    private fun aValidScopeAdmitsAndKeepsDurably(name: String, dispatcher: CoroutineDispatcher, label: String) {
        val workspace = ManualSearchHarness.workspace(name)
        start(workspace, ManualPlace("start"))
        val held = HeldOpen(workspace)
        val keeper = owned.keeper(held::open, mainScope(dispatcher))
        assertEquals("a $label scope admits in the same call", ManualKeepStatus.Queued, keepOnMain(keeper, "mine"))
        within("the $label worker reaches its held first open") { held.reached.await() }
        assertEquals("held at its open, the $label place is still only queued", ManualKeepStatus.Queued,
            status(keeper))
        held.release.complete(Unit)
        within("the $label scope's place is kept") { keeper.keep.first { it.status == ManualKeepStatus.Kept } }
        assertEquals("Kept means the store holds the place", "mine", stored(workspace)?.query)
    }

    // a01
    @Test fun a01AMainScopeAdmitsAndKeepsDurably() =
        aValidScopeAdmitsAndKeepsDurably("admission.01", Dispatchers.Main, "Main")

    // a02
    @Test fun a02AMainImmediateScopeAdmitsAndKeepsDurably() =
        aValidScopeAdmitsAndKeepsDurably("admission.02", Dispatchers.Main.immediate, "Main.immediate")

    // a03
    @Test fun a03DefaultAndUnconfinedScopesAreRefusedBeforeAnyOpenOrChild() {
        val workspace = ManualSearchHarness.workspace("admission.03")
        for ((label, dispatcher) in listOf("Default" to Dispatchers.Default, "Unconfined" to Dispatchers.Unconfined)) {
            val parent = owned.parent()
            val opens = AtomicInteger()
            val refused = runCatching {
                owned.keeper(counted(workspace, opens), owned.scope(parent, dispatcher))
            }.exceptionOrNull()
            assertTrue("a $label scope is refused ($refused)", refused is IllegalArgumentException)
            assertEquals("a refused $label scope started no child", 0, parent.children.count())
            assertEquals("a refused $label scope opened nothing", 0, opens.get())
            assertTrue("the caller's parent job survives a refused $label scope", parent.isActive)
        }
    }

    // a04
    @Test fun a04AnOffMainKeepBeforeTheFirstAdmissionAdmitsNothing() {
        val workspace = ManualSearchHarness.workspace("admission.04")
        start(workspace, ManualPlace("start"))
        val held = HeldOpen(workspace)
        val keeper = owned.keeper(held::open, mainScope())
        val thrown = offMain { keeper.keep(ManualPlace("intruder"), FACTS, false) }
        assertTrue("an off-main keep is refused as a programmer error ($thrown)", thrown is IllegalStateException)
        assertEquals("an off-main keep leaves the status as it was", ManualKeepStatus.Idle, status(keeper))
        assertEquals("an off-main keep opened nothing", 0, held.opens.get())
        assertFalse("the refused off-main keep never reached the first open", held.reached.isCompleted)
        assertEquals("an off-main keep wrote nothing", "start", stored(workspace)?.query)
        assertEquals("the next main-thread keep is admitted", ManualKeepStatus.Queued, keepOnMain(keeper, "mine"))
        within("the main-thread keep reaches the held first open") { held.reached.await() }
        assertEquals("held at its open, the main-thread place is still only queued", ManualKeepStatus.Queued,
            status(keeper))
        held.release.complete(Unit)
        within("the main-thread place is kept") { keeper.keep.first { it.status == ManualKeepStatus.Kept } }
        assertEquals("the store holds only the main-thread place", "mine", stored(workspace)?.query)
    }

    // a05
    @Test fun a05AnOffMainKeepWhileAnOlderTicketIsHeldChangesNothing() {
        val workspace = ManualSearchHarness.workspace("admission.05")
        start(workspace, ManualPlace("start"))
        val reached = CompletableDeferred<ManualKeepTicket>()
        val release = owned.gate()
        val waits = AtomicInteger()
        val keeper = owned.keeper({ ManualPlaces.open(context, workspace) }, mainScope(), await = { ticket ->
            if (waits.getAndIncrement() == 0) {
                reached.complete(ticket)
                release.await()
            }
            ticket.await()
        })
        keepOnMain(keeper, "older")
        val older = within("the older place's ticket is accepted and held") { reached.await() }
        assertEquals("prerequisite: the older place is pending", ManualKeepStatus.Pending, status(keeper))
        val thrown = offMain { keeper.keep(ManualPlace("intruder"), FACTS, false) }
        assertTrue("an off-main keep is refused as a programmer error ($thrown)", thrown is IllegalStateException)
        assertEquals("an off-main keep changes no status", ManualKeepStatus.Pending, status(keeper))
        release.complete(Unit)
        assertTrue("prerequisite: the older place became durable",
            runBlocking { older.await() } is ManualKeepResult.Kept)
        within("the older place, still the newest intent, is reported Kept") {
            keeper.keep.first { it.status == ManualKeepStatus.Kept }
        }
        assertEquals("the intruder was never written", "older", stored(workspace)?.query)
    }

    // a06
    @Test fun a06NearOverflowAnOffMainKeepConsumesNoRevision() {
        val workspace = ManualSearchHarness.workspace("admission.06")
        start(workspace, ManualPlace("start"))
        val held = HeldOpen(workspace)
        val keeper = owned.keeper(held::open, mainScope(), start = Long.MAX_VALUE - 1)
        val thrown = offMain { keeper.keep(ManualPlace("intruder"), FACTS, false) }
        assertTrue("an off-main keep is refused as a programmer error ($thrown)", thrown is IllegalStateException)
        val opensBeforeTheValidKeep = held.opens.get()
        assertEquals("after a refused off-main keep, the next valid keep is still admitted", ManualKeepStatus.Queued,
            keepOnMain(keeper, "last"))
        // After the admission assertion, so a guard moved after admission (G3) still fails first there.
        within("the valid keep reaches the held first open") { held.reached.await() }
        assertEquals("held at its open, the last place is still only queued", ManualKeepStatus.Queued, status(keeper))
        assertEquals("the refused off-main keep never reached the first open", 0, opensBeforeTheValidKeep)
        held.release.complete(Unit)
        within("the last revision is kept") { keeper.keep.first { it.status == ManualKeepStatus.Kept } }
        assertEquals("the last valid place is durable", "last", stored(workspace)?.query)
        assertEquals("revisions still never wrap: the next keep is refused at once", ManualKeepStatus.Failed,
            keepOnMain(keeper, "past"))
        assertEquals("the refused keep wrote nothing", "last", stored(workspace)?.query)
    }

    // a07
    @Test fun a07BackgroundRestoreAndCloseStillWorkAndTheParentSurvives() {
        val workspace = ManualSearchHarness.workspace("admission.07")
        start(workspace, ManualPlace("start"))
        val parent = owned.parent()
        val scope = owned.scope(parent, Dispatchers.Main.immediate)
        val sibling = scope.launch { awaitCancellation() }
        val keeper = owned.keeper({ ManualPlaces.open(context, workspace) }, scope)
        val restored = runCatching { runBlocking { keeper.restore(FACTS) } }
        assertEquals("a background restore reads the stored place ($restored)", "start",
            (restored.getOrNull() as? ManualRestored.Place)?.place?.query)
        keepOnMain(keeper, "mine")
        within("the main-thread place is kept") { keeper.keep.first { it.status == ManualKeepStatus.Kept } }
        val closed = runCatching { runBlocking { keeper.close(WAIT_MS) } }
        assertTrue("a background close finishes the keeper ($closed)", closed.getOrNull() == true)
        assertTrue("closing owns only its worker: the parent job survives", parent.isActive)
        assertTrue("and a sibling on the same scope survives", sibling.isActive)
        assertEquals("a closed keeper refuses visibly", ManualKeepStatus.Failed, keepOnMain(keeper, "later"))
        assertEquals("the store holds the last kept place", "mine", stored(workspace)?.query)
    }

    /** An owned child whose finalizer waits for [held] after cancellation; [finalizing] tells it started finalizing. */
    private class HeldFinalizer(scope: CoroutineScope) {
        val started = CompletableDeferred<Unit>()
        val finalizing = CompletableDeferred<Unit>()
        val held = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val job = scope.launch {
            try {
                started.complete(Unit)
                awaitCancellation()
            } finally {
                finalizing.complete(Unit)
                withContext(NonCancellable) { held.await() }
                finished.complete(Unit)
            }
        }
    }

    // a08 (211)
    @Test fun a08CleanupWaitsForAHeldFinalizerBeforeConfirmingTermination() {
        val parent = owned.parent()
        val child = HeldFinalizer(owned.scope(parent, Dispatchers.Main.immediate))
        try {
            within("prerequisite: the owned child started") { child.started.await() }
            runBlocking {
                // Undispatched: cleanup runs on this thread until it first suspends, so a cleanup that never waits
                // for termination has already returned here.
                val cleanup = async(start = CoroutineStart.UNDISPATCHED) { owned.terminate() }
                assertFalse("cleanup has not returned while an owned finalizer is held", cleanup.isCompleted)
                withTimeout(WAIT_MS) { child.finalizing.await() }
                assertTrue("prerequisite: cleanup requested the owned parent's cancellation", parent.isCancelled)
                assertFalse("a cancellation request is not termination", parent.isCompleted)
                child.held.complete(Unit)
                val disposal = withTimeout(WAIT_MS) { cleanup.await() }
                assertTrue("the held finalizer finished before cleanup returned", child.finished.isCompleted)
                assertTrue("then every owned actor is confirmed terminal (${disposal.failures})",
                    disposal.terminal && disposal.failures.isEmpty())
            }
        } finally {
            child.held.complete(Unit)
        }
    }

    // a09 (211)
    @Test fun a09AFailedCloseIsKeptAndConfirmedTerminationStillReleasesTheSlots() {
        val workspace = ManualSearchHarness.workspace("admission.09")
        start(workspace, ManualPlace("start"))
        val reached = CompletableDeferred<Unit>()
        val held = CompletableDeferred<Unit>()
        val keeper = owned.keeper({ ManualPlaces.open(context, workspace) }, mainScope(), await = { ticket ->
            reached.complete(Unit)
            held.await()
            ticket.await()
        })
        try {
            keepOnMain(keeper, "held")
            within("prerequisite: the admitted place is held at its wait") { reached.await() }
            // A 0 ms close cannot finish a held place: it fails at once and cancels only this keeper's worker.
            val disposal = runBlocking { owned.terminate(closeDeadline = 0) }
            assertTrue("the failed close is kept as a cleanup failure (${disposal.failures})",
                disposal.failures.any { "did not close within 0 ms" in it })
            assertTrue("the cancelled worker is still confirmed terminal (${disposal.failures})", disposal.terminal)
            var released = 0
            val failure = owned.conclude(disposal) { released++ }
            assertEquals("confirmed termination still lets the test slots be released", 1, released)
            assertTrue("and the close failure stays the reported cleanup failure ($failure)",
                failure?.message.orEmpty().contains("did not close within 0 ms"))
        } finally {
            held.complete(Unit)
        }
    }

    // a10 (211)
    @Test fun a10AnActorNotConfirmedTerminalKeepsTheSlotsAndIsReported() {
        val parent = owned.parent()
        val child = HeldFinalizer(owned.scope(parent, Dispatchers.Main.immediate))
        try {
            within("prerequisite: the owned child started") { child.started.await() }
            // A 0 ms join confirms nothing: the actor's lifetime stays unknown.
            val disposal = runBlocking { owned.terminate(joinDeadline = 0) }
            within("prerequisite: the owned child is finalizing") { child.finalizing.await() }
            assertFalse("prerequisite: its finalizer is still held", child.finished.isCompleted)
            assertFalse("an owned actor still finalizing is not confirmed terminal", disposal.terminal)
            var released = 0
            val failure = owned.conclude(disposal) { released++ }
            assertEquals("its test slots are kept, never released beneath it", 0, released)
            val reported = (listOfNotNull(failure) + failure?.suppressed.orEmpty())
                .joinToString { it.message.orEmpty() }
            assertTrue("the retention is reported as a cleanup failure ($reported)",
                "not confirmed terminal" in reported && "test slots retained" in reported)
        } finally {
            child.held.complete(Unit)
        }
    }
}
