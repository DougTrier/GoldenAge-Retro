/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import android.os.CancellationSignal
import android.os.OperationCanceledException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ForegroundProviderDeadline : RuntimeException()
internal class ForegroundProviderCloseFailure : RuntimeException()

/** Scoped IO plus one watcher; neither deadline nor cancellation fabricates provider quiescence. */
internal class ForegroundProviderLifetime(private val waitForDeadline: suspend () -> Unit = { delay(30_000) }) {
    private enum class End { Cancelled, Deadline }
    val signal = CancellationSignal()
    private val end = AtomicReference<End?>(null)
    private val finished = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val stream = AtomicReference<InputStream?>(null)
    private val closeFailed = AtomicBoolean(false)

    suspend fun <T> run(operation: suspend ForegroundProviderLifetime.() -> T): T {
        check(started.compareAndSet(false, true)) { "Provider lifetime is one-shot" }
        val result = try { coroutineScope {
            currentCoroutineContext().ensureActive()
            val watchdog = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                try { waitForDeadline(); if (!finished.get()) end(End.Deadline) }
                catch (_: CancellationException) { if (!finished.get()) end(End.Cancelled) }
            }
            try { withContext(Dispatchers.IO) { ensureOpen(); operation() } }
            finally {
                finished.set(true)
                // A provider callback/close may ignore cancellation; retain ownership until both return.
                withContext(NonCancellable + Dispatchers.IO) { watchdog.cancelAndJoin(); closeStream() }
            }
        } } catch (cancelled: OperationCanceledException) {
            currentCoroutineContext().ensureActive()
            if (end.get() == End.Deadline) throw ForegroundProviderDeadline()
            throw cancelled
        }
        currentCoroutineContext().ensureActive()
        if (end.get() == End.Deadline) throw ForegroundProviderDeadline()
        if (end.get() == End.Cancelled) throw CancellationException("Provider operation cancelled")
        if (closeFailed.get()) throw ForegroundProviderCloseFailure()
        return result
    }

    fun ensureOpen() {
        if (end.get() != null) throw OperationCanceledException("Provider operation ended")
        signal.throwIfCanceled()
    }

    /** Accept a late open only to close it. At most one stream is ever owned by this lifetime. */
    fun register(input: InputStream): InputStream {
        val once = object : InputStream() {
            private val closed = AtomicBoolean(false)
            override fun read(): Int = input.read()
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int = input.read(bytes, offset, length)
            override fun close() {
                if (closed.compareAndSet(false, true)) try { input.close() }
                    catch (failure: Exception) { closeFailed.set(true); throw failure }
            }
        }
        if (!stream.compareAndSet(null, once)) {
            once.close()
            error("Provider lifetime already owns a stream")
        }
        if (end.get() != null) once.close()
        return once
    }

    private fun end(reason: End) {
        if (!end.compareAndSet(null, reason)) return
        try { signal.cancel() }
        catch (_: Exception) { /* Cancellation listener failure never permits late evidence. */ }
        finally { closeStream() }
    }
    private fun closeStream() {
        try { stream.get()?.close() }
        catch (_: Exception) { closeFailed.set(true) }
    }
}
