/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.MutableState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import java.util.UUID

/**
 * One Library read that publishes only while it still owns the view (baseline 191 C1; INV-03/80/88/89/90/91/92): its
 * result through [publish], a genuine failure through [fail], and its end through [settle], each only while the
 * calling coroutine is still active and [owns] still holds (the read's own session is still the live one). A read
 * superseded while it waited (its effect cancelled because its keys changed, or its session replaced) publishes
 * nothing at all, not even from its catch or its finally; a cancellation is rethrown, never a failure. The live read's
 * own non-page outcomes and errors are published exactly as before. Every write runs on the caller's main thread,
 * where Compose cancels a forgotten effect synchronously, so the test just before each write is race-free.
 */
internal suspend fun <T> ownedRead(owns: () -> Boolean, read: suspend () -> T, publish: (T) -> Unit,
    fail: () -> Unit, settle: () -> Unit) {
    try {
        val result = read()
        if (owned(owns)) publish(result)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        if (owned(owns)) fail()
    } finally {
        if (owned(owns)) settle()
    }
}

private suspend fun owned(owns: () -> Boolean): Boolean = currentCoroutineContext().isActive && owns()

/**
 * A view's first read, restarted (baseline 191 C2): the session [holder] holds is retired, closed and cleared,
 * synchronously, before anything here suspends, so no read still running on it (a page read whose effect outlives this
 * restart) owns the view while the new session opens. Then the new session is [open]ed, held and [read] through
 * [ownedRead]: until it exists only the calling coroutine owns the view (a genuine open failure still fails), and from
 * then on only while it is still the held session.
 */
internal suspend fun <S : Any, T> restartRead(holder: MutableState<S?>, close: (S) -> Unit, open: suspend () -> S,
    read: suspend (S) -> T, publish: (T) -> Unit, fail: () -> Unit, settle: () -> Unit) {
    holder.value?.let(close)
    holder.value = null
    var session: S? = null
    ownedRead({ session == null || holder.value === session }, {
        val opened = open()
        holder.value = opened
        session = opened
        read(opened)
    }, publish, fail, settle)
}

/** The paging collector must wake when a stationary grid acquires a continuation or finishes loading. */
internal fun libraryPagingSignals(lastVisible: () -> Int, continuation: () -> UUID?, loading: () -> Boolean) =
    snapshotFlow { Triple(lastVisible(), continuation(), loading()) }
