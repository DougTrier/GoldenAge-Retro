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
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorReaderForegroundEventRelayTest {
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000265")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)
    private val provenance = RootReconciliationProvenance("root", generation, 1, 1, "plan", 1)

    @Test fun oneOpaqueEventSelectsOnceThenCallsOnce() = runBlocking {
        val selections = Selections(DescriptorReaderForegroundSelectionResult.Selected(callerRequest()))
        val caller = Caller(DescriptorReaderForegroundCallerResult.EvidenceIneligible)
        val result = DescriptorReaderForegroundEventRelay(selections, caller).relay(event())

        assertEquals(DescriptorReaderForegroundEventResult.CallerResult(DescriptorReaderForegroundCallerResult.EvidenceIneligible), result)
        assertEquals(1, selections.calls)
        assertEquals(DescriptorReaderAndroidAuthorityRequest(receipt, provenance, "playlist"), selections.lastRequest)
        assertEquals(1, caller.calls)
    }

    @Test fun selectionRefusalAndCancellationSkipTheCaller() = runBlocking {
        val missing = Selections(DescriptorReaderForegroundSelectionResult.Missing)
        assertEquals(DescriptorReaderForegroundEventResult.SelectionResult(DescriptorReaderForegroundSelectionResult.Missing),
            DescriptorReaderForegroundEventRelay(missing, Caller(DescriptorReaderForegroundCallerResult.EvidenceIneligible)).relay(event()))
        assertEquals(1, missing.calls)

        val cancelled = Selections(DescriptorReaderForegroundSelectionResult.Missing).also {
            it.failure = CancellationException("stop")
        }
        val caller = Caller(DescriptorReaderForegroundCallerResult.EvidenceIneligible)
        assertEquals(DescriptorReaderForegroundEventResult.Cancelled,
            DescriptorReaderForegroundEventRelay(cancelled, caller).relay(event()))
        assertEquals(0, caller.calls)
    }

    @Test fun busyConsumedAndClosedEventsNeverQueueOrReplay() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val selections = Selections(DescriptorReaderForegroundSelectionResult.Selected(callerRequest())) {
            started.complete(Unit)
            release.await()
        }
        val caller = Caller(DescriptorReaderForegroundCallerResult.EvidenceIneligible)
        val relay = DescriptorReaderForegroundEventRelay(selections, caller)
        val first = async { relay.relay(event()) }
        started.await()
        assertEquals(DescriptorReaderForegroundEventResult.Busy, relay.relay(event()))
        release.complete(Unit)
        assertTrue(first.await() is DescriptorReaderForegroundEventResult.CallerResult)
        assertEquals(DescriptorReaderForegroundEventResult.Consumed, relay.relay(event()))
        assertEquals(1, selections.calls)
        assertEquals(1, caller.calls)

        val closed = DescriptorReaderForegroundEventRelay(Selections(DescriptorReaderForegroundSelectionResult.Selected(callerRequest())), caller)
        closed.close()
        assertEquals(DescriptorReaderForegroundEventResult.Closed, closed.relay(event()))
    }

    @Test fun closeAfterSelectionCancelsBeforeTheCaller() = runBlocking {
        val selections = Selections(DescriptorReaderForegroundSelectionResult.Selected(callerRequest()))
        val caller = Caller(DescriptorReaderForegroundCallerResult.EvidenceIneligible)
        val relay = DescriptorReaderForegroundEventRelay(selections, caller)
        selections.afterSelect = { relay.close() }

        assertEquals(DescriptorReaderForegroundEventResult.Cancelled, relay.relay(event()))
        assertEquals(1, selections.calls)
        assertEquals(0, caller.calls)
    }

    private fun event() = DescriptorReaderForegroundEvent(receipt, provenance, "playlist")

    private fun callerRequest() = DescriptorReaderForegroundCallerRequest(
        DescriptorReaderAndroidAuthorityRequest(receipt, provenance, "playlist"),
        DescriptorReadRequest(receipt, "playlist", ByteArray(0), listOf(
            ScanObservationRow(generation.toString(), "playlist", null, null, "collection.m3u", 1, 1, 0),
        )),
    )

    private class Selections(
        private val response: DescriptorReaderForegroundSelectionResult,
        private val beforeReturn: suspend () -> Unit = {},
    ) : DescriptorReaderForegroundSelectionSource {
        var calls = 0
        var lastRequest: DescriptorReaderAndroidAuthorityRequest? = null
        var failure: Exception? = null
        var afterSelect: () -> Unit = {}
        override suspend fun select(request: DescriptorReaderAndroidAuthorityRequest): DescriptorReaderForegroundSelectionResult {
            calls++
            lastRequest = request
            failure?.let { throw it }
            beforeReturn()
            afterSelect()
            return response
        }
    }

    private class Caller(private val result: DescriptorReaderForegroundCallerResult) : DescriptorReaderForegroundPlanner {
        var calls = 0
        override suspend fun plan(request: DescriptorReaderForegroundCallerRequest): DescriptorReaderForegroundCallerResult {
            calls++
            return result
        }
    }
}
