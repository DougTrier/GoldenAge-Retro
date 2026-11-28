/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/** The fixed phase labels a diagnostic may record (baseline 199); [emits] phases send a partial line. */
internal enum class DiagnosticPhase(val emits: Boolean = true) {
    ACQUIRE, REGISTER, REGISTER_MILESTONE, CLOCK, SCAN, QUERY, CAPTURE(emits = false), CHANGE, ASSERT, BODY, CLOSE,
    DELETE,
}

/** A failure's fixed category: never its message, path, content or any secret (baseline 199). */
internal enum class CauseKind {
    TIMEOUT, CANCELLATION, ASSERTION, SQL, OTHER;

    companion object {
        fun of(failure: Throwable): CauseKind = when (failure) {
            is TimeoutCancellationException -> TIMEOUT
            is CancellationException -> CANCELLATION
            is AssertionError -> ASSERTION
            is android.database.SQLException -> SQL
            else -> OTHER
        }
    }
}

/** What the release of an observed resource reached, from its completed phases only. */
internal enum class CleanupState { CONFIRMED, UNCONFIRMED, DELETE_FAILED, NOT_ACQUIRED }

/**
 * Bounded, truthful progress for one diagnostic route (baseline 199, B198-1; kotlinx #3875: cooperative cancellation is
 * not a hard timeout, so evidence must leave before a later blockage). Records use fixed labels and nonnegative numeric
 * details only, capped by count and bytes with drops counted; the last started and completed phases are always kept.
 * Partial lines, the body-completed line (never a PASS), the failed-before-cleanup line and the terminal line are
 * distinct. Sink failures are counted, never thrown, so they cannot mask a primary failure or create a success.
 * Instrumentation.sendStatus is a delivery mechanism, not a no-block guarantee.
 */
internal class PhaseObserver(private val route: String, private val sink: (String) -> Unit,
    private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private val started = clock()
    private val records = mutableListOf<String>()
    private val completed = mutableSetOf<DiagnosticPhase>()
    private var bytes = 0
    private var sequence = 0
    private var partials = 0
    private var lastStarted: DiagnosticPhase? = null
    private var lastCompleted: DiagnosticPhase? = null

    var dropped = 0
        private set
    var sinkFailures = 0
        private set
    var emitted = 0
        private set

    init {
        require(route.matches(Regex("[a-z_]{1,32}"))) { "A route is a fixed label" }
    }

    fun begin(phase: DiagnosticPhase, detail: Long? = null) = mark(phase, "begin", detail)

    fun end(phase: DiagnosticPhase, detail: Long? = null) = mark(phase, "end", detail)

    fun completed(phase: DiagnosticPhase): Boolean = synchronized(this) { phase in completed }

    fun records(): List<String> = synchronized(this) { records.toList() }

    /** A successful body: progress, explicitly not a final outcome or PASS. */
    fun bodyCompleted() = send("state=body_completed ${progress()}")

    /** A body failure, emitted in the body's own context before any cleanup is entered. */
    fun failed(cause: Throwable) = send("state=failed_before_cleanup cause=${CauseKind.of(cause).name.lowercase()} " +
        progress())

    /** The final outcome, only after release returned; never sent while cleanup is pending. */
    fun terminal(failure: Throwable?, cleanup: CleanupState) {
        val outcome = if (failure == null) "outcome=returned" else
            "outcome=failed cause=${CauseKind.of(failure).name.lowercase()}"
        send("state=terminal $outcome cleanup=${cleanup.name.lowercase()} ${progress()}")
    }

    private fun mark(phase: DiagnosticPhase, edge: String, detail: Long?) {
        val emit = synchronized(this) {
            val record = "${++sequence}:${phase.name.lowercase()}.$edge" +
                (detail?.let { "=${it.coerceAtLeast(0)}" } ?: "") + "@${clock() - started}"
            if (records.size < MAX_RECORDS && bytes + record.length <= MAX_BYTES) {
                records += record
                bytes += record.length
            } else dropped++
            if (edge == "begin") lastStarted = phase else { lastCompleted = phase; completed += phase }
            phase.emits && partials++ < MAX_PARTIALS
        }
        if (emit) send("state=partial ${progress()}")
    }

    private fun progress(): String = synchronized(this) {
        val cleanup = when {
            DiagnosticPhase.CLOSE in completed && DiagnosticPhase.DELETE in completed -> "released"
            lastStarted == DiagnosticPhase.CLOSE || lastStarted == DiagnosticPhase.DELETE -> "pending"
            else -> "not_started"
        }
        "lastStarted=${lastStarted?.name?.lowercase()} lastCompleted=${lastCompleted?.name?.lowercase()} " +
            "cleanup=$cleanup dropped=$dropped bytes=$bytes records=[${records.joinToString(",")}]"
    }

    private fun send(line: String) {
        val delivered = runCatching { sink("PHASE_199 route=$route $line") }.isSuccess
        synchronized(this) { if (delivered) emitted++ else sinkFailures++ }
    }

    companion object {
        const val MAX_RECORDS = 64
        const val MAX_BYTES = 2048
        const val MAX_PARTIALS = 48
    }
}

/**
 * [withOwnedResource] (198, unchanged) observed by [observer]: acquisition, body, close and delete are marked; a body
 * failure is emitted in the body's context before close is entered; the terminal line follows only after release
 * returns, with the cleanup state its completed phases prove. The same primary throwable and value are returned.
 */
internal suspend fun <R, T> observedOwnedResource(observer: PhaseObserver, acquire: () -> R, close: suspend (R) -> Unit,
    delete: suspend () -> Unit, body: suspend (R) -> T): T {
    var acquired = false
    val outcome = runCatching {
        withOwnedResource({
            observer.begin(DiagnosticPhase.ACQUIRE)
            acquire().also { acquired = true; observer.end(DiagnosticPhase.ACQUIRE) }
        }, { observer.begin(DiagnosticPhase.CLOSE); close(it); observer.end(DiagnosticPhase.CLOSE) },
            { observer.begin(DiagnosticPhase.DELETE); delete(); observer.end(DiagnosticPhase.DELETE) }) { resource ->
            observer.begin(DiagnosticPhase.BODY)
            val result = runCatching { body(resource) }
            val failure = result.exceptionOrNull()
            if (failure == null) {
                observer.end(DiagnosticPhase.BODY)
                observer.bodyCompleted()
            } else observer.failed(failure)
            result.getOrThrow()
        }
    }
    observer.terminal(outcome.exceptionOrNull(), cleanupState(observer, acquired))
    return outcome.getOrThrow()
}

private fun cleanupState(observer: PhaseObserver, acquired: Boolean): CleanupState = when {
    !acquired -> CleanupState.NOT_ACQUIRED
    !observer.completed(DiagnosticPhase.CLOSE) -> CleanupState.UNCONFIRMED
    !observer.completed(DiagnosticPhase.DELETE) -> CleanupState.DELETE_FAILED
    else -> CleanupState.CONFIRMED
}
