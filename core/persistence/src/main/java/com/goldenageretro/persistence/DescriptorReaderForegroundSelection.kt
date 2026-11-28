/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

/** A read-only exact descriptor nomination; it deliberately contains no grant, URI, path, or UI state. */
internal sealed interface DescriptorReaderForegroundSelectionResult {
    data class Selected(val request: DescriptorReaderForegroundCallerRequest) : DescriptorReaderForegroundSelectionResult
    data object Missing : DescriptorReaderForegroundSelectionResult
    data object Changed : DescriptorReaderForegroundSelectionResult
    data object Ineligible : DescriptorReaderForegroundSelectionResult
}

/** Narrow fakeable boundary for one completed read-only foreground selection. */
internal fun interface DescriptorReaderForegroundSelectionSource {
    suspend fun select(request: DescriptorReaderAndroidAuthorityRequest): DescriptorReaderForegroundSelectionResult
}

/**
 * Store-owned read-only source for one explicit foreground descriptor nomination. It neither
 * discovers descriptors nor invokes the provider/caller; it only transforms the exact composite
 * snapshot that already owns receipt, provenance, root, frontier, checkpoint, and observation fences.
 */
internal class StoreDescriptorReaderForegroundSelections private constructor(
    private val snapshots: DescriptorReaderAndroidAuthoritySnapshots,
) : DescriptorReaderForegroundSelectionSource {
    companion object {
        private const val MAX_OBSERVATIONS = 1

        suspend fun forStore(store: DurableStore): StoreDescriptorReaderForegroundSelections =
            StoreDescriptorReaderForegroundSelections(
                StoreDescriptorReaderAndroidAuthoritySnapshots(store, store.snapshot().generation),
            )

        internal fun forSnapshots(snapshots: DescriptorReaderAndroidAuthoritySnapshots): StoreDescriptorReaderForegroundSelections =
            StoreDescriptorReaderForegroundSelections(snapshots)
    }

    override suspend fun select(request: DescriptorReaderAndroidAuthorityRequest): DescriptorReaderForegroundSelectionResult = when (
        val result = snapshots.current(request)
    ) {
        is DescriptorReaderAndroidAuthoritySnapshotResult.Current -> {
            val readerRequest = result.snapshot.readerRequest
            if (readerRequest.receipt != request.receipt || readerRequest.descriptorDocumentId != request.descriptorDocumentId ||
                readerRequest.bytes.isNotEmpty() || readerRequest.observations.size != MAX_OBSERVATIONS ||
                readerRequest.observations.singleOrNull { it.documentId == request.descriptorDocumentId }
                    ?.generationId != request.receipt.generationId.toString()) {
                DescriptorReaderForegroundSelectionResult.Ineligible
            } else {
                DescriptorReaderForegroundSelectionResult.Selected(
                    DescriptorReaderForegroundCallerRequest(request, readerRequest),
                )
            }
        }
        DescriptorReaderAndroidAuthoritySnapshotResult.Missing -> DescriptorReaderForegroundSelectionResult.Missing
        DescriptorReaderAndroidAuthoritySnapshotResult.Changed -> DescriptorReaderForegroundSelectionResult.Changed
        DescriptorReaderAndroidAuthoritySnapshotResult.Ineligible -> DescriptorReaderForegroundSelectionResult.Ineligible
    }

}
