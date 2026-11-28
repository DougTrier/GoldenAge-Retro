/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CancellationException

/**
 * One-at-a-time owner around the unchanged [CacheTransferEngine] (baseline 235). The transfer runs synchronously on the
 * caller's thread; nothing here starts a thread, executor or timer.
 *
 * One lock guards admission, the permanent closed state, cancellation intent, each attempt's owned streams and the
 * retained observation (research: CWE-367, a check/use race; CWE-459, incomplete cleanup). Intent is recorded under it
 * BEFORE any stream is closed, and no factory, stream or engine call ever runs under it. Every returned stream is owned
 * exactly once; cancellation closes output before input; a stream returned after cancellation is closed at once and
 * never copied. The transfer's primary throwable keeps its identity with distinct cleanup failures suppressed onto it.
 *
 * Limits: closing on cancel only requests the adapter's close; whether that releases a blocked read is the adapter's
 * property, and a blocked factory or close cannot be bounded here (protocol adapters need finite timeouts). Partial
 * staging is left for the later durable journal and never deleted. No retry, fallback, publication or durable success.
 *
 * [publicationCheckpoint] (internal; 235 C1 root-authorized qualification seam) runs on the transfer thread, outside
 * the lock, only after the unchanged engine returned a verified whole set (its own final cancellation check passed and
 * every owned stream closed) and before this owner's cleanup and retention decision. It is test input, never a success
 * premise; whatever it throws propagates unchanged and the attempt is still retired by the finally fallback.
 */
