/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The exact durable evidence that a caller must recheck before and after a descriptor read. */
internal data class DescriptorReaderStreamFence(
    val receipt: ScanPublicationReceipt,
    val provenance: RootReconciliationProvenance?,
)

/** One immutable, caller-owned descriptor request. It contains no URI, path, grant or retained stream. */
internal data class DescriptorReaderStreamBindingRequest(
    val readerRequest: DescriptorReadRequest,
    val provenance: RootReconciliationProvenance?,
)

/**
 * Foreground-only adapter authority. The caller provides its persisted-grant implementation; this seam
 * neither constructs a provider locator nor retains the authority after [bind] returns.
 */
internal interface DescriptorReaderStreamAuthority {
    suspend fun currentFence(): DescriptorReaderStreamFence?
    suspend fun currentDescriptor(documentId: String): ScanObservationRow?
    fun openDescriptor(documentId: String): InputStream?
}

/** Every outcome is declaration-free unless [ReaderResult] contains a parsed pure-reader response. */
internal sealed interface DescriptorReaderStreamBindingResult {
    data class ReaderResult(val result: DescriptorRelationshipReadResult) : DescriptorReaderStreamBindingResult
    data class ReferenceRefused(val reason: DescriptorObservationReferenceLookupResult) : DescriptorReaderStreamBindingResult
    data object EvidenceIneligible : DescriptorReaderStreamBindingResult
    data object DurableFenceChanged : DescriptorReaderStreamBindingResult
    data object DescriptorMetadataChanged : DescriptorReaderStreamBindingResult
    data object ProviderUnavailable : DescriptorReaderStreamBindingResult
    data object ResourceCloseFailed : DescriptorReaderStreamBindingResult
    data object ByteLimitReached : DescriptorReaderStreamBindingResult
    data object DeadlineExceeded : DescriptorReaderStreamBindingResult
    data object Cancelled : DescriptorReaderStreamBindingResult
}

/**
 * Binds one exact current descriptor to the existing pure reader through one bounded stream read.
 * It does not write, retry, cache, enumerate or schedule work.
 */
internal class DescriptorReaderStreamBinding(private val elapsedRealtimeMillis: () -> Long) {
    suspend fun bind(
        request: DescriptorReaderStreamBindingRequest,
        authority: DescriptorReaderStreamAuthority,
    ): DescriptorReaderStreamBindingResult = bindForPlanner(request, authority) { bytes ->
        DescriptorReaderForegroundBoundRead(request.readerRequest,
            DescriptorReaderStreamBindingResult.ReaderResult(
                DescriptorRelationshipReader.read(request.readerRequest.copy(bytes = bytes))))
    }.result

    /** The continuation owns no stream; all results remain provisional until the final fences pass. */
    suspend fun bindForPlanner(
        request: DescriptorReaderStreamBindingRequest,
        authority: DescriptorReaderStreamAuthority,
        resolve: suspend (ByteArray) -> DescriptorReaderForegroundBoundRead,
    ): DescriptorReaderForegroundBoundRead = try {
        val expectedDescriptor = request.expectedDescriptor()
            ?: return refused(DescriptorReaderStreamBindingResult.EvidenceIneligible)
        val startedAt = elapsedRealtimeMillis()
        if (deadlineReached(startedAt)) return refused(DescriptorReaderStreamBindingResult.DeadlineExceeded)
        currentCoroutineContext().ensureActive()
        if (!authority.hasExactFence(request)) return refused(DescriptorReaderStreamBindingResult.DurableFenceChanged)
        if (!authority.hasExactMetadata(expectedDescriptor)) return refused(DescriptorReaderStreamBindingResult.DescriptorMetadataChanged)
        if (deadlineReached(startedAt)) return refused(DescriptorReaderStreamBindingResult.DeadlineExceeded)

        val bytes = readExactlyOnce(expectedDescriptor.documentId, authority, startedAt)
        if (bytes !is ReadBytes.Success) return refused(bytes.asResult())
        if (expectedDescriptor.sizeBytes != null && bytes.value.size.toLong() != expectedDescriptor.sizeBytes) {
            return refused(DescriptorReaderStreamBindingResult.ProviderUnavailable)
        }
        currentCoroutineContext().ensureActive()
        if (deadlineReached(startedAt)) return refused(DescriptorReaderStreamBindingResult.DeadlineExceeded)
        val resolved = resolve(bytes.value)
        currentCoroutineContext().ensureActive()
        if (deadlineReached(startedAt)) return refused(DescriptorReaderStreamBindingResult.DeadlineExceeded)
        if (!authority.hasExactFence(request)) return refused(DescriptorReaderStreamBindingResult.DurableFenceChanged)
        if (!authority.hasExactMetadata(expectedDescriptor)) return refused(DescriptorReaderStreamBindingResult.DescriptorMetadataChanged)
        if (deadlineReached(startedAt)) return refused(DescriptorReaderStreamBindingResult.DeadlineExceeded)
        currentCoroutineContext().ensureActive()
        resolved
    } catch (_: CancellationException) {
        refused(DescriptorReaderStreamBindingResult.Cancelled)
    }

