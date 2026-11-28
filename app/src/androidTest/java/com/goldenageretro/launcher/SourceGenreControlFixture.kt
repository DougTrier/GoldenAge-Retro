/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.persistence.SourceGenreControl
import com.goldenageretro.persistence.SourceGenreState
import com.goldenageretro.persistence.SourceGenreWrite
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/*
 * Test-only support for baseline439 (INV-89–96/117/159/166). Every store effect goes through the real accepted
 * SourceGameGenres facade of a disposable ScraperGenreImportFixture store; this file only observes requests, holds a
 * control at an explicit gate, or loses a reply AFTER the real write returned. No HTTP, Android or store replacement.
 */

/** Wraps the real access: records exact requests and replies, and can gate, fail before commit or lose a reply. */
internal class SourceGenreControlProbe(private val real: SourceGenreControlAccess) : SourceGenreControlAccess {
    val requests = CopyOnWriteArrayList<SourceGenreControl>()
    val replies = CopyOnWriteArrayList<SourceGenreWrite>()
    /** How many controls have entered, and how many real control calls have returned. */
    val entered = MutableStateFlow(0)
    val returned = MutableStateFlow(0)
    @Volatile var gate: CompletableDeferred<Unit>? = null
    @Volatile var failNextBeforeCommit = false
    @Volatile var loseNextReply = false
    @Volatile var failReads = false

    /** How many current-state reads have completed or failed. */
    val reads = MutableStateFlow(0)

    /**
     * Root C1 adapter FAULT INJECTION, not a production generation replacement: every state read is returned with a
     * different store generation, so the real writer must refuse the command frozen from it.
     */
    @Volatile var misbindGeneration = false
    /** Root C1: after the next real control returns, every following read fails until cleared. */
    @Volatile var failReadsAfterNextControl = false
    /** Root C1: after the next real control returns, the next read waits at this gate (and sets [readHeld]). */
    @Volatile var holdReadAfterNextControl: CompletableDeferred<Unit>? = null
    @Volatile private var holdNextRead: CompletableDeferred<Unit>? = null
    val readHeld = MutableStateFlow(false)
    /** Root C1: when set, every control waits for one [releases] token, in order. */
    @Volatile var holdEach = false
    val releases = Channel<Unit>(Channel.UNLIMITED)
    private val inFlight = AtomicInteger()
    /** The most controls ever in the store at once. */
    val maxInFlight = AtomicInteger()

    override suspend fun state(): SourceGenreState = try {
        holdNextRead?.let { hold ->
            holdNextRead = null
            readHeld.value = true
            hold.await()
        }
        if (failReads) throw IOException("synthetic read failure")
        val current = real.state()
        if (misbindGeneration) current.copy(generation = MISBOUND_GENERATION) else current
    } finally { reads.value = reads.value + 1 }

    override suspend fun control(request: SourceGenreControl): SourceGenreWrite {
        maxInFlight.accumulateAndGet(inFlight.incrementAndGet()) { a, b -> maxOf(a, b) }
        try {
            requests += request
            entered.value = entered.value + 1
            gate?.await()
            if (holdEach) releases.receive()
            if (failNextBeforeCommit) {
                failNextBeforeCommit = false
                throw IOException("synthetic failure before the store was reached")
            }
            val reply = real.control(request)
            replies += reply
            returned.value = returned.value + 1
            if (failReadsAfterNextControl) {
                failReadsAfterNextControl = false
                failReads = true
            }
            holdReadAfterNextControl?.let { hold ->
                holdReadAfterNextControl = null
                holdNextRead = hold
            }
            if (loseNextReply) {
                loseNextReply = false
                throw IOException("synthetic lost reply after the real commit")
            }
            return reply
        } finally { inFlight.decrementAndGet() }
    }

    companion object {
        /** A fixed generation no store has: only for the labelled misbinding fault injection. */
        val MISBOUND_GENERATION: java.util.UUID = java.util.UUID.fromString("e9e9e9e9-0000-4000-8000-000000000439")
    }
}

/** Runs [block] on Main, the session's owner thread. */
internal suspend fun <T> onSessionMain(block: () -> T): T = withContext(Dispatchers.Main) { block() }

/** Opens a session on Main over [access], owned by [owner]. */
internal suspend fun openSourceSession(owner: CoroutineScope, access: SourceGenreControlAccess,
    clock: () -> Long = { 4_000 }): SourceGenreControlSession =
    onSessionMain { SourceGenreControlSession(owner, access, clock = clock) }

/** The first view matching [predicate], within a bounded wait. */
internal suspend fun SourceGenreControlSession.until(predicate: (SourceGenreControlView) -> Boolean):
    SourceGenreControlView = withTimeout(20_000) { state.first(predicate) }

/**
 * Root C2: the first view that Acknowledges the probe's recorded request [index]. Both the acknowledgment and the
 * recorded request must be present before their IDs are compared, so a Pending view with no recorded request
 * (null == null) can never count as completion.
 */
internal suspend fun SourceGenreControlSession.untilAcknowledged(probe: SourceGenreControlProbe, index: Int):
    SourceGenreControlView = until { view ->
    val acknowledged = view.status as? SourceGenreControlStatus.Acknowledged
    val intended = probe.requests.getOrNull(index)
    acknowledged != null && intended != null && acknowledged.operationId == intended.operationId
}

/** The first settled view: not Loading and not Pending. */
internal suspend fun SourceGenreControlSession.settled(): SourceGenreControlView = until {
    it.status != SourceGenreControlStatus.Loading && it.status !is SourceGenreControlStatus.Pending
}

/** Waits until [count] controls have entered the probe. */
internal suspend fun SourceGenreControlProbe.awaitEntered(count: Int) = withTimeout(20_000) { entered.first { it >= count } }

/** Waits until [count] real control calls have returned. */
internal suspend fun SourceGenreControlProbe.awaitReturned(count: Int) = withTimeout(20_000) { returned.first { it >= count } }
