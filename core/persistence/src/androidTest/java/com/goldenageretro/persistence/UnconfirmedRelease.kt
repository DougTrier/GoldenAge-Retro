/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * A resource whose release was not confirmed (baseline 198): its namespace is retained, never deleted beneath an
 * operation that may still be live. Reported as a suppressed failure, never as success.
 */
internal class UnconfirmedRelease(message: String) : IllegalStateException(message)

/**
 * Owns one test resource from acquisition to release (baseline 198, B-197-1; kotlinx.coroutines withTimeout docs and
 * #1191: a resource returned across a suspension point can be lost to cancellation).
 *
 * - A coroutine already cancelled acquires nothing. [acquire] does not suspend, so a resource it returns is always
 *   owned here; if it throws, it owns its own partial state and nothing is closed or deleted.
 * - [body] runs in the caller's context, cancellable; its whole outcome, cancellation included, is kept.
 * - [close] then [delete] run once each, NonCancellable (the cleanup only). [delete] runs only after a confirmed
 *   [close]; otherwise an [UnconfirmedRelease] names the retained namespace.
 * - A body failure is rethrown as the same instance with cleanup failures suppressed in order, never itself. After a
 *   successful body, the first cleanup failure is thrown with the rest suppressed.
 */
internal suspend fun <R, T> withOwnedResource(acquire: () -> R, close: suspend (R) -> Unit, delete: suspend () -> Unit,
    body: suspend (R) -> T): T {
    currentCoroutineContext().ensureActive()
    val resource = acquire()
    val outcome = runCatching { body(resource) }
    val cleanup = withContext(NonCancellable) { release(resource, close, delete) }
    val primary = outcome.exceptionOrNull() ?: cleanup.firstOrNull()
    if (primary != null) {
        for (failure in cleanup) if (failure !== primary) primary.addSuppressed(failure)
        throw primary
    }
    return outcome.getOrThrow()
}

/** Close once, then delete once only after a confirmed close; every failure is returned in order, none thrown. */
private suspend fun <R> release(resource: R, close: suspend (R) -> Unit, delete: suspend () -> Unit): List<Throwable> {
    val closed = runCatching { close(resource) }.exceptionOrNull()
    return if (closed != null) {
        listOf(closed, UnconfirmedRelease("Release unconfirmed; the namespace is retained, never deleted beneath it"))
    } else {
        listOfNotNull(runCatching { delete() }.exceptionOrNull())
    }
}
