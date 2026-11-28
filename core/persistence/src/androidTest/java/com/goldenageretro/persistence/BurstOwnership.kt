/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Every owner a test acquires through one namespace, in acquisition order (baseline 205, B204-2): the original store
 * and each reopened one. Each owner is closed at most once and its outcome recorded; a failed close is never retried,
 * only reported again. [closeAll] throws when any owner's close is unconfirmed, so the 198 ownership helper retains the
 * namespace instead of deleting it beneath an owner that may still be live.
 */
internal class OwnerSet<T>(private val closer: suspend (T) -> Unit) {
    private enum class State { OPEN, CLOSED, FAILED }

    private class Entry<T>(val owner: T) {
        var state = State.OPEN
        var failure: Throwable? = null
    }

    private val entries = mutableListOf<Entry<T>>()

    val current: T get() = entries.last().owner

    /** How many owners were acquired, including closed ones. */
    val size: Int get() = entries.size

    /**
     * Adopts a distinct owner. A duplicate identity, in any state, is refused by name and its existing entry is left
     * unchanged: no state reset, no failure lost, no close (baseline 206, D205-owner-identity).
     */
    fun adopt(owner: T): T {
        entries.firstOrNull { it.owner === owner }?.let { throw DuplicateOwner(it.state.name) }
        entries += Entry(owner)
        return owner
    }

    fun closed(): List<Boolean> = entries.map { it.state == State.CLOSED }

    /** Closes [owner] once; a recorded failure is rethrown, never retried; a closed owner is left alone. */
    suspend fun close(owner: T) {
        val entry = entries.last { it.owner === owner }
        entry.failure?.let { throw it }
        if (entry.state == State.OPEN) attempt(entry)?.let { throw it }
    }

    /** Closes every open owner in acquisition order; throws the first unconfirmed close with the rest suppressed. */
    suspend fun closeAll() {
        val failures = entries.mapNotNull { entry ->
            when (entry.state) {
                State.OPEN -> attempt(entry)
                State.FAILED -> entry.failure
                State.CLOSED -> null
            }
        }
        val first = failures.firstOrNull() ?: return
        failures.drop(1).filter { it !== first }.forEach(first::addSuppressed)
        throw first
    }

    private suspend fun attempt(entry: Entry<T>): Throwable? {
        val failure = runCatching { closer(entry.owner) }.exceptionOrNull()
        entry.state = if (failure == null) State.CLOSED else State.FAILED
        entry.failure = failure
        return failure
    }
}

/** An owner adopted twice (baseline 206): [state] names the existing entry, which the refusal leaves unchanged. */
internal class DuplicateOwner(val state: String) :
    IllegalStateException("owner already adopted in state $state; its entry is retained unchanged")

/**
 * The one sequential reopen step (baseline 206): close [current] through the set (a no-op once closed; a sticky
 * failure is rethrown, never retried), then adopt the owner [acquire] returns. A failed close or acquisition adopts
 * nothing. Sequential and test-owned; no concurrent close is promised.
 */
internal suspend fun <T> OwnerSet<T>.reopenOwner(current: T, acquire: () -> T): T {
    close(current)
    return adopt(acquire())
}

/**
 * The owner-set wiring of the 198 [withOwnedResource] (baseline 205): [acquire] gives the first owner, every owner the
 * body adopts is closed by [closer] at cleanup, and [delete] runs only after all of them are confirmed closed.
 */
internal suspend fun <T, R> withOwners(acquire: () -> T, closer: suspend (T) -> Unit, delete: suspend () -> Unit,
    body: suspend (OwnerSet<T>) -> R): R =
    withOwnedResource({ OwnerSet(closer).also { it.adopt(acquire()) } }, { it.closeAll() }, delete, body)

/**
 * The order of actual events around one scan (baseline 205, B204-1), on one monotonic sequence: the scan body's entry
 * (its first real provider query), the first and last burst submission, and the scan's finish. Null means absent.
 */
internal data class OverlapAccount(val entered: Long?, val firstSubmission: Long?, val lastSubmission: Long?,
    val finished: Long?) {
    val verdict: String get() = when {
        entered == null -> NOT_ENTERED
        firstSubmission == null || lastSubmission == null -> NO_SUBMISSION
        firstSubmission < entered -> SEQUENTIAL
        finished != null && finished < lastSubmission -> COMPLETED
        else -> OVERLAPPED
    }

    val proven: Boolean get() = verdict == OVERLAPPED

    companion object {
        const val NOT_ENTERED = "scan_not_entered"
        const val NO_SUBMISSION = "no_submission"
        const val SEQUENTIAL = "submitted_before_scan_entry"
        const val COMPLETED = "scan_finished_before_submissions"
        const val OVERLAPPED = "overlapped"
    }
}

/** Records the actual events an [OverlapAccount] is built from; safe to call from the scan's provider thread. */
internal class ScanOverlapRecorder {
    private val sequence = AtomicLong()
    private val entered = AtomicLong()
    private val firstSubmission = AtomicLong()
    private val lastSubmission = AtomicLong()
    private val finished = AtomicLong()
    private val entry = CompletableDeferred<Unit>()

    /** True only for the scan body's first actual event; later events are ignored. */
    fun scanEntered(): Boolean = entered.compareAndSet(0, sequence.incrementAndGet()).also {
        if (it) entry.complete(Unit)
    }

    /** Whether the scan body was entered within [millis]; never a pass by itself. */
    suspend fun awaitEntered(millis: Long): Boolean = withTimeoutOrNull(millis) { entry.await() } != null

    /** Runs the burst submissions of [block] between a first and a last recorded submission event. */
    suspend fun <T> submitting(block: suspend () -> T): T {
        firstSubmission.compareAndSet(0, sequence.incrementAndGet())
        val result = block()
        lastSubmission.set(sequence.incrementAndGet())
        return result
    }

    fun scanFinished() {
        finished.compareAndSet(0, sequence.incrementAndGet())
    }

    fun account(): OverlapAccount = OverlapAccount(entered.get().takeIf { it > 0 },
        firstSubmission.get().takeIf { it > 0 }, lastSubmission.get().takeIf { it > 0 },
        finished.get().takeIf { it > 0 })
}
