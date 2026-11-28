/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer.relay

import java.io.Closeable
import java.io.IOException
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** One selected connection's bounded output owner. Acceptance and completed writes are not peer delivery receipts. */
class RelayWriter private constructor(
    private val emit: (WebSocket.OutboundFrame) -> Unit,
    private val abortConnection: () -> Unit,
    private val socketOutput: SocketOutput?,
    private val onBulkWriteStart: () -> Unit,
) : Closeable {
    /** Original text-only gated test seam; no public transport abstraction or new dependency. */
    internal constructor(writeText: (String) -> Unit, abortConnection: () -> Unit) : this(
        { frame -> writeText(checkNotNull(frame.text) { "text-only test transport" }) }, abortConnection, null, {},
    )
    private constructor(output: SocketOutput, onBulkWriteStart: () -> Unit) :
        this(output::emit, output::abort, output, onBulkWriteStart)
    constructor(socket: WebSocket) : this(SocketOutput(socket), {})
    constructor(socket: WebSocket, onBulkWriteStart: () -> Unit) : this(SocketOutput(socket), onBulkWriteStart)

    enum class Offer { ACCEPTED, CLOSED, BACKPRESSURE, FRAME_TOO_LARGE, INVALID_UTF8 }
    enum class FailureKind { WRITE_FAILED, WRITE_TIMEOUT, INTERRUPTED, ABORT_FAILED, CONTROL_REJECTED, COMPLETION_TIMEOUT }
    enum class Phase { OPEN, CLOSING, CLOSED }
    enum class Disposal { NOT_REQUESTED, NOT_READY, IN_PROGRESS, COMPLETE, FAILED, NOT_APPLICABLE }
    data class Failure(val kind: FailureKind, val cause: Throwable?)
    data class State(
        val closed: Boolean, val controlFrames: Int, val bulkFrames: Int, val retainedUtf8Bytes: Int,
        val writing: Boolean, val failure: Failure?, val abortFailure: Throwable?, val phase: Phase,
        val rawAbortFinished: Boolean, val rawAbortSucceeded: Boolean,
        val disposal: Disposal, val disposalFailure: Throwable?,
    )

    internal class Completion(val deadline: Long) {
        val ready = CountDownLatch(1)
        @Volatile var problem: Throwable? = null
        @Volatile var written = false
        // Only under the writer lock; all terminal paths wake this bounded waiter once.
        fun finish(written: Boolean, problem: Throwable?) {
            if (ready.count == 0L) return
            this.problem = problem
            this.written = written
            ready.countDown()
        }
    }
    private data class Frame(val wire: WebSocket.OutboundFrame, val bulk: Boolean, val completion: Completion?)
    private class SocketOutput(val socket: WebSocket) {
        private lateinit var token: Any
        fun bind(owner: WebSocket.OwnedOutput) { token = socket.claimOutput(owner) }
        fun emit(frame: WebSocket.OutboundFrame) = socket.emitOwned(token, frame)
        fun abort() = socket.abortOwned(token)
        fun dispose() = socket.disposeOwned(token)
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val control = ArrayDeque<Frame>()
    private val bulk = ArrayDeque<Frame>()
    private var phase = Phase.OPEN
    private var retainedBytes = 0
    private var controlFrames = 0
    private var bulkFrames = 0
    private var active: Frame? = null
    private var activeSince = 0L
    private var closeDeadline: Long? = null
    private var failure: Failure? = null
    private var abortFailure: Throwable? = null
    private var rawAbortFinished = false
    private var rawAbortSucceeded = false
    private var disposal = if (socketOutput == null) Disposal.NOT_APPLICABLE else Disposal.NOT_REQUESTED
    private var disposalFailure: Throwable? = null
    private val id = IDS.incrementAndGet()
    private val writer = Thread({ writeLoop() }, "goldenage-relay-writer-$id").apply { isDaemon = true }
    private val watchdog = Thread({ watchLoop() }, "goldenage-relay-watchdog-$id").apply { isDaemon = true }
    private val owner = object : WebSocket.OwnedOutput {
        override fun sendText(text: String) = sendControlAndAwait(text)
        override fun ping() = this@RelayWriter.ping()
        override fun pong(payload: ByteArray) = this@RelayWriter.pong(payload)
        override fun requestClose(code: Int) { this@RelayWriter.requestClose(code) }
        override fun abort() = this@RelayWriter.close()
    }

    init {
        // Claim fails without touching an existing owner or a socket that already began legacy I/O.
        socketOutput?.bind(owner)
        var watchdogStarted = false
        try {
            watchdog.start()
            watchdogStarted = true
            writer.start()
        } catch (problem: Throwable) {
            fail(FailureKind.WRITE_FAILED, problem)
            // A started watchdog owns abort. If no thread could start, the constructor must retire its own raw owner.
            if (!watchdogStarted) abortTransport()
            throw problem
        }
    }

    fun control(text: String): Offer = textOffer(text, false, null)
    fun bulk(text: String): Offer = textOffer(text, true, null)

    private fun textOffer(text: String, isBulk: Boolean, completion: Completion?): Offer {
        val encoded = encodeText(text)
        val frame = encoded.frame ?: return encoded.offer
        return enqueue(Frame(frame, isBulk, completion))
    }

    /** Immutable strict-encoded required text. One submission only, even across different writers. */
    internal class PreparedRequiredText internal constructor(internal val frame: WebSocket.OutboundFrame) {
        internal val submitted = AtomicBoolean()
    }
    internal class RequiredTextReceipt internal constructor(internal val owner: RelayWriter, internal val completion: Completion) {
        internal val awaited = AtomicBoolean()
    }

    /** Prompt commit seam: already encoded, queue bookkeeping only; callers may hold their admission monitor. */
    internal fun submitRequiredText(prepared: PreparedRequiredText): RequiredTextReceipt {
        require(prepared.submitted.compareAndSet(false, true)) { "prepared selected text already submitted" }
        val completion = Completion(System.nanoTime() + WRITE_TIMEOUT_NANOS)
        val offer = enqueue(Frame(prepared.frame, false, completion))
        if (offer != Offer.ACCEPTED) {
            val problem = IOException("required selected text refused: $offer")
            fail(FailureKind.CONTROL_REJECTED, problem)
            throw problem
        }
        return RequiredTextReceipt(this, completion)
    }

    /** Actual completion only; no refreshed deadline and never while holding pool admission. */
    internal fun awaitRequiredText(receipt: RequiredTextReceipt) {
        require(receipt.owner === this) { "required text receipt belongs to another writer" }
        require(receipt.awaited.compareAndSet(false, true)) { "required text receipt already awaited" }
        rejectWriterWait()
        try { awaitCompletion(receipt.completion) }
        catch (problem: IOException) { fail(FailureKind.CONTROL_REJECTED, problem); throw problem }
    }

    private fun enqueue(frame: Frame): Offer = lock.withLock {
        when {
            phase != Phase.OPEN -> Offer.CLOSED
            retainedBytes + frame.wire.size > MAX_RETAINED_BYTES -> Offer.BACKPRESSURE
            !frame.bulk && controlFrames >= MAX_CONTROL_FRAMES -> Offer.BACKPRESSURE
            frame.bulk && bulkFrames >= MAX_BULK_FRAMES -> Offer.BACKPRESSURE
            else -> {
                addLocked(frame)
                changed.signalAll()
                Offer.ACCEPTED
            }
        }
    }

    private fun addLocked(frame: Frame) {
        if (frame.bulk) { bulk.addLast(frame); bulkFrames++ }
        else { control.addLast(frame); controlFrames++ }
        retainedBytes += frame.wire.size
    }

    internal fun ping() = requiredControl(WebSocket.OutboundFrame.ping())
    internal fun pong(payload: ByteArray) = requiredControl(WebSocket.OutboundFrame.pong(payload))

    private fun requiredControl(frame: WebSocket.OutboundFrame) {
        val result = enqueue(Frame(frame, false, null))
        if (result != Offer.ACCEPTED) {
            val problem = IOException("required WebSocket control refused: $result")
            fail(FailureKind.CONTROL_REJECTED, problem)
            throw problem
        }
    }

    /** Compatibility send: the existing public sendText returns only for actual write success, not local acceptance. */
    private fun sendControlAndAwait(text: String) {
        rejectWriterWait()
        val completion = Completion(System.nanoTime() + WRITE_TIMEOUT_NANOS)
        val offer = textOffer(text, false, completion)
        if (offer != Offer.ACCEPTED) throw IOException("selected text refused: $offer")
        awaitCompletion(completion)
    }

    private fun rejectWriterWait() {
        if (Thread.currentThread() === writer) {
            val problem = IOException("writer cannot await its own output")
            fail(FailureKind.CONTROL_REJECTED, problem)
            throw problem
        }
    }

    private fun awaitCompletion(completion: Completion) {
        try {
            val left = completion.deadline - System.nanoTime()
            if (completion.ready.count != 0L && (left <= 0 || !completion.ready.await(left, TimeUnit.NANOSECONDS))) {
                val problem = IOException("selected write completion timed out")
                fail(FailureKind.COMPLETION_TIMEOUT, problem)
                throw problem
            }
        } catch (problem: InterruptedException) {
            fail(FailureKind.INTERRUPTED, problem)
            Thread.currentThread().interrupt()
            throw IOException("selected write completion interrupted", problem)
        }
        if (!completion.written) {
            val problem = completion.problem
            if (problem is IOException) throw problem
            throw IOException("selected frame was not written", problem)
        }
    }

    /** Terminal graceful intent; exactly one Close next, with no new deadline at dequeue or repeated request. */
    fun requestClose(code: Int = 1000): Offer {
        val close = Frame(WebSocket.OutboundFrame.close(code), false, null)
        return lock.withLock {
            when (phase) {
                Phase.CLOSED -> Offer.CLOSED
                Phase.CLOSING -> Offer.ACCEPTED
                Phase.OPEN -> {
                    phase = Phase.CLOSING
                    closeDeadline = System.nanoTime() + WRITE_TIMEOUT_NANOS
                    dropQueuedLocked(IOException("selected connection closing"))
                    addLocked(close)
                    changed.signalAll()
                    Offer.ACCEPTED
                }
            }
        }
    }

    fun state(): State = lock.withLock {
        State(phase != Phase.OPEN, controlFrames, bulkFrames, retainedBytes, active != null, failure, abortFailure,
            phase, rawAbortFinished, rawAbortSucceeded, disposal, disposalFailure)
    }

    /** Immediate Stop: drops queued data; the existing watchdog owns independent raw abort. */
    override fun close() = lock.withLock { stopLocked(null) }

    /** One shared deadline for both threads; false explicitly leaves retirement unproven. */
    fun awaitTermination(timeoutMillis: Long = MAX_RETIRE_MS): Boolean {
        require(timeoutMillis in 0..MAX_RETIRE_MS)
        val started = System.nanoTime()
        val budget = TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        for (thread in listOf(writer, watchdog)) {
            if (thread === Thread.currentThread()) return false
            while (thread.isAlive) {
                val left = budget - (System.nanoTime() - started)
                if (left <= 0) return false
                thread.join(left / 1_000_000, (left % 1_000_000).toInt())
            }
        }
        return true
    }

    /**
     * External connection-owner cleanup only: never call on UI/Stop or writer/watchdog threads.
     * No frame is emitted. The wrapper callback may block; its caller's bounded join must observe that honestly.
     */
    fun disposeTransport(): Disposal {
        val output = socketOutput ?: return Disposal.NOT_APPLICABLE
        lock.withLock {
            if (phase != Phase.CLOSED || writer.isAlive || watchdog.isAlive || !rawAbortSucceeded)
                return Disposal.NOT_READY
            if (disposal != Disposal.NOT_REQUESTED) return disposal
            disposal = Disposal.IN_PROGRESS
        }
        return try {
            val complete = output.dispose()
            lock.withLock { disposal = if (complete) Disposal.COMPLETE else Disposal.NOT_REQUESTED }
            if (complete) Disposal.COMPLETE else Disposal.NOT_READY
        } catch (problem: Throwable) {
            lock.withLock { disposalFailure = problem; disposal = Disposal.FAILED }
            Disposal.FAILED
        }
    }

    private fun deadlineLocked(): Long? {
        var earliest = closeDeadline
        fun include(value: Long) { if (earliest == null || value - checkNotNull(earliest) < 0) earliest = value }
        active?.let { include(activeSince + WRITE_TIMEOUT_NANOS); it.completion?.let { c -> include(c.deadline) } }
        control.forEach { it.completion?.let { c -> include(c.deadline) } }
        bulk.forEach { it.completion?.let { c -> include(c.deadline) } }
        return earliest
    }

    private fun expireLocked(): Boolean {
        val deadline = deadlineLocked() ?: return false
        if (System.nanoTime() - deadline < 0) return false
        stopLocked(Failure(FailureKind.WRITE_TIMEOUT, null))
        return true
    }

    private fun take(): Frame? = lock.withLock {
        while (phase != Phase.CLOSED && control.isEmpty() && bulk.isEmpty()) changed.await()
        if (phase == Phase.CLOSED || expireLocked()) null
        else (control.pollFirst() ?: bulk.removeFirst()).also {
            active = it; activeSince = System.nanoTime(); changed.signalAll()
        }
    }

    private fun writeLoop() {
        try {
            while (true) {
                val frame = take() ?: return
                var written = false
                try {
                    if (frame.bulk) onBulkWriteStart() // Outside queue lock, active bulk still charged; not a wire receipt.
                    emit(frame.wire)
                    written = true
                }
                catch (problem: Throwable) { fail(FailureKind.WRITE_FAILED, problem) }
                finally {
                    lock.withLock {
                        // Late success cannot hide either the active or total completion/Close deadline.
                        if (phase != Phase.CLOSED) expireLocked()
                        if (phase != Phase.CLOSED && written) frame.completion?.finish(true, null)
                        active = null
                        retainedBytes -= frame.wire.size
                        if (frame.bulk) bulkFrames-- else controlFrames--
                        if (frame.wire.kind == WebSocket.OutboundFrame.Kind.CLOSE && phase != Phase.CLOSED)
                            stopLocked(null)
                        changed.signalAll()
                    }
                }
            }
        } catch (problem: InterruptedException) {
            fail(FailureKind.INTERRUPTED, problem); Thread.currentThread().interrupt()
        } catch (problem: Throwable) { fail(FailureKind.WRITE_FAILED, problem) }
    }

    private fun watchLoop() {
        try {
            lock.withLock {
                while (phase != Phase.CLOSED) {
                    val deadline = deadlineLocked()
                    if (deadline == null) changed.await()
                    else {
                        val left = deadline - System.nanoTime()
                        if (left <= 0) expireLocked() else changed.awaitNanos(left)
                    }
                }
            }
        } catch (problem: InterruptedException) {
            fail(FailureKind.INTERRUPTED, problem); Thread.currentThread().interrupt()
        }
        abortTransport()
    }

    private fun abortTransport() {
        try {
            abortConnection()
            lock.withLock { rawAbortSucceeded = true }
        } catch (problem: Throwable) {
            lock.withLock {
                abortFailure = problem
                if (failure == null) failure = Failure(FailureKind.ABORT_FAILED, problem)
            }
        } finally { lock.withLock { rawAbortFinished = true; changed.signalAll() } }
    }

    private fun fail(kind: FailureKind, problem: Throwable) = lock.withLock { stopLocked(Failure(kind, problem)) }

    private fun dropQueuedLocked(problem: Throwable) {
        control.forEach { it.completion?.finish(false, problem) }
        bulk.forEach { it.completion?.finish(false, problem) }
        control.clear(); bulk.clear()
        controlFrames = if (active?.bulk == false) 1 else 0
        bulkFrames = if (active?.bulk == true) 1 else 0
        retainedBytes = active?.wire?.size ?: 0
    }

    private fun stopLocked(problem: Failure?) {
        if (phase != Phase.CLOSED) {
            phase = Phase.CLOSED
            failure = problem
            val cause = problem?.cause ?: IOException("selected connection closed")
            dropQueuedLocked(cause)
            active?.completion?.finish(false, cause)
        }
        changed.signalAll()
    }

    companion object {
        const val MAX_CONTROL_FRAMES = 8
        const val MAX_BULK_FRAMES = 1
        const val MAX_RETAINED_BYTES = 65_536
        const val MAX_FRAME_BYTES = 16_384
        const val WRITE_TIMEOUT_MS = 2_000L
        const val MAX_RETIRE_MS = 2_000L
        private val WRITE_TIMEOUT_NANOS = TimeUnit.MILLISECONDS.toNanos(WRITE_TIMEOUT_MS)
        private val IDS = AtomicLong()
        private data class EncodedText(val offer: Offer, val frame: WebSocket.OutboundFrame? = null)
        private fun encodeText(text: String): EncodedText {
            if (text.length > MAX_FRAME_BYTES) return EncodedText(Offer.FRAME_TOO_LARGE)
            val encoded = try {
                Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text))
            } catch (_: CharacterCodingException) { return EncodedText(Offer.INVALID_UTF8) }
            if (encoded.remaining() > MAX_FRAME_BYTES) return EncodedText(Offer.FRAME_TOO_LARGE)
            val bytes = ByteArray(encoded.remaining()).also { encoded.get(it) }
            return EncodedText(Offer.ACCEPTED, WebSocket.OutboundFrame.text(text, bytes))
        }

        internal fun prepareRequiredText(text: String): PreparedRequiredText {
            val encoded = encodeText(text)
            require(encoded.offer == Offer.ACCEPTED) { "invalid required selected text: ${encoded.offer}" }
            return PreparedRequiredText(checkNotNull(encoded.frame))
        }
        /** Typed gated transport seam for frame-policy regressions, without opening a socket. */
        internal fun forFrames(emit: (WebSocket.OutboundFrame) -> Unit, abort: () -> Unit) = RelayWriter(emit, abort, null, {})
        internal fun forFrames(emit: (WebSocket.OutboundFrame) -> Unit, abort: () -> Unit, onBulkWriteStart: () -> Unit) =
            RelayWriter(emit, abort, null, onBulkWriteStart)
    }
}
