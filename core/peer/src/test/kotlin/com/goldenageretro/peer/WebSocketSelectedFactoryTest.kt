/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.relay.WebSocket
import com.goldenageretro.peer.relay.WebSocketException
import java.io.Closeable
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

/** Failed factory cleanup ownership; deliberately no replacement SSL provider or TLS qualification. */
class WebSocketSelectedFactoryTest {
    @Test fun failedFactoryClosesRawFirstAndRetainsOriginalFailure() {
        val original = IOException("upgrade refused")
        val order = mutableListOf<String>()
        val failure = WebSocket.failedSelectedConnect(original, Closeable { order += "raw" }, Closeable { order += "wrapper" })
        assertEquals(listOf("raw", "wrapper"), order)
        assertSame(original, failure.original)
        assertTrue(failure.rawCleanupKnown)
        assertTrue(failure.wrapperCleanupKnown)
        assertTrue(failure.cleanupKnown)
        assertEquals(0, failure.retainedResourceCount)
    }

    @Test fun failedFactoryAttemptsBothCleanupsAndRetainsBothOwnersAndCauseIdentities() {
        val original = IOException("handshake failed")
        val raw = IOException("raw close failed")
        val wrapper = IOException("wrapper close failed")
        val order = mutableListOf<String>()
        val failure = WebSocket.failedSelectedConnect(original,
            Closeable { order += "raw"; throw raw }, Closeable { order += "wrapper"; throw wrapper })
        assertEquals(listOf("raw", "wrapper"), order)
        assertSame(original, failure.original)
        assertSame(raw, failure.rawCleanupFailure)
        assertSame(wrapper, failure.wrapperCleanupFailure)
        assertFalse(failure.rawCleanupKnown)
        assertFalse(failure.wrapperCleanupKnown)
        assertFalse(failure.cleanupKnown)
        assertEquals(2, failure.retainedResourceCount)
    }

    @Test(timeout = 8_000) fun realLoopbackUpgradeFailureIsKnownAndDoesNotPretendTlsWasTested() {
        val relay = TestRelay(TestRelay.Mode.BUSY)
        try {
            val result = WebSocket.connectSelected(relay.uri, 500, 500)
            assertTrue(result is WebSocket.SelectedConnectResult.Failure)
            val failure = result as WebSocket.SelectedConnectResult.Failure
            assertTrue(failure.cleanupKnown)
            assertTrue(failure.original is WebSocketException)
            assertEquals(503, (failure.original as WebSocketException).httpStatus)
            assertEquals(0, failure.retainedResourceCount)
        } finally { relay.close(); assertTrue(relay.awaitOwnedThreads()) }
    }
}
