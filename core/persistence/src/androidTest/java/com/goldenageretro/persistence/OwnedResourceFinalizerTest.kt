/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Resource and finalizer edges of the unchanged 198 [withOwnedResource] (baseline 199). Research: the NonCancellable
 * API documentation (a finalizer that waits on a dispatcher or a child can mask the primary unless it runs in the
 * protected outer context) and kotlinx.coroutines#1191; generic guidance, not this app's exposure. Every hold uses a
 * finite gate released in the test's own finally, with its evidence asserted before release.
 */
@RunWith(AndroidJUnit4::class)
class OwnedResourceFinalizerTest {
    private class Named(message: String) : RuntimeException(message)
    private class Resource

    private val events: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** E01: an acquisition that throws is rethrown as the same instance, and nothing is closed or deleted. */
    @Test fun e01AThrowingAcquisitionOwnsNothingAndIsRethrown() = runBlocking {
        val failure = Named("acquire")
        val thrown = runCatching {
            withOwnedResource<Resource, Unit>({ throw failure }, { events += "close" }, { events += "delete" }) {
                events += "body"
            }
        }.exceptionOrNull()
        assertSame("the acquisition's own failure is rethrown", failure, thrown)
        assertEquals("nothing owned is closed or deleted", emptyList<String>(), events.toList())
    }

    /** E02: cancellation while a gated delete runs after the confirmed close still completes that delete once. */
    @Test fun e02CancellationDuringAGatedDeleteAfterAConfirmedCloseCompletesIt() = runBlocking {
        val deleting = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val job = launch {
            withOwnedResource({ events += "acquire"; Resource() }, { events += "close" }, {
                events += "delete"
                deleting.complete(Unit)
                gate.await()
                events += "deleted"
            }) { events += "body" }
        }
        try {
            deleting.await()
            assertEquals("the close was confirmed before the delete was entered",
                listOf("acquire", "body", "close", "delete"), events.toList())
            job.cancel()
        } finally { gate.complete(Unit) }
        job.join()
        assertTrue("the job ends cancelled", job.isCancelled)
        assertEquals("the gated delete completed once despite the cancellation",
            listOf("acquire", "body", "close", "delete", "deleted"), events.toList())
    }

    /** E03: a delete failing under cancellation keeps the body's own cancellation primary, the failure suppressed. */
    @Test fun e03AFailingDeleteUnderCancellationKeepsTheCancellationPrimary() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val failure = Named("delete")
        var seen: CancellationException? = null
        var caught: CancellationException? = null
        val job = launch {
            try {
                withOwnedResource(::Resource, { events += "close" }, { events += "delete"; throw failure }) {
                    entered.complete(Unit)
                    try {
                        awaitCancellation()
                    } catch (cancelled: CancellationException) {
                        seen = cancelled
                        throw cancelled
                    }
                }
            } catch (cancelled: CancellationException) { caught = cancelled; throw cancelled }
        }
        entered.await()
        job.cancelAndJoin()
        assertSame("the body's own cancellation stays primary", seen, caught)
        assertEquals("exactly the delete failure is suppressed", listOf<Throwable>(failure),
            caught?.suppressed.orEmpty().toList())
        assertEquals("closed, then the delete attempted once", listOf("close", "delete"), events.toList())
    }

    /**
     * E04: a cancelled body's close that switches dispatcher and waits on a child it launched completes under the
     * protected outer context; the body's own cancellation stays primary with nothing suppressed.
     */
    @Test fun e04ANestedDispatcherAndChildFinalizerKeepsThePrimary() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val closing = CompletableDeferred<Unit>()
        val childStarted = CompletableDeferred<Unit>()
        val ioGate = CompletableDeferred<Unit>()
        val childGate = CompletableDeferred<Unit>()
        var seen: CancellationException? = null
        var caught: CancellationException? = null
        val close: suspend (Resource) -> Unit = {
            withContext(Dispatchers.IO) {
                closing.complete(Unit)
                coroutineScope {
                    launch { childStarted.complete(Unit); childGate.await(); events += "child" }
                    ioGate.await()
                }
                events += "close"
            }
        }
        val job = launch {
            try {
                withOwnedResource(::Resource, close, { events += "delete" }) {
                    entered.complete(Unit)
                    try {
                        awaitCancellation()
                    } catch (cancelled: CancellationException) {
                        seen = cancelled
                        throw cancelled
                    }
                }
            } catch (cancelled: CancellationException) { caught = cancelled; throw cancelled }
        }
        try {
            entered.await()
            job.cancel()
            closing.await()
            childStarted.await()
            assertEquals("the nested close and its child are still running", emptyList<String>(), events.toList())
        } finally {
            ioGate.complete(Unit)
            childGate.complete(Unit)
        }
        job.join()
        assertSame("the body's own cancellation stays primary", seen, caught)
        assertEquals("nothing is suppressed", 0, caught?.suppressed.orEmpty().size)
        assertEquals("the child, the close and then the delete completed", listOf("child", "close", "delete"),
            events.toList())
    }
}
