/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HelpResourceRequestsTest {
    @Test fun stoppedAndResumedRequestCannotDeliverSamePair() = runBlocking {
        var revision = 0
        val pair = Any()
        val entered = CompletableDeferred<Unit>()
        val result = CompletableDeferred<Any>()
        val delivered = mutableListOf<Any>()
        val generation = revision
        val request = launch {
            HelpResourceRequests.read(generation, { revision }, {
                entered.complete(Unit)
                result.await()
            }) { delivered.add(it) }
        }
        entered.await()
        revision++ // Source stopped, invalidating the actual press.
        revision++ // Resumed with the same pair, but this is a different foreground interval.
        result.complete(pair)
        request.join()
        assertTrue(delivered.isEmpty())
    }

    @Test fun freshUnavailableReadStillDeliversItsResult() = runBlocking {
        val generation = 0
        var calls = 0
        var received: Any? = Any()
        HelpResourceRequests.read<Any?>(generation, { generation }, { null }) {
            calls++
            received = it
        }
        assertEquals(1, calls)
        assertNull(received)
    }
}
