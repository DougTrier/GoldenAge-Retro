/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThorDeckTelemetryTest {
    @Test fun visibleDeckResamplesAfterATransferAndImmediatelyOnResume() = runBlocking<Unit> {
        val state = MutableStateFlow(Lifecycle.State.CREATED)
        val ticks = Channel<Unit>()
        val updates = Channel<Long?>(Channel.UNLIMITED)
        val afterTransfer = 2_005_976L * 1024L
        var reads = 0
        val polling = launch {
            observeDeckFreeBytes(state, read = {
                when (++reads) {
                    1 -> afterTransfer + (4L shl 30)
                    2 -> afterTransfer
                    3 -> throw IllegalArgumentException("Storage temporarily unavailable")
                    else -> 128L
                }
            }, waitForNext = { interval ->
                assertEquals(10_000L, interval)
                ticks.receive()
            }) { updates.trySend(it).getOrThrow() }
        }
        try {
            withTimeout(5_000) {
                assertNull(updates.receive())
                assertEquals(0, reads)
                state.value = Lifecycle.State.STARTED
                assertEquals(afterTransfer + (4L shl 30), checkNotNull(updates.receive()))
                ticks.send(Unit)
                assertEquals(afterTransfer, checkNotNull(updates.receive()))
                ticks.send(Unit)
                assertNull(updates.receive())
                state.value = Lifecycle.State.RESUMED
                assertEquals(128L, checkNotNull(updates.receive()))
                state.value = Lifecycle.State.CREATED
                assertNull(updates.receive())
                assertFalse(ticks.trySend(Unit).isSuccess)
                assertEquals(4, reads)
            }
        } finally {
            polling.cancelAndJoin()
        }
    }

    @Test fun leavingTheDeckCancelsAnOutstandingReadWithoutPublishingOldSpace() = runBlocking<Unit> {
        val state = MutableStateFlow(Lifecycle.State.RESUMED)
        val entered = CompletableDeferred<Unit>()
        val updates = Channel<Long?>(Channel.UNLIMITED)
        val polling = launch {
            observeDeckFreeBytes(state, read = {
                entered.complete(Unit)
                awaitCancellation()
            }) { updates.trySend(it).getOrThrow() }
        }
        try {
            withTimeout(5_000) {
                entered.await()
                state.value = Lifecycle.State.CREATED
                assertNull(updates.receive())
                assertTrue(updates.tryReceive().isFailure)
            }
        } finally {
            polling.cancelAndJoin()
        }
    }
}
