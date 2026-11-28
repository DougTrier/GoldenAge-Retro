/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.peer

import com.goldenageretro.peer.relay.RelayWriter
import com.goldenageretro.peer.relay.WebSocket
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

/** Additive emitter accounting; all accepted V3 writer tests remain unchanged. */
class RelayWriterEmitterTest {
    @Test(timeout = 8_000) fun bulkHookRunsBeforeEmissionWithActiveReservationAndOutsideQueueLock() {
        val atHook = CountDownLatch(1)
        val release = CountDownLatch(1)
        val emitted = CopyOnWriteArrayList<WebSocket.OutboundFrame>()
        val holder = AtomicReference<RelayWriter>()
        val writer = RelayWriter.forFrames({ emitted += it }, { release.countDown() }) {
            atHook.countDown()
            assertTrue(release.await(3, TimeUnit.SECONDS))
            assertEquals(1, holder.get().state().bulkFrames)
        }
        holder.set(writer)
        try {
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.bulk("child"))
            assertTrue(atHook.await(1, TimeUnit.SECONDS))
            val observed = AtomicReference<RelayWriter.State>()
            val reader = Thread { observed.set(writer.state()) }.apply { isDaemon = true; start() }
            reader.join(500)
            assertFalse("queue monitor is not held by callback", reader.isAlive)
            assertEquals(1, observed.get().bulkFrames)
            assertEquals(5, observed.get().retainedUtf8Bytes)
            assertEquals(RelayWriter.Offer.BACKPRESSURE, writer.bulk("other"))
            assertTrue(emitted.isEmpty())
            release.countDown()
            waitFor { emitted.size == 1 && writer.state().bulkFrames == 0 }
            assertEquals("child", emitted.single().text)
        } finally { release.countDown(); writer.close(); assertTrue(writer.awaitTermination()) }
    }

    @Test(timeout = 8_000) fun queuedBulkHookWaitsForControlAndIsNeverCalledForControls() {
        val active = CountDownLatch(1)
        val release = CountDownLatch(1)
        val hooks = AtomicInteger()
        val order = CopyOnWriteArrayList<String>()
        val writer = RelayWriter.forFrames({ frame ->
            if (frame.text == "control") { active.countDown(); assertTrue(release.await(3, TimeUnit.SECONDS)) }
            order += frame.text!!
        }, { release.countDown() }, { hooks.incrementAndGet(); order += "hook" })
        try {
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.control("control"))
            assertTrue(active.await(1, TimeUnit.SECONDS))
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.bulk("bulk"))
            assertEquals(0, hooks.get())
            assertEquals(1, writer.state().bulkFrames)
            release.countDown()
            waitFor { order.size == 3 }
            assertEquals(listOf("control", "hook", "bulk"), order.toList())
            assertEquals(1, hooks.get())
        } finally { release.countDown(); writer.close(); assertTrue(writer.awaitTermination()) }
    }

    @Test(timeout = 8_000) fun hookFailureAbortsWithoutEmittingAndRetainsExactCause() {
        val failure = IOException("emitter clock failed")
        val writes = AtomicInteger()
        val aborts = AtomicInteger()
        val writer = RelayWriter.forFrames({ writes.incrementAndGet() }, { aborts.incrementAndGet() }, { throw failure })
        try {
            assertEquals(RelayWriter.Offer.ACCEPTED, writer.bulk("bulk"))
            assertTrue(writer.awaitTermination())
            assertEquals(0, writes.get())
            assertEquals(1, aborts.get())
            assertSame(failure, writer.state().failure!!.cause)
            assertEquals(RelayWriter.FailureKind.WRITE_FAILED, writer.state().failure!!.kind)
            assertEquals(0, writer.state().retainedUtf8Bytes)
            assertEquals(RelayWriter.Offer.CLOSED, writer.bulk("later"))
        } finally { writer.close(); assertTrue(writer.awaitTermination()) }
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (!condition()) { assertTrue("bounded emitter observation", System.nanoTime() < deadline); Thread.sleep(5) }
    }
}
