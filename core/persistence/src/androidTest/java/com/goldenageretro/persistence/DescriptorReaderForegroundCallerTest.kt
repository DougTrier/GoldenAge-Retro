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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorReaderForegroundCallerTest {
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000263")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)
    private val provenance = RootReconciliationProvenance("root", generation, 1, 1, "plan", 1)

    @Test fun oneExactAuthorityReadForwardsOnlyAParsedDeclarationToOnePlanner() = runBlocking {
        val request = request()
        val parsed = parsed(request.readerRequest)
        val binding = Binding(DescriptorReaderForegroundBoundRead(
            resolved(request.readerRequest),
            DescriptorReaderStreamBindingResult.ReaderResult(parsed),
        ))

        val result = DescriptorReaderForegroundCaller(binding).plan(request)

        assertTrue(result is DescriptorReaderForegroundCallerResult.Planned)
        assertEquals(receipt, (result as DescriptorReaderForegroundCallerResult.Planned).plan.receipt)
        assertEquals(listOf("playlist"), result.plan.relationships.map { it.descriptorDocumentId })
        assertEquals(1, binding.calls)
    }

    @Test fun finiteBindingAndReaderRefusalsNeverReachThePlanner() = runBlocking {
        val input = request()
        val unavailable = Binding(DescriptorReaderForegroundBoundRead(null, DescriptorReaderStreamBindingResult.ProviderUnavailable))
        assertEquals(DescriptorReaderForegroundCallerResult.BindingResult(DescriptorReaderStreamBindingResult.ProviderUnavailable),
            DescriptorReaderForegroundCaller(unavailable).plan(input))
        assertEquals(1, unavailable.calls)

        val readerRefusal = DescriptorRelationshipReadResult.ReferenceIneligible
        val refused = Binding(DescriptorReaderForegroundBoundRead(resolved(input.readerRequest),
            DescriptorReaderStreamBindingResult.ReaderResult(readerRefusal)))
        assertEquals(DescriptorReaderForegroundCallerResult.ReaderRefused(readerRefusal),
            DescriptorReaderForegroundCaller(refused).plan(input))
        assertEquals(1, refused.calls)
    }

    @Test fun mismatchedSnapshotAndPlannerRejectionAreTerminalWithoutReplay() = runBlocking {
        val input = request()
        val parsed = parsed(input.readerRequest)
        val staleSnapshot = Binding(DescriptorReaderForegroundBoundRead(
            resolved(input.readerRequest).copy(observations = observations().filter { it.documentId != "playlist" }),
            DescriptorReaderStreamBindingResult.ReaderResult(parsed),
        ))
        assertEquals(DescriptorReaderForegroundCallerResult.EvidenceIneligible,
            DescriptorReaderForegroundCaller(staleSnapshot).plan(input))
        assertEquals(1, staleSnapshot.calls)

        val rejectedDeclaration = parsed.declaration.copy(primaryMemberDocumentId = "missing")
        val rejected = Binding(DescriptorReaderForegroundBoundRead(resolved(input.readerRequest),
            DescriptorReaderStreamBindingResult.ReaderResult(DescriptorRelationshipReadResult.Parsed(rejectedDeclaration))))
        assertEquals(DescriptorReaderForegroundCallerResult.PlannerRejected(DescriptorRelationshipPlanRejection.MissingPrimaryMember),
            DescriptorReaderForegroundCaller(rejected).plan(input))
        assertEquals(1, rejected.calls)
    }

    @Test fun closedOrBusyLifecycleAttemptDoesNotQueueOrReplay() = runBlocking {
        val input = request()
        val parsed = parsed(input.readerRequest)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val binding = Binding(DescriptorReaderForegroundBoundRead(resolved(input.readerRequest),
            DescriptorReaderStreamBindingResult.ReaderResult(parsed))) {
            started.complete(Unit)
            release.await()
        }
        val caller = DescriptorReaderForegroundCaller(binding)
        val first = async { caller.plan(input) }
        started.await()
        assertEquals(DescriptorReaderForegroundCallerResult.Busy, caller.plan(input))
        release.complete(Unit)
        assertTrue(first.await() is DescriptorReaderForegroundCallerResult.Planned)
        assertEquals(1, binding.calls)

        val closed = DescriptorReaderForegroundCaller(Binding(DescriptorReaderForegroundBoundRead(
            resolved(input.readerRequest), DescriptorReaderStreamBindingResult.ReaderResult(parsed))))
        closed.close()
        assertEquals(DescriptorReaderForegroundCallerResult.Closed, closed.plan(input))
    }

    @Test fun closeBetweenAuthorityAndPlannerReturnsCancelledWithoutASecondCall() = runBlocking {
        val input = request()
        val binding = Binding(DescriptorReaderForegroundBoundRead(resolved(input.readerRequest),
            DescriptorReaderStreamBindingResult.ReaderResult(parsed(input.readerRequest))))
        val caller = DescriptorReaderForegroundCaller(binding)
        binding.afterBind = { caller.close() }

        assertEquals(DescriptorReaderForegroundCallerResult.Cancelled, caller.plan(input))
        assertEquals(1, binding.calls)
    }

    private fun request() = DescriptorReaderForegroundCallerRequest(
        DescriptorReaderAndroidAuthorityRequest(receipt, provenance, "playlist"),
        DescriptorReadRequest(receipt, "playlist", ByteArray(0), observations().filter { it.documentId == "playlist" }),
    )

    private fun resolved(request: DescriptorReadRequest) = request.copy(observations = observations())

    private fun parsed(request: DescriptorReadRequest): DescriptorRelationshipReadResult.Parsed =
        DescriptorRelationshipReader.read(resolved(request).copy(bytes = "discs/one.cue\n".toByteArray())) as DescriptorRelationshipReadResult.Parsed

    private fun observations() = listOf(
        ScanObservationRow(generation.toString(), "folder", null, "vnd.android.document/directory", "library", null, null, null),
        ScanObservationRow(generation.toString(), "playlist", "folder", "audio/x-mpegurl", "collection.m3u", 14, 1, 0),
        ScanObservationRow(generation.toString(), "discs", "folder", "vnd.android.document/directory", "discs", null, null, null),
        ScanObservationRow(generation.toString(), "disc-one", "discs", null, "one.cue", 20, 1, 0),
    )

    private class Binding(
        private val response: DescriptorReaderForegroundBoundRead,
        private val beforeReturn: suspend () -> Unit = {},
    ) : DescriptorReaderForegroundBinding {
        var calls = 0
        var afterBind: () -> Unit = {}
        override suspend fun bind(request: DescriptorReaderAndroidAuthorityRequest): DescriptorReaderForegroundBoundRead {
            calls++
            beforeReturn()
            afterBind()
            return response
        }
    }
}
