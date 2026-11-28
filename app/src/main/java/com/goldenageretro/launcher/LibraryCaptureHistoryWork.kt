/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.goldenageretro.persistence.LibraryBulkCapture
import com.goldenageretro.persistence.LibraryCaptureHistoryAuthority
import com.goldenageretro.persistence.LibraryCaptureRetireCommand
import com.goldenageretro.persistence.LibraryCaptureRetireResult
import com.goldenageretro.persistence.LibraryCapturedSnapshot
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The process-local owner of explicit capture-history retirement requests (baseline 276). Main thread only. It runs one
 * operation at a time — one explicit Forget, or one explicit read-only resolution — and never grants execution, never
 * refreshes, retries or resumes by itself, and never builds a snapshot: a Retired outcome is a fact about the exact
 * request's capture. Each exact command is retained as uncertain before it is submitted and stays so until a definite
 * outcome; Unknown, an unexpected exception, cancellation and input loss keep it for an explicit read-only [resolve].
 * The panel maps the typed [result] to its own strings; nothing here uses resources.
 */
internal object LibraryCaptureHistoryWork {
    /** One exact retirement command, unchanged while uncertain. [captureId] is the capture it asks to forget. */
    private class Request(val command: LibraryCaptureRetireCommand) {
        val id: UUID get() = command.operationId
        val captureId: UUID get() = command.expected.operationId
        /** Set just before the backend call, so a request provably never sent is not left uncertain. */
        var submitted = false
    }

    /** The one operation in flight: its input owner, actual coroutine and the request it submitted last. */
    private class Operation(val inputOwner: Any) {
        lateinit var handle: Job
        var current: Request? = null
        /** Whether its work actually began (its input was still live when the coroutine started). */
        var began = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var operation by mutableStateOf<Operation?>(null)
    private var uncertain by mutableStateOf<Map<UUID, Request>>(emptyMap())
    /** True while a Forget or a resolution is in flight; nothing else is admitted meanwhile. */
    val busy: Boolean get() = operation != null
    /** True while any exact request remains uncertain; only an explicit read-only [resolve] settles it. */
    val pending: Boolean get() = uncertain.isNotEmpty()
    /** The outcome of the request most recently submitted by an explicit action, or a local Busy refusal. */
    var result by mutableStateOf<LibraryCaptureRetireResult?>(null)
        private set
    /** The capture [result] concerns: always the exact request's own capture, never one taken from a result. */
    var resultCaptureId by mutableStateOf<UUID?>(null)
        private set
    /** The request whose outcome [result] reports; an older request's late outcome never overwrites a newer one. */
    private var resultOwner: UUID? = null

    /**
     * An explicit Forget of exactly [expected] under the history read's [authority] (its current receipt epoch; the
     * capture's original epoch is never changed). Refused while [live] does not hold. While another operation is in
     * flight it publishes Busy for [expected] without taking result ownership. While the same capture still has an
     * uncertain request, or three requests are uncertain, it is refused without a result, since only an explicit
     * [resolve] may settle them. Otherwise the exact command is retained as uncertain before anything is submitted.
     */
    fun retire(captures: LibraryBulkCapture, expected: LibraryCapturedSnapshot, authority: LibraryCaptureHistoryAuthority,
        inputOwner: Any, live: () -> Boolean): Boolean {
        if (!live()) return false
        if (operation != null) {
            resultCaptureId = expected.operationId
            result = LibraryCaptureRetireResult.Busy
            return false
        }
        if (uncertain.size >= MAX_UNCERTAIN || uncertain.values.any { it.captureId == expected.operationId }) return false
        var operationId = UUID.randomUUID()
        while (operationId == expected.operationId) operationId = UUID.randomUUID()
        val request = Request(LibraryCaptureRetireCommand(operationId, expected, authority))
        uncertain = uncertain + (request.id to request)
        return launch(inputOwner, live, initial = request) { op ->
            submit(op, request) { captures.retire(request.command) }
        }
    }

    /**
     * Re-reads every retained uncertain request exactly and read-only through the backend's resolution; it never
     * retires, recreates, retries or refreshes anything. NotRecorded is reported as it is, never as a rollback, and
     * Unknown keeps the request. Refused while another operation is in flight, nothing is pending or [live] fails.
     */
    fun resolve(captures: LibraryBulkCapture, inputOwner: Any, live: () -> Boolean): Boolean {
        if (!live() || operation != null || uncertain.isEmpty()) return false
        val requests = uncertain.values.toList()
        return launch(inputOwner, live) { op ->
            for (request in requests) {
                if (!live()) break
                if (!uncertain.containsKey(request.id)) continue
                submit(op, request) { captures.resolveRetire(request.command) }
            }
        }
    }

    /**
     * Input loss: cancels the in-flight operation only when it belongs to exactly [inputOwner]. A request already
     * submitted stays uncertain for an explicit read-only [resolve]; nothing is claimed rolled back or retried.
     */
    fun abandon(inputOwner: Any) {
        val op = operation ?: return
        if (op.inputOwner === inputOwner) op.handle.cancel()
    }

    /**
     * Starts the single operation. It stays [busy] until its coroutine has actually finished (also after cancellation,
     * once the backend call has returned), and only its own completion clears it. [initial] is a Forget's retained
     * request, so it is released again if the operation ends before sending it.
     */
    private fun launch(inputOwner: Any, live: () -> Boolean, initial: Request? = null,
        work: suspend (Operation) -> Unit): Boolean {
        val op = Operation(inputOwner)
        op.handle = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (live()) {
                    op.began = true
                    work(op)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // An unexpected failure is not a refusal: the exact request stays uncertain and is reported Unknown.
                op.current?.let { request ->
                    if (request.submitted) {
                        uncertain = uncertain + (request.id to request)
                        if (resultOwner == request.id) {
                            resultCaptureId = request.captureId
                            result = LibraryCaptureRetireResult.Unknown(request.id)
                        }
                    }
                }
            } finally {
                // A Forget whose command was provably never sent is not uncertain; every sent one is kept until settled.
                op.current?.let { request -> if (!request.submitted) uncertain = uncertain - request.id }
                if (operation === op) operation = null
            }
        }
        op.current = initial
        operation = op
        op.handle.start()
        // On the main thread the body runs at once up to its first suspension, so [began] is already known here.
        return op.began
    }

    /**
     * Submits [request] as [op]'s current exact command and the newest result owner, then records its outcome: a
     * definite outcome settles it; Unknown or an exception keeps it uncertain; cancellation propagates and keeps it.
     */
    private suspend fun submit(op: Operation, request: Request, call: suspend () -> LibraryCaptureRetireResult) {
        op.current = request
        resultOwner = request.id
        resultCaptureId = request.captureId
        result = null
        request.submitted = true
        val outcome = try {
            call()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            LibraryCaptureRetireResult.Unknown(request.id)
        }
        uncertain = if (outcome is LibraryCaptureRetireResult.Unknown) uncertain + (request.id to request)
            else uncertain - request.id
        if (resultOwner == request.id) {
            resultCaptureId = request.captureId
            result = outcome
        }
    }

    /** Bound: exact requests retained as uncertain at once. */
    private const val MAX_UNCERTAIN = 3
}
