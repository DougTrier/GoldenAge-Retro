/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * A real owned store's own navigation lane for burst regressions (baseline 204): the store-owned queue and scheduler,
 * the 200 SharedWriter helpers over an unbuilt LargeLibrary (navigation needs no library and no synthetic rows), and
 * finite premises read from the scheduler's own state. Bursts are per-handle chains of explicit After(previous) links.
 * Baseline 205 (B204-2): every owner of the namespace is tracked by [owners]; the current one is [store].
 */
internal class BurstStore(val writer: SharedWriter, val name: String,
    private val owners: OwnerSet<DurableStore>) {
    val store: DurableStore get() = owners.current

    suspend fun queue(): NavigationQueue = store.checkpoints()

    suspend fun scheduler(): WriterScheduler = store.edits().scheduler

    /** [count] handles on distinct slots, alternating surfaces, each in its own workspace. */
    suspend fun handles(queue: NavigationQueue, count: Int): List<NavigationHandle> = (0 until count).map {
        writer.open(queue, writer.slot(if (it % 2 == 0) NavigationSurface.Primary else NavigationSurface.Secondary))
    }

    /** Submits [plan] while a real transaction is held and waits until the worker is running it (the occupier). */
    suspend fun occupy(queue: NavigationQueue, handle: NavigationHandle, plan: NavigationPlan): NavigationTicket {
        val ticket = writer.accepted(queue.submit(handle, plan))
        awaitRunning()
        return ticket
    }

    /** Polls the scheduler's own running flag under a finite bound that is never credited. */
    suspend fun awaitRunning() {
        val scheduler = scheduler()
        withTimeout(PREMISE_MILLIS) { while (!scheduler.load().runningCheckpoint) yield() }
    }

    /** Polls the queue's own closing flag under a finite bound that is never credited. */
    suspend fun awaitClosing(queue: NavigationQueue) {
        withTimeout(PREMISE_MILLIS) { while (!queue.closing) yield() }
    }

    /**
     * A chained burst of [count] Put requests on [handle], each After the previous accepted one, submitted without
     * awaiting any outcome. Returns every admission in submission order; acceptance is asserted by the caller.
     */
    suspend fun chain(queue: NavigationQueue, handle: NavigationHandle, count: Int, label: String):
        List<NavigationAdmission> {
        val admissions = mutableListOf<NavigationAdmission>()
        val accepted = mutableListOf<NavigationTicket>()
        repeat(count) { index ->
            val admission = queue.submit(handle, writer.plan(handle, "$label-$index", accepted.lastOrNull()))
            admissions += admission
            (admission as? NavigationAdmission.Accepted)?.let { accepted += it.ticket }
        }
        return admissions.toList()
    }

    /** The plan of [handle] expecting revision 0 although it already holds a later one: a stale predecessor. */
    fun stale(handle: NavigationHandle, query: String): NavigationPlan =
        writer.plan(handle, query).copy(expected = NavigationRevision.At(0))

    /**
     * Closes the current owner through [owners], then adopts a fresh owner of the same namespace. A failed close stays
     * the caller's failure and no new owner is adopted; cleanup then retains the namespace (baseline 205).
     */
    suspend fun reopen(): DurableStore {
        val old = store
        owners.close(old)
        return owners.adopt(DurableStore.open(InstrumentationRegistry.getInstrumentation().targetContext, name))
    }

    /** Closes [owner] once through [owners], recording it; cleanup never closes it again. */
    suspend fun close(owner: DurableStore) = owners.close(owner)

    /** Whether each owner acquired so far, in acquisition order, has a confirmed close. */
    fun ownersClosed(): List<Boolean> = owners.closed()

    companion object {
        /** A finite premise bound so a mutated deadlock ends; it is never credited. */
        const val PREMISE_MILLIS = 20_000L
    }
}

/** Structured waiters on [tickets], each started undispatched so it has entered await before this returns. */
internal fun CoroutineScope.enteredWaiters(
    tickets: List<NavigationTicket>,
): List<Pair<CompletableDeferred<Unit>, Job>> =
    tickets.map { ticket ->
        val entered = CompletableDeferred<Unit>()
        entered to launch(start = CoroutineStart.UNDISPATCHED) { entered.complete(Unit); ticket.await() }
    }

/** Every admission accepted, by name, as tickets in submission order. */
internal fun acceptedBurst(admissions: List<NavigationAdmission>): List<NavigationTicket> {
    assertTrue("every chained burst request is accepted ($admissions)",
        admissions.all { it is NavigationAdmission.Accepted })
    return admissions.map { (it as NavigationAdmission.Accepted).ticket }
}

/** Each non-last ticket of an accepted chain is already Coalesced by exactly its own successor. */
internal fun assertCoalescedChain(tickets: List<NavigationTicket>) {
    tickets.zipWithNext().forEach { (ticket, next) ->
        assertEquals("each predecessor is coalesced by its own successor",
            NavigationResult.Coalesced(next.operationId), ticket.outcome?.result)
    }
}

/**
 * A real owned store and its burst view (baseline 205, B204-2): [withOwners] tracks the original and every reopened
 * owner, closes each once at cleanup, and deletes the namespace only after every owner's close is confirmed.
 */
internal fun withBurstStore(test: suspend (BurstStore) -> Unit) = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val name = "persistence-test-navigation-burst-${UUID.randomUUID()}.db"
    withOwners({ DurableStore.open(context, name) }, { it.close() }, { deleteTestDatabase(context, name) }) { owners ->
        val writer = SharedWriter(LargeLibrary(LibraryScanFixture(owners.current, name), LargeLibraryShape(SHAPE)))
        withTimeout(TEST_MILLIS) { test(BurstStore(writer, name, owners)) }
    }
}

/** The smallest qualified LargeLibrary shape; constructed only, never built or amplified. */
private const val SHAPE = 1_000

/** A finite whole-test bound so a mutated deadlock ends; it is never credited. */
private const val TEST_MILLIS = 120_000L
