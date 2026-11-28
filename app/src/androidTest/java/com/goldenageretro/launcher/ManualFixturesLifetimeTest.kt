/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.ManualSearchHarness.Companion.FACTS
import com.goldenageretro.launcher.ManualSearchHarness.Companion.WAIT_MS
import com.goldenageretro.persistence.ManualKeepAdmission
import com.goldenageretro.persistence.ManualKeepResult
import com.goldenageretro.persistence.ManualPlace
import com.goldenageretro.persistence.ManualPlaces
import com.goldenageretro.persistence.ManualPlacesOpen
import com.goldenageretro.persistence.ManualRestored
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Manual fixtures' own cleanup boundary (baseline 214; INV-40/90/96/129/131), on real jobs, owned gates and real
 * facade slots: a slot is released only after every owned actor ended, failures are kept while safe cleanup continues,
 * an unconfirmed end keeps the slot, and a repeat cleanup releases nothing twice yet forgets no earlier failure. The
 * failure paths use 0 ms bounds, so nothing waits on a clock. Each case's own gates are released in finally; the
 * case's @After then ends and releases whatever is left through the same boundary.
 */
@RunWith(AndroidJUnit4::class)
class ManualFixturesLifetimeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = ManualFixtures(context)

    /** Injected worker errors this case already proved its default disposal reports (baseline 214C1). */
    private val provenErrors = mutableListOf<Throwable>()

    /** The default disposal; its failure fails the case unless it is exactly the report of [provenErrors]. */
    @After fun dispose() {
        val cleanup = fixtures.conclude()
        val failure = cleanup.failure ?: return
        if (!onlyProvenErrors(cleanup)) throw failure
    }

    /**
     * True only when [cleanup]'s failure is exactly the unhandled-error report of this case's proven injected errors:
     * nothing retained, the shared unhandled record holding just those instances, and nothing else failed (a failed
     * close, an unconfirmed actor or a slot failure changes the message or the suppressed causes).
     */
    private fun onlyProvenErrors(cleanup: ManualFixtures.Cleanup): Boolean {
        val failure = cleanup.failure ?: return false
        val unhandled = synchronized(fixtures.unhandled) { fixtures.unhandled.toList() }
        return listOf(
            provenErrors.isNotEmpty() && cleanup.retained.isEmpty(),
            sameInstances(unhandled, provenErrors),
            sameInstances(failure.suppressed.toList(), unhandled),
            failure.message == "cleanup: [unhandled worker errors: $unhandled]",
        ).all { it }
    }

    private fun sameInstances(found: List<Throwable>, expected: List<Throwable>) =
        found.size == expected.size && found.all { error -> expected.any { it === error } }

    /** Runs [block], then cancels this test's own [parent] and confirms it ended; keeps [block]'s failure first. */
    private fun <T> withOwnParent(parent: Job, block: () -> T): T {
        val outcome = runCatching(block)
        parent.cancel()
        val ended = runBlocking { withTimeoutOrNull(WAIT_MS) { parent.join() } } != null && parent.isCompleted
        if (!ended) {
            val failure = AssertionError("cleanup: this test's own parent did not end within $WAIT_MS ms")
            outcome.exceptionOrNull()?.addSuppressed(failure) ?: throw failure
        }
        return outcome.getOrThrow()
    }

    /** An owned child whose finalizer, after cancellation, waits for [held], then runs [atFinish]. */
    private class HeldChild(scope: CoroutineScope, atFinish: () -> Unit = {}) {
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
                atFinish()
                finished.complete(Unit)
            }
        }
    }

    private fun ownedChild(atFinish: () -> Unit = {}) =
        HeldChild(fixtures.actors.scope(fixtures.actors.parent(), Dispatchers.Main.immediate), atFinish)

    /** Sets [workspace]'s place through the facade (a slot this case owns) and proves it kept. */
    private fun start(workspace: UUID) = runBlocking {
        val places = (ManualPlaces.open(context, fixtures.slot(workspace)) as ManualPlacesOpen.Opened).places
        val admission = places.keep(ManualPlace("start"), FACTS, false)
        val result = (admission as ManualKeepAdmission.Accepted).ticket.await()
        assertTrue("prerequisite: the starting place is kept ($result)", result is ManualKeepResult.Kept)
    }

    private fun stored(workspace: UUID): ManualPlace? = runBlocking {
        val places = (ManualPlaces.open(context, fixtures.slot(workspace)) as ManualPlacesOpen.Opened).places
        (places.restore(FACTS) as? ManualRestored.Place)?.place
    }

    private fun open(workspace: UUID): suspend () -> ManualPlacesOpen = { ManualPlaces.open(context, workspace) }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun keepOnMain(keeper: ManualPlaceKeeper, query: String): ManualKeepStatus {
        var admitted: ManualKeepStatus? = null
        onMain {
            keeper.keep(ManualPlace(query), FACTS, false)
            admitted = keeper.keep.value.status
        }
        return checkNotNull(admitted)
    }

    private fun <T> within(what: String, block: suspend () -> T): T = runBlocking {
        try { withTimeout(WAIT_MS) { block() } } catch (_: TimeoutCancellationException) {
            throw AssertionError("$what within $WAIT_MS ms")
        }
    }

    /** Every message of [failure] and of what it carries suppressed. */
    private fun describe(failure: Throwable?): String =
        (listOfNotNull(failure) + failure?.suppressed.orEmpty()).joinToString(" | ") { it.message.orEmpty() }

    // f01
    @Test fun f01AnOwnedSlotIsReleasedOnlyAfterEveryOwnedActorEnded() {
        val workspace = ManualSearchHarness.workspace("fixtures.01")
        start(workspace)
        val ownedAtFinish = AtomicReference<Boolean?>(null)
        val child = ownedChild { ownedAtFinish.set(workspace in fixtures.ownedSlots) }
        try {
            within("prerequisite: the owned child started") { child.started.await() }
            val cleanup = runBlocking {
                val run = async(Dispatchers.IO) { fixtures.conclude() }
                // Every exit releases the held finalizer before this scope can wait for the cleanup child (214C1).
                val finalizing = try {
                    withTimeoutOrNull(WAIT_MS) { child.finalizing.await() } != null
                } finally {
                    child.held.complete(Unit)
                }
                val ran = withTimeoutOrNull(WAIT_MS) { run.await() }
                if (!finalizing || ran == null) {
                    run.cancel()
                    throw AssertionError("prerequisite: cleanup reached the owned finalizer ($finalizing) and " +
                        "returned within $WAIT_MS ms").also { error -> ran?.failure?.let(error::addSuppressed) }
                }
                ran
            }
            assertEquals("the slot was still owned when the sibling finalizer finished", true, ownedAtFinish.get())
            assertEquals("then the slot was released, once", listOf(workspace), cleanup.released)
            assertNull("and the cleanup is clean (${describe(cleanup.failure)})", cleanup.failure)
            assertTrue("nothing is retained", cleanup.retained.isEmpty())
        } finally {
            child.held.complete(Unit)
        }
    }

    // f02
    @Test fun f02AFailedCloseIsKeptWhileAConfirmedEndStillReleasesTheSlot() {
        val workspace = ManualSearchHarness.workspace("fixtures.02")
        start(workspace)
        val reached = CompletableDeferred<Unit>()
        val held = CompletableDeferred<Unit>()
        val keeper = fixtures.keeper(open(workspace), await = { ticket ->
            reached.complete(Unit)
            held.await()
            ticket.await()
        })
        try {
            keepOnMain(keeper, "held")
            within("prerequisite: the admitted place is held at its wait") { reached.await() }
            // A 0 ms close cannot finish a held place: it fails at once and cancels only this keeper's worker.
            val cleanup = fixtures.conclude(closeDeadline = 0)
            assertTrue("the failed close is kept as the cleanup failure (${describe(cleanup.failure)})",
                "did not close within 0 ms" in describe(cleanup.failure))
            assertEquals("the confirmed end still releases the slot, once", listOf(workspace), cleanup.released)
            assertTrue("the failure is in this case's history",
                fixtures.disposalFailures.any { it === cleanup.failure })
        } finally {
            held.complete(Unit)
        }
    }

    // f03
    @Test fun f03AnUnconfirmedEndRetainsTheSlotUntilALaterCleanupRecovers() {
        val workspace = ManualSearchHarness.workspace("fixtures.03")
        start(workspace)
        val child = ownedChild()
        try {
            within("prerequisite: the owned child started") { child.started.await() }
            // A 0 ms join confirms nothing: the child's lifetime stays unknown.
            val unknown = fixtures.conclude(joinDeadline = 0)
            assertTrue("an actor not confirmed terminal keeps its slot (${unknown.released}, ${unknown.retained})",
                unknown.released.isEmpty() && unknown.retained == listOf(workspace))
            assertTrue("and the retention is reported (${describe(unknown.failure)})",
                "test slots retained" in describe(unknown.failure))
            child.held.complete(Unit)
            within("prerequisite: the owned child ended") { child.finished.await() }
            val recovered = fixtures.conclude()
            assertEquals("a later cleanup releases the retained slot, once", listOf(workspace), recovered.released)
            assertNull("the recovery itself is clean (${describe(recovered.failure)})", recovered.failure)
            assertEquals("the earlier retention failure is kept after recovery", listOf(unknown.failure),
                fixtures.disposalFailures)
        } finally {
            child.held.complete(Unit)
        }
    }

    // f04
    @Test fun f04IndependentFailuresAreAllKeptAndEverySlotIsStillReleased() {
        val first = ManualSearchHarness.workspace("fixtures.04a")
        val second = ManualSearchHarness.workspace("fixtures.04b")
        start(first)
        start(second)
        val reached = CompletableDeferred<Unit>()
        val held = CompletableDeferred<Unit>()
        val heldKeeper = fixtures.keeper(open(first), await = { ticket ->
            reached.complete(Unit)
            held.await()
            ticket.await()
        })
        val defect = IllegalStateException("injected worker defect (baseline 214 test)")
        val faultyKeeper = fixtures.keeper(open(second), observe = { _, _ -> throw defect })
        try {
            keepOnMain(heldKeeper, "held")
            keepOnMain(faultyKeeper, "faulty")
            within("prerequisite: the held place reached its wait") { reached.await() }
            within("prerequisite: the defect reached the unhandled record") {
                while (synchronized(fixtures.unhandled) { fixtures.unhandled.none { it === defect } }) yield()
            }
            val cleanup = fixtures.conclude(closeDeadline = 0)
            val reported = describe(cleanup.failure)
            assertTrue("the failed close is reported ($reported)", "did not close within 0 ms" in reported)
            assertTrue("the unhandled defect stays a cleanup failure ($reported)",
                cleanup.failure?.suppressed.orEmpty().any { it === defect })
            assertEquals("cleanup continued: every slot was released", setOf(first, second), cleanup.released.toSet())
            assertTrue("the defect is still observable in unhandled",
                synchronized(fixtures.unhandled) { fixtures.unhandled.any { it === defect } })
            // 214C1: the default disposal keeps reporting the same instance; only once proven may teardown accept it.
            val defaultRun = fixtures.conclude()
            assertTrue("the default disposal still reports the injected defect (${describe(defaultRun.failure)})",
                defaultRun.failure?.suppressed.orEmpty().any { it === defect })
            provenErrors += defect
            assertTrue("the default disposal's failure is exactly the proven defect's report",
                onlyProvenErrors(defaultRun))
            assertFalse("a teardown failure beyond the proven injected defect is never accepted",
                onlyProvenErrors(cleanup))
        } finally {
            held.complete(Unit)
        }
    }

    // f05
    @Test fun f05ARepeatCleanupReleasesNothingTwice() {
        val workspace = ManualSearchHarness.workspace("fixtures.05")
        start(workspace)
        val first = fixtures.conclude()
        assertEquals("prerequisite: the first cleanup released the slot", listOf(workspace), first.released)
        assertNull("prerequisite: the first cleanup is clean (${describe(first.failure)})", first.failure)
        val again = fixtures.conclude()
        assertTrue("a repeat cleanup releases nothing twice (${again.released}; ${describe(again.failure)})",
            again.released.isEmpty() && again.failure == null)
        assertTrue("the history stays empty", fixtures.disposalFailures.isEmpty())
    }

    // f06
    @Test fun f06TheDefaultDisposeEndsEveryOwnedActorAndSparesAnUnrelatedScope() {
        val workspace = ManualSearchHarness.workspace("fixtures.06")
        start(workspace)
        // This test owns the unrelated parent: the fixture never touches it, and the test ends it below (214C1).
        val unrelatedParent = SupervisorJob()
        val unrelated = CoroutineScope(unrelatedParent + Dispatchers.Main.immediate)
        val bystander = unrelated.launch { awaitCancellation() }
        withOwnParent(unrelatedParent) {
            val keeper = fixtures.keeper(open(workspace))
            keepOnMain(keeper, "mine")
            within("the place is kept") { keeper.keep.first { it.status == ManualKeepStatus.Kept } }
            assertEquals("prerequisite: the store holds the place", "mine", stored(workspace)?.query)
            fixtures.dispose()
            assertTrue("the default dispose released every owned slot", fixtures.ownedSlots.isEmpty())
            assertEquals("the keeper's actor ended: it refuses visibly", ManualKeepStatus.Failed,
                keepOnMain(keeper, "later"))
            assertTrue("an unrelated caller scope survives", bystander.isActive)
            assertTrue("a clean dispose leaves no failure history", fixtures.disposalFailures.isEmpty())
        }
    }
}
