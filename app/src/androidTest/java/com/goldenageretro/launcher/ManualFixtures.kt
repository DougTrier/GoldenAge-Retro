/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import com.goldenageretro.launcher.ManualSearchHarness.Companion.WAIT_MS
import com.goldenageretro.persistence.ManualCurrency
import com.goldenageretro.persistence.ManualKeepResult
import com.goldenageretro.persistence.ManualKeepTicket
import com.goldenageretro.persistence.ManualPlaces
import com.goldenageretro.persistence.ManualPlacesOpen
import com.goldenageretro.persistence.ManualRelease
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One case's own gates, keepers and test slots (baselines 178C2 and 214). Every keeper runs under a parent job this
 * case owns ([OwnedKeepers], the one actor authority). Cleanup ([conclude]) completes every gate, tries every keeper's
 * close, cancels every owned parent and confirms each ended within a bound; only then is each owned test slot's session
 * drained and released, each independently. A slot is kept, never released beneath a possibly live worker, while any
 * owned actor's end is unconfirmed. Every failure is kept: the first with the rest suppressed, and in this case's
 * [disposalFailures], which a later clean run never clears. The shared store is never closed or reset, app data is
 * never cleared and capacity is never changed; the Manual's own slot is never released.
 */
internal class ManualFixtures(private val context: Context) {
    /** Errors a keeper's worker did not handle; a crash would otherwise end the whole run. */
    val unhandled: MutableList<Throwable> = Collections.synchronizedList(mutableListOf())

    /** This case's actor owner (internal seam for lifetime tests): its gates, parents and keepers. */
    internal val actors = OwnedKeepers(unhandled)

    private val slots = Collections.synchronizedSet(linkedSetOf<UUID>())
    private val history = Collections.synchronizedList(mutableListOf<Throwable>())

    /** What one cleanup run did: its failure (null when clean), the slots it released and the slots still kept. */
    class Cleanup(val failure: Throwable?, val released: List<UUID>, val retained: List<UUID>)

    /** The test slots this case still owns, not yet released (read-only). */
    internal val ownedSlots: List<UUID> get() = synchronized(slots) { slots.toList() }

    /** Every cleanup failure of this case so far; a later clean run never clears it. */
    val disposalFailures: List<Throwable> get() = synchronized(history) { history.toList() }

    /** A gate this case owns: completed at disposal at the latest. */
    fun gate(): CompletableDeferred<Unit> = actors.gate()

    /** A test slot this case owns: its session is drained and released at disposal. */
    fun slot(workspace: UUID): UUID = workspace.also { slots += it }

    /** A keeper this case owns, on Main.immediate under an owned parent; its unhandled errors land in [unhandled]. */
    fun keeper(open: suspend () -> ManualPlacesOpen,
        await: suspend (ManualKeepTicket) -> ManualKeepResult = { it.await() }, start: Long = 0,
        observe: suspend (ManualPlaces, ManualKeepTicket) -> ManualCurrency = { session, ticket ->
            session.currency(ticket)
        }): ManualPlaceKeeper =
        actors.keeper(open, actors.scope(actors.parent(), Dispatchers.Main.immediate), await, start, observe)

    /**
     * One cleanup run (see the class), with explicit bounds for lifetime tests; [dispose] uses the defaults.
     * Repeatable: a slot released once is never released again, and an earlier failure stays in [disposalFailures].
     */
    fun conclude(closeDeadline: Long = WAIT_MS, joinDeadline: Long = WAIT_MS): Cleanup {
        val released = mutableListOf<UUID>()
        val failure = actors.conclude(actors.dispose(closeDeadline, joinDeadline)) { releaseAll(released) }
        failure?.let { history += it }
        return Cleanup(failure, released.toList(), ownedSlots)
    }

    fun dispose() {
        conclude().failure?.let { throw it }
    }

    /** Drains and releases every owned slot, each independently; throws the first failure with the rest suppressed. */
    private fun releaseAll(released: MutableList<UUID>) {
        val problems = mutableListOf<Throwable>()
        for (workspace in ownedSlots) {
            val problem = runCatching { release(workspace) }.fold({ it?.let(::AssertionError) }, { it })
            if (problem == null) {
                slots -= workspace
                released += workspace
            } else {
                problems += problem
            }
        }
        val first = problems.firstOrNull() ?: return
        problems.drop(1).forEach(first::addSuppressed)
        throw first
    }

    /** Drains then releases [workspace]'s session; answers why it could not, or null once released. */
    private fun release(workspace: UUID): String? = runBlocking {
        val session = (ManualPlaces.open(context, workspace) as? ManualPlacesOpen.Opened)?.places
        when {
            session == null -> "cleanup: test slot $workspace could not be opened to release"
            withTimeoutOrNull(WAIT_MS) { session.drain() } == null ->
                "cleanup: test slot $workspace was not drained within $WAIT_MS ms"
            else -> session.release().takeUnless { it == ManualRelease.Released }
                ?.let { "cleanup: test slot $workspace was not released ($it)" }
        }
    }
}