    private fun refused(result: DescriptorReaderStreamBindingResult) = DescriptorReaderForegroundBoundRead(null, result)

    private suspend fun DescriptorReaderStreamAuthority.hasExactFence(
        request: DescriptorReaderStreamBindingRequest,
    ): Boolean = try {
        currentFence() == DescriptorReaderStreamFence(request.readerRequest.receipt, request.provenance)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private suspend fun DescriptorReaderStreamAuthority.hasExactMetadata(
        expected: ScanObservationRow,
    ): Boolean = try {
        currentDescriptor(expected.documentId) == expected
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private suspend fun readExactlyOnce(
        documentId: String,
        authority: DescriptorReaderStreamAuthority,
        startedAt: Long,
    ): ReadBytes {
        val stream = try {
            authority.openDescriptor(documentId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return ReadBytes.ProviderUnavailable
        var result: ReadBytes = ReadBytes.ProviderUnavailable
        var closeFailed = false
        try {
            val output = ByteArray(MAX_DESCRIPTOR_BYTES + 1)
            var count = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                if (deadlineReached(startedAt)) {
                    result = ReadBytes.DeadlineExceeded
                    break
                }
                val requested = minOf(READ_CHUNK_BYTES, MAX_DESCRIPTOR_BYTES + 1 - count)
                val read = try {
                    stream.read(output, count, requested)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    result = ReadBytes.ProviderUnavailable
                    break
                }
                if (read < 0) {
                    result = ReadBytes.Success(output.copyOf(count))
                    break
                }
                if (read == 0) {
                    result = ReadBytes.ProviderUnavailable
                    break
                }
                count += read
                if (count > MAX_DESCRIPTOR_BYTES) {
                    result = ReadBytes.ByteLimitReached
                    break
                }
            }
        } catch (_: CancellationException) {
            result = ReadBytes.Cancelled
        } finally {
            try {
                stream.close()
            } catch (_: Exception) {
                closeFailed = true
            }
        }
        return if (closeFailed) ReadBytes.ProviderUnavailable else result
    }

    private fun DescriptorReaderStreamBindingRequest.expectedDescriptor(): ScanObservationRow? {
        val receipt = readerRequest.receipt
        if (receipt.rootId.isBlank() || receipt.rootAvailabilityRevision <= 0L || receipt.receiptRevision <= 0L ||
            (provenance != null && (!provenance.isBoundTo(receipt) ||
                provenance.descriptorDocumentId?.let { it != readerRequest.descriptorDocumentId } == true))) return null
        return readerRequest.observations.singleOrNull { it.documentId == readerRequest.descriptorDocumentId }
            ?.takeIf { it.generationId == receipt.generationId.toString() }
    }

    private fun deadlineReached(startedAt: Long): Boolean = elapsedRealtimeMillis() - startedAt >= DEADLINE_MILLIS

    private sealed interface ReadBytes {
        data class Success(val value: ByteArray) : ReadBytes
        data object ProviderUnavailable : ReadBytes
        data object ByteLimitReached : ReadBytes
        data object DeadlineExceeded : ReadBytes
        data object Cancelled : ReadBytes
    }

    private fun ReadBytes.asResult(): DescriptorReaderStreamBindingResult = when (this) {
        is ReadBytes.Success -> error("A successful read must reach the pure reader")
        ReadBytes.ProviderUnavailable -> DescriptorReaderStreamBindingResult.ProviderUnavailable
        ReadBytes.ByteLimitReached -> DescriptorReaderStreamBindingResult.ByteLimitReached
        ReadBytes.DeadlineExceeded -> DescriptorReaderStreamBindingResult.DeadlineExceeded
        ReadBytes.Cancelled -> DescriptorReaderStreamBindingResult.Cancelled
    }

    private companion object {
        const val MAX_DESCRIPTOR_BYTES = 1_048_576
        const val READ_CHUNK_BYTES = 8_192
        const val DEADLINE_MILLIS = 30_000L
    }
}
