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
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NavigationBindingTest {
    private val slot = NavigationSlot(UUID.randomUUID(), NavigationSurface.Primary, CheckpointKind.Manual)
    private fun location(query: String = "original") = ManualLocation(NavigationToken("manual.home"), 1, query)
    private fun source() = NavigationRead(NavigationStatus(UUID.randomUUID(), 7, 1), 7,
        NavigationDecoded.State(PaneNavigation(location())))
    private fun opened(value: NavigationOpen) = (value as NavigationOpen.Opened).handle
    private fun accepted(value: NavigationAdmission) = (value as NavigationAdmission.Accepted).ticket
    private fun published(value: RestorationOutcome) = (value as RestorationOutcome.Published).value
    private fun plan(handle: NavigationHandle): NavigationPlan {
        val read = handle.current.value.snapshot
        return NavigationPlan(read.status.generation, read.status.epoch, UUID.randomUUID(),
            NavigationRevision.At(read.revision ?: 0), NavigationCodec.encode(PaneNavigation(location("updated"))))
    }
    private class Availability : NavigationAvailability {
        override val stamp = UUID.randomUUID()
        var calls = 0
        var onManual: suspend () -> Unit = {}
        override fun isCurrent() = true
        override suspend fun manual(location: ManualLocation): AvailabilityEvidence<ManualAvailability> {
            calls++; onManual(); return AvailabilityEvidence(stamp, ManualAvailability.Present(1, true, true))
        }
        override suspend fun settings(location: SettingsLocation): AvailabilityEvidence<SettingsAvailability> = error("Wrong pane")
        override suspend fun browse(location: BrowseLocation): AvailabilityEvidence<BrowseAvailability> = error("Wrong pane")
    }
    private class Fixture(initial: NavigationRead) {
        val scheduler = WriterScheduler()
        var next = initial
        var failRead = false
        val queue = NavigationQueue(scheduler, { NavigationResult.Conflict(next.revision ?: 0) }, {
            if (failRead) throw IOException("read fixture") else next
        })
        suspend fun refresh(handle: NavigationHandle) { (queue.submit(handle, planFor(handle)) as NavigationAdmission.Accepted).ticket.await() }
        private fun planFor(handle: NavigationHandle): NavigationPlan {
            val read = handle.current.value.snapshot
            return NavigationPlan(read.status.generation, read.status.epoch, UUID.randomUUID(),
                NavigationRevision.At(read.revision ?: 0), NavigationCodec.encode(PaneNavigation(ManualLocation(NavigationToken("manual.home"), 1))))
        }
    }

    @Test fun boundCheckpointIsOwnedAndCapturedBeforeLookupWithoutTrustingUiSnapshot(): Unit = runBlocking {
        val history = mutableListOf<NavigationLocation>(location("history"))
        val original = source().copy(decoded = NavigationDecoded.State(PaneNavigation(location(), history)))
        val fixture = Fixture(original)
        try {
            val h = opened(fixture.queue.open(slot, UUID.randomUUID())); history.clear()
            val restored = published(fixture.queue.restore(h, Availability()))
            val retained = (restored.stored.decoded as NavigationDecoded.State).value as PaneNavigation
            assertEquals(listOf(location("history")), retained.history)
            assertEquals(original.revision, restored.stored.revision)
            assertEquals(restored, h.restoration.value.lastResolved)
        } finally { fixture.scheduler.close() }
    }

    @Test fun changedGenerationSlotRevisionContentAndRemovalInvalidateOldLookupAndOutput(): Unit = runBlocking {
        withTimeout(15_000) {
            for (change in 0..3) {
                val initial = source(); val fixture = Fixture(initial)
                val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
                try {
                    val h = opened(fixture.queue.open(slot, UUID.randomUUID())); val a = Availability()
                    published(fixture.queue.restore(h, a))
                    a.onManual = { entered.complete(Unit); release.await() }
                    val old = async { fixture.queue.restore(h, a) }; entered.await()
                    fixture.next = when (change) {
                        0 -> initial.copy(status = initial.status.copy(generation = UUID.randomUUID()))
                        1 -> initial.copy(status = initial.status.copy(revision = 8), revision = 8)
                        2 -> initial.copy(decoded = NavigationDecoded.State(PaneNavigation(location("changed"))))
                        else -> initial.copy(status = initial.status.copy(revision = 8), revision = null, decoded = null)
                    }
                    fixture.refresh(h)
                    assertNull(h.restoration.value.lastResolved); assertFalse(h.restoration.value.pending)
                    release.complete(Unit); assertEquals(RestorationOutcome.Superseded, old.await())
                    val current = published(fixture.queue.restore(h, Availability()))
                    assertEquals(fixture.next, current.stored)
                    if (change == 3) assertEquals(setOf(RestoreIssue.FirstUse), current.issues)
                } finally { release.complete(Unit); fixture.scheduler.close() }
            }
        }
    }

    @Test fun unrelatedCountersAndFailedRefreshDoNotInvalidateIndependentRestoreState(): Unit = runBlocking {
        withTimeout(10_000) {
            val initial = source(); val fixture = Fixture(initial)
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            try {
                val h = opened(fixture.queue.open(slot, UUID.randomUUID())); val a = Availability()
                val prior = published(fixture.queue.restore(h, a))
                a.onManual = { entered.complete(Unit); release.await() }
                val lookup = async { fixture.queue.restore(h, a) }; entered.await()
                val request = h.restoration.value.requestId
                fixture.next = initial.copy(status = initial.status.copy(revision = 500, epoch = 9)); fixture.refresh(h)
                fixture.failRead = true; fixture.refresh(h)
                assertTrue(h.current.value.refreshFailed); assertTrue(h.restoration.value.pending)
                assertEquals(request, h.restoration.value.requestId); assertEquals(prior, h.restoration.value.lastResolved)
                release.complete(Unit); val result = published(lookup.await())
                assertEquals(initial, result.stored); assertEquals(result, h.restoration.value.lastResolved)
            } finally { release.complete(Unit); fixture.scheduler.close() }
        }
    }

    @Test fun releaseRetiresInflightResultAndReopenHasIndependentOwnership(): Unit = runBlocking {
        withTimeout(10_000) {
            val fixture = Fixture(source()); val foreign = Fixture(source())
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            try {
                val h = opened(fixture.queue.open(slot, UUID.randomUUID())); val a = Availability()
                published(fixture.queue.restore(h, a))
                a.onManual = { entered.complete(Unit); release.await() }
                val old = async { fixture.queue.restore(h, a) }; entered.await()
                assertNull(fixture.queue.release(h)); assertTrue(h.restoration.value.retired)
                assertNull(h.restoration.value.lastResolved)
                val fresh = opened(fixture.queue.open(slot, h.origin)); val current = published(fixture.queue.restore(fresh, Availability()))
                release.complete(Unit); assertEquals(RestorationOutcome.Superseded, old.await())
                assertEquals(RestorationOutcome.Superseded, fixture.queue.restore(h, a))
                assertEquals(RestorationOutcome.Superseded, foreign.queue.restore(fresh, a))
                assertEquals(current, fresh.restoration.value.lastResolved); assertEquals(2, a.calls)
            } finally { release.complete(Unit); fixture.scheduler.close(); foreign.scheduler.close() }
        }
    }

    @Test fun busyReleasePreservesOwnerAndCloseRetiresBeforeDrainingAcceptedWrite(): Unit = runBlocking {
        withTimeout(10_000) {
            val initial = source(); val scheduler = WriterScheduler()
            val writing = CompletableDeferred<Unit>(); val writeRelease = CompletableDeferred<Unit>()
            val lookupEntered = CompletableDeferred<Unit>(); val lookupRelease = CompletableDeferred<Unit>()
            val q = NavigationQueue(scheduler, { writing.complete(Unit); writeRelease.await(); NavigationResult.Conflict(7) }, { initial })
            try {
                val h = opened(q.open(slot, UUID.randomUUID())); val a = Availability()
                val prior = published(q.restore(h, a))
                val ticket = accepted(q.submit(h, plan(h))); writing.await()
                assertEquals(NavigationResult.Busy, q.release(h)); assertFalse(h.restoration.value.retired)
                assertEquals(prior, h.restoration.value.lastResolved)
                a.onManual = { lookupEntered.complete(Unit); lookupRelease.await() }
                val lookup = async { q.restore(h, a) }; lookupEntered.await()
                // A collector reenters from another thread. It would deadlock if retirement held the scheduler lock.
                val observer = async(Dispatchers.Unconfined) {
                    h.restoration.first { it.retired }
                    runBlocking(Dispatchers.Default) { scheduler.load() }
                }
                val closing = launch { scheduler.close() }; observer.await()
                assertTrue(scheduler.load().closing); assertTrue(closing.isActive)
                assertNull(h.restoration.value.lastResolved); assertFalse(h.restoration.value.pending)
                lookupRelease.complete(Unit); assertEquals(RestorationOutcome.Superseded, lookup.await())
                writeRelease.complete(Unit); assertEquals(NavigationResult.Conflict(7), ticket.await().result); closing.join()
                assertTrue(h.restoration.value.retired); assertNull(h.restoration.value.lastResolved)
                assertEquals(RestorationOutcome.Superseded, q.restore(h, Availability()))
            } finally { writeRelease.complete(Unit); lookupRelease.complete(Unit); scheduler.close() }
        }
    }

    @Test fun oldCancellationCannotClearNewRequestAndExplicitInvalidationClearsObsoleteOutput(): Unit = runBlocking {
        withTimeout(10_000) {
            val fixture = Fixture(source()); val first = CompletableDeferred<Unit>(); val second = CompletableDeferred<Unit>()
            try {
                val h = opened(fixture.queue.open(slot, UUID.randomUUID())); val a = Availability()
                val prior = published(fixture.queue.restore(h, a))
                a.onManual = { first.complete(Unit); awaitCancellation() }
                val old = launch { fixture.queue.restore(h, a) }; first.await()
                val next = Availability().also { it.onManual = { second.complete(Unit); awaitCancellation() } }
                val newer = launch { fixture.queue.restore(h, next) }; second.await()
                val id = h.restoration.value.requestId; old.cancelAndJoin()
                assertTrue(h.restoration.value.pending); assertEquals(id, h.restoration.value.requestId)
                newer.cancelAndJoin(); assertFalse(h.restoration.value.pending); assertEquals(prior, h.restoration.value.lastResolved)
                h.invalidateRestoration(); assertNull(h.restoration.value.lastResolved)
                assertFalse(h.restoration.value.retired); published(fixture.queue.restore(h, Availability()))
            } finally { fixture.scheduler.close() }
        }
    }

    @Test fun publicationRacesCannotReintroduceOutputAfterSourceChangeOrRetirement(): Unit = runBlocking {
        withTimeout(15_000) {
            repeat(64) { n ->
                val initial = source(); val cursor = NavigationRestoreCursor(slot, bound = true); assertTrue(cursor.bind(initial))
                val request = requireNotNull(cursor.begin())
                val result = NavigationRestoration(request.id, initial, RestoredDestination.Recovery(LocalRecoveryPage.ManualContents, ""), emptySet())
                val barrier = CyclicBarrier(2)
                val publishing = async(Dispatchers.Default) { barrier.await(); cursor.publish(result) }
                val invalidating = async(Dispatchers.Default) {
                    barrier.await()
                    if (n % 2 == 0) cursor.retire()
                    else cursor.bind(initial.copy(status = initial.status.copy(revision = 8), revision = 8))
                }
                publishing.await(); invalidating.await()
                assertNull(cursor.current.value.lastResolved); assertFalse(cursor.current.value.pending)
                assertEquals(RestorationOutcome.Superseded, cursor.publish(result))
                if (n % 2 == 0) { assertNull(cursor.begin()); assertFalse(cursor.bind(initial)) }
            }
        }
    }

    @Test fun captureCannotPublishAfterBindingChangesEvenBeforeResolutionStarts(): Unit = runBlocking {
        val cursor = NavigationRestoreCursor(slot, bound = true); val initial = source()
        assertNull(cursor.begin()); cursor.bind(initial)
        val old = requireNotNull(cursor.begin()); assertEquals(initial, old.checkpoint)
        val latest = initial.copy(status = initial.status.copy(revision = 8), revision = 8)
        cursor.bind(latest); val current = requireNotNull(cursor.begin())
        assertEquals(latest, current.checkpoint)
        cursor.cancel(old.id); assertTrue(cursor.isCurrent(current.id))
        assertEquals(RestorationOutcome.Superseded, cursor.publish(NavigationRestoration(old.id, old.checkpoint,
            RestoredDestination.Recovery(LocalRecoveryPage.ManualContents, ""), emptySet())))
        assertTrue(cursor.isCurrent(current.id))
    }

    @Test fun closingWhileOpeningCannotBindOrReturnAnActiveHandle(): Unit = runBlocking {
        withTimeout(10_000) {
            val initial = source(); val scheduler = WriterScheduler()
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            val q = NavigationQueue(scheduler, { NavigationResult.Conflict(7) }, { entered.complete(Unit); release.await(); initial })
            try {
                val opening = async { q.open(slot, UUID.randomUUID()) }; entered.await()
                scheduler.close(); release.complete(Unit)
                assertEquals(NavigationOpen.Rejected(NavigationResult.Closed), opening.await())
                assertEquals(0, scheduler.load().registeredSlots)
            } finally { release.complete(Unit); scheduler.close() }
        }
    }

    @Test fun retiringSlotStaysReservedAndVisibleToConcurrentCloseUntilFenceCompletes(): Unit = runBlocking {
        withTimeout(10_000) {
            val fixture = Fixture(source()); val entered = CompletableDeferred<Unit>(); val release = CountDownLatch(1)
            try {
                val h = opened(fixture.queue.open(slot, UUID.randomUUID()))
                published(fixture.queue.restore(h, Availability()))
                val observer = async(Dispatchers.Unconfined) {
                    h.restoration.first { it.retired }; entered.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS))
                }
                val retiring = async(Dispatchers.Default) { fixture.queue.release(h) }; entered.await()
                assertEquals(1, fixture.scheduler.load().registeredSlots)
                assertEquals(RegistrationResult.Rejected(SchedulerRefusal.Busy), fixture.scheduler.register(slot))
                assertEquals(NavigationAdmission.Rejected(NavigationResult.Invalid), fixture.queue.submit(h, plan(h)))
                fixture.scheduler.close()
                assertEquals(0, fixture.scheduler.load().registeredSlots)
                assertTrue(h.restoration.value.retired); assertNull(h.restoration.value.lastResolved)
                assertEquals(RestorationOutcome.Superseded, fixture.queue.restore(h, Availability()))
                release.countDown(); assertNull(retiring.await()); observer.await()
            } finally { release.countDown(); fixture.scheduler.close() }
        }
    }

    @Test fun confirmedNewWriteWithFailedReadDetachesOldSourceUntilExactRetryRefreshesIt(): Unit = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "persistence-test-binding-${UUID.randomUUID()}.db"; val store = DurableStore.open(context, name)
        val scheduler = WriterScheduler(); var failRead = false
        val q = NavigationQueue(scheduler, store::checkpoint, { if (failRead) throw IOException("read fixture") else store.navigation(it) })
        try {
            val h = opened(q.open(slot, UUID.randomUUID())); val a = Availability()
            published(q.restore(h, a)); failRead = true
            val outcome = accepted(q.submit(h, plan(h))).await()
            assertTrue(outcome.result is NavigationResult.Durable); assertNull(outcome.snapshot)
            assertTrue(h.current.value.refreshFailed); assertNull(h.restoration.value.lastResolved)
            assertEquals(RestorationOutcome.Superseded, q.restore(h, a)); assertEquals(0, a.calls)
            failRead = false
            val replay = accepted(q.retry(h, requireNotNull(outcome.command))).await()
            assertEquals(outcome.result, replay.result)
            val latest = published(q.restore(h, a)); assertEquals(store.navigation(slot), latest.stored)
            // An already observed receipt cannot invalidate a later resolved source, even when rereading fails.
            failRead = true; accepted(q.retry(h, requireNotNull(outcome.command))).await()
            assertEquals(latest, h.restoration.value.lastResolved)
            assertTrue(store.undoHistory().isEmpty()); assertTrue(store.drafts().isEmpty())
        } finally { scheduler.close(); store.close(); deleteTestDatabase(context, name) }
    }

    @Test fun recoveryInspectionRetiresOldRestoreAndNewOwnerResolvesRetainedCheckpoint(): Unit = runBlocking {
        withTimeout(10_000) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val name = "persistence-test-binding-recovery-${UUID.randomUUID()}.db"; val store = DurableStore.open(context, name)
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            try {
                val q = store.checkpoints(); val h = opened(q.open(slot, UUID.randomUUID()))
                assertTrue(accepted(q.submit(h, plan(h))).await().result is NavigationResult.Durable)
                val retained = store.navigation(slot); val settings = store.snapshot(); val a = Availability()
                a.onManual = { entered.complete(Unit); release.await() }
                val lookup = async { q.restore(h, a) }; entered.await()
                store.inspectRecovery(); assertTrue(h.restoration.value.retired)
                release.complete(Unit); assertEquals(RestorationOutcome.Superseded, lookup.await())
                store.cancelRecoveryInspection(); val current = store.checkpoints()
                val fresh = opened(current.open(slot, h.origin)); val result = published(current.restore(fresh, Availability()))
                assertEquals(retained, result.stored); assertEquals(settings, store.snapshot())
                assertEquals(RestorationOutcome.Superseded, q.restore(h, Availability()))
            } finally { release.complete(Unit); store.close(); deleteTestDatabase(context, name) }
        }
    }
}
