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
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The verified durable preference from the most recent current read; no secret, network or fetch authority. */
internal data class SourceGenrePreference(val enabled: Boolean, val authorized: Boolean, val canEnable: Boolean,
    val everConfigured: Boolean)

/** Where the session stands; only [Acknowledged] reports a durable control reply. */
internal sealed interface SourceGenreControlStatus {
    /** The first current read has not finished. */
    data object Loading : SourceGenreControlStatus
    /** Current preference read; nothing pending. */
    data object Idle : SourceGenreControlStatus
    /** One exact control is admitted to the store and has not answered. */
    data class Pending(val operationId: UUID) : SourceGenreControlStatus
    /** The store's post-commit (or exact retained) acknowledgment of this operation, at [revision]. */
    data class Acknowledged(val operationId: UUID, val revision: Long) : SourceGenreControlStatus
    /** The store applied nothing for this operation, for [reason]; the preference shown was read again. */
    data class Refused(val operationId: UUID, val reason: SourceGenreWrite.Reason) : SourceGenreControlStatus
    /** The reply was lost or the store failed: the exact command may or may not be applied; only [retry] resends it. */
    data class Uncertain(val operationId: UUID) : SourceGenreControlStatus
    /** The current preference could not be read; never shown as off or unchanged. */
    data object StorageUnavailable : SourceGenreControlStatus
    /** The owner closed this session; late callbacks change nothing. */
    data object Closed : SourceGenreControlStatus
}

/**
 * What the owner shows: [current] is the last verified read (null when unknown), [desired] the latest explicit user
 * intent not yet acknowledged (null when none), and [status] the session's phase. Desired is never shown as current.
 */
internal data class SourceGenreControlView(val current: SourceGenrePreference?, val desired: Boolean?,
    val status: SourceGenreControlStatus)

/**
 * The explicit ScreenScraper genre-source preference (baseline 439; INV-47/89–96/117/159/166). Opening reads the
 * current state and never writes a preference. Only [request], an explicit current user intent, builds a control,
 * frozen from a fresh current read with one new operation ID and time. At most one store operation runs; at most the
 * latest successor intent waits, replacing any earlier one. A refusal or a provider revocation is read again and shown,
 * never re-enabled automatically. An uncertain outcome keeps its exact command: [retry] resends the same bytes, and
 * only a later current read establishes the preference; a new intent re-reads first and abandons the uncertain
 * command instead of rebasing it. [close] never cancels admitted store work, and nothing late updates a closed session.
 *
 * Every public call and every state update runs on the caller-owned [scope] (Main in the app); store work runs on [io].
 * Cancellation of the owner's scope propagates; it never becomes an acknowledgment or an empty success.
 */
