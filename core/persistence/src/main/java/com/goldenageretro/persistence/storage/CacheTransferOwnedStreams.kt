/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence.storage

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

/** One owned stream's close progress; read and written only under its owner's lock. */
internal enum class OwnedCloseState { Open, Closing, Closed, Failed }

/** A block's value or the throwable it raised; the caller must rethrow or report the throwable, never drop it. */
internal class Captured<T>(val value: T?, val failure: Throwable?)

/**
 * The package's single Throwable capture (baseline 235): used only to finish ownership cleanup (closing, retiring,
 * suppressing) before the captured throwable is rethrown or reported with its identity. An Error is never converted.
 */
internal inline fun <T> captured(block: () -> T): Captured<T> = try {
    Captured(block(), null)
} catch (failure: Throwable) {
    Captured(null, failure)
}

/** Adds each of [others] to [target] once, never [target] itself and never one it already carries. */
internal fun suppressDistinct(target: Throwable, others: List<Throwable>) {
    for (other in others) {
        if (other !== target && target.suppressed.none { it === other }) target.addSuppressed(other)
    }
}

/**
 * Exactly-once close of one factory-returned stream. Whichever path starts first closes the underlying stream;
 * any later close is a no-op. State changes happen under [lock]; the underlying close never runs under it.
 */
internal class OwnedClose(private val lock: Any, private val underlying: Closeable) {
    /** Guarded by [lock]. */
    var state = OwnedCloseState.Open
        private set

    /** The engine's close: its own failure is rethrown to the engine, which keeps the 229 primary/suppressed rules. */
    fun closeForEngine() {
        if (!begin()) return
        val failure = closeUnderlying()
        if (failure != null) throw failure
    }

    /** The owner's close (cancel, close, late return, unwind): the failure is returned for the owner to deliver. */
    fun closeForOwner(): Throwable? = if (begin()) closeUnderlying() else null

    private fun begin(): Boolean = synchronized(lock) {
        (state == OwnedCloseState.Open).also { if (it) state = OwnedCloseState.Closing }
    }

    private fun closeUnderlying(): Throwable? {
        val failure = captured { underlying.close() }.failure
        synchronized(lock) { state = if (failure == null) OwnedCloseState.Closed else OwnedCloseState.Failed }
        return failure
    }
}

/** A source handed to the engine; reads delegate, close is exactly-once through [closer]. */
internal class OwnedSource(private val delegate: InputStream, val closer: OwnedClose) : InputStream() {
    override fun read(): Int = delegate.read()

    // JDK parameter names (b, off, len) so no renamed-parameter warning can arise.
    override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)

    override fun close() = closer.closeForEngine()
}

/** A staging output handed to the engine; writes and flushes delegate, close is exactly-once through [closer]. */
internal class OwnedStaging(private val delegate: OutputStream, val closer: OwnedClose) : OutputStream() {
    override fun write(b: Int) = delegate.write(b)

    override fun write(b: ByteArray, off: Int, len: Int) = delegate.write(b, off, len)

    override fun flush() = delegate.flush()

    override fun close() = closer.closeForEngine()
}