class CacheTransferOwner internal constructor(
    private val publicationCheckpoint: (CacheTransferVerifiedStaging) -> Unit,
) : AutoCloseable {
    /** An owner with no checkpoint: the ordinary production construction. */
    constructor() : this({})

    private val lock = Any()
    private var closed = false
    private var current: Attempt? = null
    private var retained: CacheTransferVerifiedStaging? = null

    /** The last successful observation, if no later admission, cancel, close or failure cleared it. */
    fun retained(): CacheTransferVerifiedStaging? = synchronized(lock) { retained }

    /**
     * Copies and verifies [manifest] from [streams] with a fresh attempt. Busy and Closed open no stream; a later
     * call is admitted only after this one has unwound. Failures and cancellation are thrown
     * (see [CacheTransferOwnerResult]).
     */
    fun transfer(manifest: CacheTransferManifest, streams: CacheTransferStreams): CacheTransferOwnerResult {
        val attempt = Attempt(streams)
        val refused = admit(attempt)
        if (refused != null) return refused
        var retiredNormally = false
        try {
            val run = captured { CacheTransferEngine.transfer(manifest, attempt, attempt) }
            run.value?.let(publicationCheckpoint) // Deliberately not captured: it unwinds through the finally below.
            val retirement = retire(attempt, run.value, attempt.closeCurrent())
            retiredNormally = true
            return report(run.failure, retirement)
        } finally {
            if (!retiredNormally) abandon(attempt)
        }
    }

    /** Cancels the current attempt, if any, and forgets the retained observation; the owner stays usable. */
    fun cancel() = stop(permanent = false)

    /** Permanently refuses new attempts and cancels the current one; repeated calls change nothing more. */
    override fun close() = stop(permanent = true)

    private fun admit(attempt: Attempt): CacheTransferOwnerResult? = synchronized(lock) {
        when {
            closed -> CacheTransferOwnerResult.Closed
            current != null -> CacheTransferOwnerResult.Busy
            else -> {
                current = attempt
                retained = null
                null
            }
        }
    }

    private fun stop(permanent: Boolean) {
        val attempt = synchronized(lock) {
            if (permanent) closed = true
            retained = null
            current?.also { it.cancelled = true }
        } ?: return
        val undelivered = attempt.closeCurrent().filter { failure ->
            synchronized(lock) { (!attempt.retired).also { if (it) attempt.ledger += failure } }.not()
        }
        if (undelivered.isNotEmpty()) {
            suppressDistinct(undelivered.first(), undelivered.drop(1))
            throw undelivered.first()
        }
    }

    /** Ends [attempt]'s admission and decides publication, all under the lock, whatever the engine did. */
    private fun retire(attempt: Attempt, value: CacheTransferVerifiedStaging?, cleanup: List<Throwable>): Retirement =
        synchronized(lock) {
            attempt.ledger += cleanup
            attempt.retired = true
            val stillCurrent = current === attempt
            if (stillCurrent) current = null
            val clean = value != null && stillCurrent && attempt.ledger.isEmpty() && attempt.settled() &&
                !attempt.cancelled && !closed
            if (clean) retained = value
            Retirement(value.takeIf { clean }, attempt.ledger.toList())
        }

    /**
     * The finally fallback when normal retirement never ran: a throwing publication checkpoint, or (defensive, not
     * reachable without breaking the VM or the stream contract) an unexpected throwable from this owner's own unwind.
     * Lock-only: it retires admission and publishes nothing. It makes no external close because, at the checkpoint,
     * the engine has already closed every owned stream cleanly and no cancel-path failure can be ledgered (recorded
     * intent would have made the engine throw instead of returning); the propagating throwable keeps its identity.
     */
    private fun abandon(attempt: Attempt) {
        synchronized(lock) {
            attempt.retired = true
            if (current === attempt) current = null
        }
    }

    /** The primary with cleanup failures suppressed; else the first cleanup failure; else cancellation or success. */
    private fun report(primary: Throwable?, retirement: Retirement): CacheTransferOwnerResult {
        val failures = retirement.failures
        val thrown = primary ?: failures.firstOrNull()
        if (thrown != null) {
            suppressDistinct(thrown, if (primary != null) failures else failures.drop(1))
            throw thrown
        }
        val staged = retirement.staged ?: throw CancellationException("Cache transfer cancelled before publication")
        return CacheTransferOwnerResult.Staged(staged)
    }

    private class Retirement(val staged: CacheTransferVerifiedStaging?, val failures: List<Throwable>)

    /**
     * One admitted transfer: the engine's stream adapter and cancellation flag. Its mutable fields are guarded by the
     * owner's lock; it keeps only its current source and staging, never a stream history.
     */
    private inner class Attempt(private val streams: CacheTransferStreams) :
        CacheTransferStreams, CacheTransferCancellation {
        var cancelled = false
        var retired = false
        val ledger = ArrayList<Throwable>()
        private var source: OwnedSource? = null
        private var staging: OwnedStaging? = null

        override fun isCancelled(): Boolean = synchronized(lock) { cancelled || closed }

        override fun openSource(manifest: CacheTransferManifest, member: CacheTransferMember): InputStream {
            val opened = streams.openSource(manifest, member)
            val owned = OwnedSource(opened, OwnedClose(lock, opened))
            return own(owned, owned.closer) { source = owned }
        }

        override fun openStaging(manifest: CacheTransferManifest, member: CacheTransferMember): OutputStream {
            val opened = streams.openStaging(manifest, member)
            val owned = OwnedStaging(opened, OwnedClose(lock, opened))
            return own(owned, owned.closer) { staging = owned }
        }

        /** Registers [stream] unless the attempt already stopped; a late stream is closed once and never copied. */
        private fun <T> own(stream: T, closer: OwnedClose, register: () -> Unit): T {
            val late = synchronized(lock) { (cancelled || closed || retired).also { if (!it) register() } }
            if (late) {
                val failure = closer.closeForOwner()
                if (failure != null) synchronized(lock) { ledger += failure }
                throw CancellationException("Cache transfer cancelled before the stream was used")
            }
            return stream
        }

        /** Output before input, each through the owner path; every owner is attempted and failures are returned. */
        fun closeCurrent(): List<Throwable> {
            val (output, input) = synchronized(lock) { staging to source }
            return listOfNotNull(output?.closer?.closeForOwner(), input?.closer?.closeForOwner())
        }

        /** Whether every current owned stream closed cleanly; called under the lock. */
        fun settled(): Boolean = listOfNotNull(staging?.closer, source?.closer).all {
            it.state == OwnedCloseState.Closed
        }
    }
}