internal class SourceGenreControlSession(
    private val scope: CoroutineScope,
    private val access: SourceGenreControlAccess,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val shown = MutableStateFlow(SourceGenreControlView(null, null, SourceGenreControlStatus.Loading))
    val state: StateFlow<SourceGenreControlView> = shown.asStateFlow()

    private var closed = false
    private var running: Job? = null
    private var successor: Boolean? = null
    private var uncertain: SourceGenreControl? = null

    /** One unit of admitted work; the drain runs exactly one at a time (Root C1). */
    private sealed interface Work {
        data object Load : Work
        data class Submit(val enabled: Boolean) : Work
        class Retry(val command: SourceGenreControl) : Work
    }

    init {
        running = scope.launch { drain(Work.Load) }
    }

    /** The user's explicit intent; false when the session is closed. Never inferred from a read. */
    fun request(enabled: Boolean): Boolean {
        if (closed) return false
        show(desired = enabled)
        if (running?.isActive == true) {
            successor = enabled
            return true
        }
        running = scope.launch { drain(Work.Submit(enabled)) }
        return true
    }

    /** Resends exactly the uncertain command, byte for byte; false when there is none or work is running. */
    fun retry(): Boolean {
        val command = uncertain
        if (closed || command == null || running?.isActive == true) return false
        running = scope.launch { drain(Work.Retry(command)) }
        return true
    }

    /** Reads the current preference again while nothing runs; it never writes and keeps an uncertain command. */
    fun refresh(): Boolean {
        if (closed || running?.isActive == true) return false
        running = scope.launch { drain(Work.Load) }
        return true
    }

    /**
     * The single iterative drain (Root C1): [first], then while the session is open, at most the one latest successor
     * intent taken at that moment, as a new explicit submission. No queue, recursion or automatic retry: a refusal or
     * an uncertain outcome is followed only by an intent the user actually made.
     */
    private suspend fun drain(first: Work) {
        var work: Work? = first
        while (work != null && !closed) {
            when (work) {
                Work.Load -> load()
                is Work.Submit -> submit(work.enabled)
                is Work.Retry -> send(work.command)
            }
            work = successor?.let { Work.Submit(it) }
            successor = null
        }
    }

    /** Stops observation. Admitted store work completes on its own; its late reply changes nothing here. */
    fun close() {
        if (closed) return
        closed = true
        successor = null
        shown.value = SourceGenreControlView(shown.value.current, null, SourceGenreControlStatus.Closed)
    }

    private suspend fun load() {
        val read = read()
        if (closed) return
        val keep = uncertain
        when {
            read == null -> show(current = null, status = SourceGenreControlStatus.StorageUnavailable)
            keep != null -> show(current = preference(read),
                status = SourceGenreControlStatus.Uncertain(keep.operationId))
            else -> show(current = preference(read), status = SourceGenreControlStatus.Idle)
        }
    }

    /**
     * A new explicit intent: a fresh current read, then one new command. Any uncertain command is abandoned, not
     * rebased.
     */
    private suspend fun submit(enabled: Boolean) {
        uncertain = null
        val current = read()
        if (closed) return
        if (current == null) {
            show(current = null, status = SourceGenreControlStatus.StorageUnavailable)
            return
        }
        show(current = preference(current))
        send(SourceGenreControl(current.generation, current.receiptEpoch, UUID.randomUUID(), current.sourceEpoch,
            current.providerRevision, enabled, clock()))
    }

    /**
     * Exactly [command], once; the outcome is shown after a fresh read, and never as Durable unless it was. If that
     * post-control read is cancelled, the known reply is still settled (with the current preference unknown) before
     * the cancellation propagates, so no Pending command is left observable.
     */
    private suspend fun send(command: SourceGenreControl) {
        if (closed) return
        show(status = SourceGenreControlStatus.Pending(command.operationId))
        val outcome = try {
            withContext(io) { access.control(command) }
        } catch (cancelled: CancellationException) {
            uncertain = command
            if (!closed) show(status = SourceGenreControlStatus.Uncertain(command.operationId))
            throw cancelled
        } catch (_: Exception) {
            uncertain = command
            if (!currentCoroutineContext().isActive) {
                // A cancellation arriving with the failure: still never Pending, then it propagates.
                settle(command, null, null)
                currentCoroutineContext().ensureActive()
            }
            null
        }
        val after = try {
            read()
        } catch (cancelled: CancellationException) {
            settle(command, outcome, null)
            throw cancelled
        }
        settle(command, outcome, after)
    }

    /**
     * Shows [outcome] of [command] with the preference [after] it (null: unknown, never inferred). Only a Durable
     * reply is Acknowledged; an unknown reply keeps the exact command for [retry]. A closed session is unchanged.
     */
    private fun settle(command: SourceGenreControl, outcome: SourceGenreWrite?, after: SourceGenreState?) {
        if (closed) return
        val current = after?.let(::preference)
        when (outcome) {
            null -> show(current = current, status = SourceGenreControlStatus.Uncertain(command.operationId))
            is SourceGenreWrite.Durable -> {
                uncertain = null
                val desired = shown.value.desired.takeUnless { it == command.enabled && successor == null }
                show(current = current, desired = desired,
                    status = SourceGenreControlStatus.Acknowledged(command.operationId, outcome.revision))
            }
            is SourceGenreWrite.Refused -> {
                uncertain = null
                show(current = current, status = SourceGenreControlStatus.Refused(command.operationId, outcome.reason))
            }
        }
    }

    /** The current state, or null when storage failed; cancellation propagates. */
    private suspend fun read(): SourceGenreState? = try {
        withContext(io) { access.state() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }

    private fun preference(state: SourceGenreState) =
        SourceGenrePreference(state.enabled, state.authorized, state.canEnable, state.everConfigured)

    /** Updates on the owner's scope only; a closed session never changes again. */
    private fun show(current: SourceGenrePreference? = shown.value.current, desired: Boolean? = shown.value.desired,
        status: SourceGenreControlStatus = shown.value.status) {
        if (!closed) shown.value = SourceGenreControlView(current, desired, status)
    }
}
