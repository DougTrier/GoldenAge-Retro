/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.ManualSearchHarness.Companion.WAIT_MS
import com.goldenageretro.persistence.ManualCurrency
import com.goldenageretro.persistence.ManualKeepResult
import com.goldenageretro.persistence.ManualKeepTicket
import com.goldenageretro.persistence.ManualPlaces
import com.goldenageretro.persistence.ManualPlacesOpen
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One case's own keepers on scopes it chooses (baselines 210 and 211), for dispatchers [ManualFixtures] does not offer.
 * Every keeper runs under a parent job this case owns, so every actor it starts has an owned lifetime. [terminate]
 * ends them in a fixed order: every gate is completed, every keeper's close is tried (a close that throws or overruns
 * is kept as a failure, and the rest still close), every owned parent is cancelled, then each is joined within a bound
 * and confirmed complete; a cancellation request alone is never taken as termination. [conclude] lets the case's test
 * slots be released only after every owned actor is confirmed terminal; otherwise they are kept and reported.
 */
internal class OwnedKeepers(
    /** Where unhandled worker errors are recorded (baseline 214: [ManualFixtures] passes its own public list). */
    private val unhandled: MutableList<Throwable> = Collections.synchronizedList(mutableListOf()),
) {
    /** What [terminate] found: its failures with their causes, and whether every owned actor is confirmed terminal. */
    class Disposal(val failures: List<String>, val causes: List<Throwable>, val terminal: Boolean) {
        /** The cleanup failure, with every original cause attached; null when nothing failed. */
        fun failure(): AssertionError? = if (failures.isEmpty()) null else {
            AssertionError("cleanup: $failures").also { error -> causes.forEach(error::addSuppressed) }
        }
    }

    private val gates = Collections.synchronizedList(mutableListOf<CompletableDeferred<Unit>>())
    private val keepers = Collections.synchronizedList(mutableListOf<ManualPlaceKeeper>())
    private val parents = Collections.synchronizedList(mutableListOf<Job>())
    private val handler = CoroutineExceptionHandler { _, error -> unhandled += error }

    /** A gate this case owns: completed at disposal at the latest. */
    fun gate(): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { gates += it }

    /** A parent job this case owns: cancelled, then joined and confirmed complete, at disposal. */
    fun parent(): Job = SupervisorJob().also { parents += it }

    /** A scope under [parent] on [dispatcher], whose unhandled errors are recorded, never thrown at the runner. */
    fun scope(parent: Job, dispatcher: CoroutineDispatcher): CoroutineScope =
        CoroutineScope(parent + dispatcher + handler)

    /** A keeper this case owns once constructed, under one of its own parents; a refused construction owns nothing. */
    fun keeper(open: suspend () -> ManualPlacesOpen, scope: CoroutineScope,
        await: suspend (ManualKeepTicket) -> ManualKeepResult = { it.await() }, start: Long = 0,
        observe: suspend (ManualPlaces, ManualKeepTicket) -> ManualCurrency = { session, ticket ->
            session.currency(ticket)
        }): ManualPlaceKeeper {
        val parent = scope.coroutineContext[Job]
        check(synchronized(parents) { parents.any { it === parent } }) { "a keeper must run under an owned parent" }
        return ManualPlaceKeeper(open, scope, await, start, observe).also { keepers += it }
    }

    /** Ends every owned actor (see the class); repeatable, and every step runs whatever an earlier one found. */
    suspend fun terminate(closeDeadline: Long = WAIT_MS, joinDeadline: Long = WAIT_MS): Disposal {
        val failures = mutableListOf<String>()
        val causes = mutableListOf<Throwable>()
        synchronized(gates) { gates.forEach { it.complete(Unit) } }
        for (keeper in synchronized(keepers) { keepers.toList() }) {
            val closed = runCatching { keeper.close(closeDeadline) }
            closed.exceptionOrNull()?.let { causes += it }
            if (closed.getOrNull() != true) failures += "a keeper did not close within $closeDeadline ms ($closed)"
        }
        val owned = synchronized(parents) { parents.toList() }
        owned.forEach { it.cancel() }
        var terminal = true
        for (parent in owned) {
            val joined = withTimeoutOrNull(joinDeadline) { parent.join() } != null
            if (!joined || !parent.isCompleted) {
                terminal = false
                failures += "an owned parent was not confirmed terminal within $joinDeadline ms ($parent)"
            }
        }
        val errors = synchronized(unhandled) { unhandled.toList() }
        if (errors.isNotEmpty()) {
            failures += "unhandled worker errors: $errors"
            causes += errors
        }
        return Disposal(failures, causes, terminal)
    }

    fun dispose(closeDeadline: Long = WAIT_MS, joinDeadline: Long = WAIT_MS): Disposal =
        runBlocking { terminate(closeDeadline, joinDeadline) }

    /**
     * Releases the case's test slots through [slots] only when [disposal] confirmed every owned actor terminal; else
     * keeps them, never draining or releasing beneath a possibly live worker, and reports that. Answers the cleanup
     * failure: the disposal's first, with the slots' or the retention's failure suppressed; null when all is clean.
     */
    fun conclude(disposal: Disposal, slots: () -> Unit): Throwable? {
        val slotFailure = if (disposal.terminal) runCatching(slots).exceptionOrNull() else {
            AssertionError("cleanup: test slots retained, not drained or released: owned actors not confirmed terminal")
        }
        val primary = disposal.failure() ?: slotFailure ?: return null
        if (slotFailure != null && slotFailure !== primary) primary.addSuppressed(slotFailure)
        return primary
    }
}
