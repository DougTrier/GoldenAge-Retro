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
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorReaderStreamBindingTest {
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000261")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)
    private val provenance = RootReconciliationProvenance("root", generation, 1, 1, "plan", 1)
    private val source = "discs/one.cue\n".toByteArray()

    @Test fun exactFencesAndOneBoundedStreamReadReachOnlyThePureReader() = runBlocking {
        val authority = authority()
        val result = binding().bind(request(), authority)

        assertTrue((result as DescriptorReaderStreamBindingResult.ReaderResult).result is DescriptorRelationshipReadResult.Parsed)
        assertEquals(1, authority.opens)
        assertEquals(2, authority.fenceReads)
        assertEquals(2, authority.metadataReads)
        assertTrue(authority.lastStream!!.closed)
    }

    @Test fun staleDurableOrPreopenMetadataEvidenceRefusesBeforeAStreamOpen() = runBlocking {
        val staleFence = authority().also { it.fence = it.fence!!.copy(provenance = provenance.copy(provenanceRevision = 2)) }
        assertEquals(DescriptorReaderStreamBindingResult.DurableFenceChanged, binding().bind(request(), staleFence))
        assertEquals(0, staleFence.opens)

        val staleMetadata = authority().also { it.metadata = it.metadata!!.copy(lastModifiedMillis = 2) }
        assertEquals(DescriptorReaderStreamBindingResult.DescriptorMetadataChanged, binding().bind(request(), staleMetadata))
        assertEquals(0, staleMetadata.opens)
    }

    @Test fun postreadMetadataChangeFencesParsedBytesAndStillClosesTheOnlyStream() = runBlocking {
        val authority = authority()
        authority.streamFactory = {
            object : CloseTrackingStream(source) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    val result = super.read(buffer, offset, length)
                    authority.metadata = authority.metadata!!.copy(lastModifiedMillis = 2)
                    return result
                }
            }
        }

        assertEquals(DescriptorReaderStreamBindingResult.DescriptorMetadataChanged, binding().bind(request(), authority))
        assertEquals(1, authority.opens)
        assertTrue(authority.lastStream!!.closed)

        val durableChange = authority()
        durableChange.streamFactory = {
            object : CloseTrackingStream(source) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    val result = super.read(buffer, offset, length)
                    durableChange.fence = durableChange.fence!!.copy(provenance = provenance.copy(provenanceRevision = 2))
                    return result
                }
            }
        }
        assertEquals(DescriptorReaderStreamBindingResult.DurableFenceChanged, binding().bind(request(), durableChange))
        assertEquals(1, durableChange.opens)
        assertTrue(durableChange.lastStream!!.closed)
    }

    @Test fun boundedReadDeadlineAndProviderFailuresAreFiniteAndCloseTheOpenedStream() = runBlocking {
        val oversized = authority(ByteArray(1_048_577) { 'x'.code.toByte() })
        oversized.metadata = oversized.metadata!!.copy(sizeBytes = null)
        val unknownSizedRequest = request().let { original ->
            original.copy(readerRequest = original.readerRequest.copy(observations = original.readerRequest.observations.map {
                if (it.documentId == "playlist") it.copy(sizeBytes = null) else it
            }))
        }
        assertEquals(DescriptorReaderStreamBindingResult.ByteLimitReached, binding().bind(unknownSizedRequest, oversized))
        assertTrue(oversized.lastStream!!.closed)

        var clock = 0L
        val timedOut = authority().also { owner ->
            owner.streamFactory = { object : CloseTrackingStream(source) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    clock = 30_000L
                    return super.read(buffer, offset, length)
                }
            } }
        }
        assertEquals(DescriptorReaderStreamBindingResult.DeadlineExceeded, DescriptorReaderStreamBinding { clock }.bind(request(), timedOut))
        assertTrue(timedOut.lastStream!!.closed)

        val failed = authority().also { it.streamFactory = { throw IOException("read grant failed") } }
        assertEquals(DescriptorReaderStreamBindingResult.ProviderUnavailable, binding().bind(request(), failed))
        assertEquals(1, failed.opens)
    }

    @Test fun readerRefusalCancellationAndCloseFailureDoNotCreateADeclaration() = runBlocking {
        val malformed = authority("../escape.cue\n".toByteArray())
        val refusal = binding().bind(request(), malformed) as DescriptorReaderStreamBindingResult.ReaderResult
        assertEquals(DescriptorRelationshipReadResult.ReferenceIneligible, refusal.result)

        val cancelled = authority().also { it.metadataFailure = CancellationException("stopped") }
        assertEquals(DescriptorReaderStreamBindingResult.Cancelled, binding().bind(request(), cancelled))
        assertEquals(0, cancelled.opens)

        val closeFailure = authority().also { owner -> owner.streamFactory = { object : CloseTrackingStream(source) {
            override fun close() { super.close(); throw IOException("close") }
        } } }
        assertEquals(DescriptorReaderStreamBindingResult.ProviderUnavailable, binding().bind(request(), closeFailure))
        assertTrue(closeFailure.lastStream!!.closed)
    }

    private fun binding() = DescriptorReaderStreamBinding { 0L }

    private fun request() = DescriptorReaderStreamBindingRequest(
        DescriptorReadRequest(receipt, "playlist", ByteArray(0), observations()),
        provenance,
    )

    private fun observations() = listOf(
        ScanObservationRow(generation.toString(), "folder", null, "vnd.android.document/directory", "library", null, null, null),
        ScanObservationRow(generation.toString(), "playlist", "folder", "audio/x-mpegurl", "collection.m3u", source.size.toLong(), 1, 0),
        ScanObservationRow(generation.toString(), "discs", "folder", "vnd.android.document/directory", "discs", null, null, null),
        ScanObservationRow(generation.toString(), "disc-one", "discs", null, "one.cue", 20, 1, 0),
    )

    private fun authority(bytes: ByteArray = source) = TestAuthority(
        DescriptorReaderStreamFence(receipt, provenance),
        observations().single { it.documentId == "playlist" },
        bytes,
    )

    private class TestAuthority(
        var fence: DescriptorReaderStreamFence?,
        var metadata: ScanObservationRow?,
        bytes: ByteArray,
    ) : DescriptorReaderStreamAuthority {
        var opens = 0
        var fenceReads = 0
        var metadataReads = 0
        var metadataFailure: Exception? = null
        var streamFactory: () -> InputStream? = { CloseTrackingStream(bytes) }
        var lastStream: CloseTrackingStream? = null

        override suspend fun currentFence(): DescriptorReaderStreamFence? {
            fenceReads++
            return fence
        }

        override suspend fun currentDescriptor(documentId: String): ScanObservationRow? {
            metadataReads++
            metadataFailure?.let { throw it }
            return metadata
        }

        override fun openDescriptor(documentId: String): InputStream? {
            opens++
            return streamFactory().also { lastStream = it as? CloseTrackingStream }
        }
    }

    private open class CloseTrackingStream(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed = false
        override fun close() { closed = true; super.close() }
    }
}
