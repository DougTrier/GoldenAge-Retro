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
import java.io.IOException
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WriterSchedulerTest {
    private open class Work(val label: String, val events: MutableList<String>, val run: suspend () -> Unit = {}) : WriterWork {
        val done = CompletableDeferred<String>()
        override suspend fun execute() { events.add(label); run() }
        override fun complete() { done.complete("complete") }
        override fun failed(error: Exception) { done.complete("failed") }
    }
    private class Checkpoint(label: String, events: MutableList<String>,
        override val cadence: CheckpointCadence = CheckpointCadence.Immediate, val owner: String = "one",
        run: suspend () -> Unit = {}) : Work(label, events, run), CheckpointWork {
        override fun mayReplace(previous: CheckpointWork) = previous is Checkpoint && previous.owner == owner
        override fun superseded(by: CheckpointWork) { done.complete("coalesced:${(by as Checkpoint).label}") }
    }
    private fun events(): MutableList<String> = Collections.synchronizedList(mutableListOf())
    private fun slot() = NavigationSlot(UUID.randomUUID(), NavigationSurface.Primary, CheckpointKind.Manual)
    private fun register(s: WriterScheduler, slot: NavigationSlot = slot()) =
        (s.register(slot) as RegistrationResult.Registered).registration

    @Test fun foregroundFifoAlternatesEightExecutionsWithEarliestDueCheckpoints() = runBlocking {
        withTimeout(10_000) {
            val scheduler = WriterScheduler(); val events = events()
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            try {
                val jobs = (1..20).map { n -> Work("f$n", events) { if (n == 1) { entered.complete(Unit); release.await() } } }
                jobs.forEach { assertNull(scheduler.submit(it)) }; entered.await()
                val first = Checkpoint("n1", events); val second = Checkpoint("n2", events)
                assertNull(scheduler.submit(register(scheduler), first)); assertNull(scheduler.submit(register(scheduler), second))
                release.complete(Unit); scheduler.close()
                assertEquals((1..8).map { "f$it" } + "n1" + (9..16).map { "f$it" } + "n2" + (17..20).map { "f$it" }, events.toList())
                assertTrue((jobs + first + second).all { it.done.await() == "complete" })
            } finally { release.complete(Unit); scheduler.close() }
        }
    }

    @Test fun foregroundCapIncludesRunningWorkAndIsIndependentOfNavigationCapacity() = runBlocking {
        withTimeout(10_000) {
            val scheduler = WriterScheduler(); val events = events()
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            try {
                val running = Work("running", events) { entered.complete(Unit); release.await() }
                assertNull(scheduler.submit(running)); entered.await()
                repeat(127) { assertNull(scheduler.submit(Work("f$it", events))) }
                assertEquals(SchedulerRefusal.Busy, scheduler.submit(Work("refused", events)))
                repeat(16) { assertNull(scheduler.submit(register(scheduler), Checkpoint("n$it", events))) }
                assertEquals(WriterLoad(128, 16, 16, false, false), scheduler.load())
                assertEquals(RegistrationResult.Rejected(SchedulerRefusal.Busy), scheduler.register(slot()))
                release.complete(Unit); scheduler.close()
                assertEquals(144, events.size); assertFalse("refused" in events)
                assertEquals(WriterLoad(0, 0, 0, false, true), scheduler.load())
            } finally { release.complete(Unit); scheduler.close() }
        }
    }

    @Test fun replacingOnePendingCheckpointReportsCoalescedAndCannotReplaceOtherOwner() = runBlocking {
        withTimeout(10_000) {
            val scheduler = WriterScheduler(); val events = events()
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            try {
                scheduler.submit(Work("hold", events) { entered.complete(Unit); release.await() }); entered.await()
                val registration = register(scheduler)
                val first = Checkpoint("first", events, CheckpointCadence.Continuous)
                val other = Checkpoint("other-owner", events, owner = "two")
                val latest = Checkpoint("latest", events)
                assertNull(scheduler.submit(registration, first))
                assertEquals(SchedulerRefusal.CannotReplace, scheduler.submit(registration, other))
                assertFalse(first.done.isCompleted); assertNull(scheduler.submit(registration, latest))
                assertEquals("coalesced:latest", first.done.await()); assertFalse(latest.done.isCompleted)
                assertEquals(1, scheduler.load().pendingCheckpoints)
                release.complete(Unit); scheduler.close()
                assertEquals(listOf("hold", "latest"), events.toList()); assertEquals("complete", latest.done.await())
                assertFalse(other.done.isCompleted)
            } finally { release.complete(Unit); scheduler.close() }
        }
    }

    @Test fun runningCheckpointIsNeverCoalescedAndItsSlotHasOnlyOnePendingReplacement() = runBlocking {
        withTimeout(10_000) {
            val scheduler = WriterScheduler(); val events = events()
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            try {
                val registration = register(scheduler)
                val active = Checkpoint("active", events) { entered.complete(Unit); release.await() }
                scheduler.submit(registration, active); entered.await()
                val pending = Checkpoint("pending", events); val latest = Checkpoint("latest", events)
                assertNull(scheduler.submit(registration, pending)); assertNull(scheduler.submit(registration, latest))
                assertEquals("coalesced:latest", pending.done.await()); assertFalse(active.done.isCompleted)
                assertEquals(SchedulerRefusal.Busy, scheduler.unregister(registration))
                assertEquals(WriterLoad(0, 1, 1, true, false), scheduler.load())
                release.complete(Unit); scheduler.close()
                assertEquals(listOf("active", "latest"), events.toList())
                assertEquals("complete", active.done.await()); assertEquals("complete", latest.done.await())
            } finally { release.complete(Unit); scheduler.close() }
        }
    }

    @Test fun registrationCannotBeStolenReusedAcrossSchedulersOrUsedAfterRetirement() = runBlocking {
        val scheduler = WriterScheduler(); val other = WriterScheduler(); val events = events()
        try {
            val slot = slot(); val registration = register(scheduler, slot)
            assertEquals(RegistrationResult.Rejected(SchedulerRefusal.Busy), scheduler.register(slot))
            assertEquals(SchedulerRefusal.InvalidRegistration, other.submit(registration, Checkpoint("cross", events)))
            assertNull(scheduler.unregister(registration)); val fresh = register(scheduler, slot)
            assertNotEquals(registration, fresh)
            assertEquals(SchedulerRefusal.InvalidRegistration, scheduler.submit(registration, Checkpoint("old", events)))
            assertEquals(SchedulerRefusal.InvalidRegistration, scheduler.unregister(registration))
            assertNull(scheduler.submit(fresh, Checkpoint("new", events))); scheduler.close()
            assertEquals(listOf("new"), events.toList())
        } finally { scheduler.close(); other.close() }
    }

    @Test fun continuousInputExecutesBeforeProducerStopsInsteadOfWaitingForIdle() = runBlocking {
        withTimeout(10_000) {
            val scheduler = WriterScheduler(); val events = events(); val registration = register(scheduler)
            val firstExecution = CompletableDeferred<Long>(); val start = System.nanoTime()
            val producer = launch {
                repeat(32) { n ->
                    assertNull(scheduler.submit(registration, Checkpoint("n$n", events, CheckpointCadence.Continuous) {
                        firstExecution.complete((System.nanoTime() - start) / 1_000_000)
                    }))
                    delay(50)
                }
            }
            try {
                val age = withTimeout(1300) { firstExecution.await() }
                assertTrue("Stream must still be active when its checkpoint runs", producer.isActive)
                assertTrue("Continuous writes should coalesce", age >= 200)
                println("Continuous checkpoint first execution age=${age}ms; scheduler-only timing")
                producer.join(); scheduler.close()
                assertTrue(events.size in 2..12)
            } finally { producer.cancelAndJoin(); scheduler.close() }
        }
    }

    @Test fun immediateReplacementAdvancesDeadlineAndContinuousReplacementCannotDelayIt() = runBlocking {
        withTimeout(10_000) {
            val scheduler = WriterScheduler(); val events = events()
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            try {
                scheduler.submit(Work("hold", events) { entered.complete(Unit); release.await() }); entered.await()
                val earlier = register(scheduler); val later = register(scheduler)
                scheduler.submit(earlier, Checkpoint("earlier-continuous", events, CheckpointCadence.Continuous))
                scheduler.submit(later, Checkpoint("later-continuous", events, CheckpointCadence.Continuous))
                scheduler.submit(later, Checkpoint("immediate", events))
                scheduler.submit(later, Checkpoint("newer-continuous", events, CheckpointCadence.Continuous))
                release.complete(Unit); scheduler.close()
                assertEquals(listOf("hold", "newer-continuous", "earlier-continuous"), events.toList())
            } finally { release.complete(Unit); scheduler.close() }
        }
    }

    @Test fun executionFailuresCompleteHonestlyAndCannotStarveNavigationOrLaterEdits() = runBlocking {
        withTimeout(10_000) {
            val scheduler = WriterScheduler(); val events = events()
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            try {
                val failed = (1..9).map { n -> Work("f$n", events) {
                    if (n == 1) { entered.complete(Unit); release.await() }; throw IOException("fixture")
                } }
                failed.forEach { scheduler.submit(it) }; entered.await()
                val nav = Checkpoint("nav-failure", events) { throw IOException("fixture") }
                scheduler.submit(register(scheduler), nav)
                val last = Work("last", events); scheduler.submit(last)
                release.complete(Unit); scheduler.close()
                assertEquals((1..8).map { "f$it" } + listOf("nav-failure", "f9", "last"), events.toList())
                assertTrue(failed.all { it.done.await() == "failed" }); assertEquals("failed", nav.done.await())
                assertEquals("complete", last.done.await())
            } finally { release.complete(Unit); scheduler.close() }
        }
    }

    @Test fun closeDrainsBothLanesDespiteCancelledWaitersAndRejectsEveryNewAdmission() = runBlocking {
        withTimeout(10_000) {
            val scheduler = WriterScheduler(); val events = events()
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            try {
                val foreground = Work("foreground", events) { entered.complete(Unit); release.await() }
                scheduler.submit(foreground); entered.await()
                val registration = register(scheduler); val checkpoint = Checkpoint("checkpoint", events, CheckpointCadence.Continuous)
                scheduler.submit(registration, checkpoint)
                val waiter = launch { checkpoint.done.await() }; waiter.cancelAndJoin()
                val closing = async { scheduler.close() }
                while (!scheduler.load().closing) delay(1)
                assertFalse(closing.isCompleted)
                assertEquals(SchedulerRefusal.Closed, scheduler.submit(Work("late", events)))
                assertEquals(SchedulerRefusal.Closed, scheduler.submit(registration, Checkpoint("late-nav", events)))
                assertEquals(RegistrationResult.Rejected(SchedulerRefusal.Closed), scheduler.register(slot()))
                assertEquals(SchedulerRefusal.Closed, scheduler.unregister(registration))
                closing.cancel(); release.complete(Unit); closing.join(); scheduler.close()
                assertEquals("complete", foreground.done.await()); assertEquals("complete", checkpoint.done.await())
                assertEquals(listOf("foreground", "checkpoint"), events.toList())
            } finally { release.complete(Unit); scheduler.close() }
        }
    }
}
