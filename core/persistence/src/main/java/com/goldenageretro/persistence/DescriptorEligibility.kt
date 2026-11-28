/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.Locale

/** One caller-supplied frozen observation; this pure checker never reads a store or provider. */
internal data class DescriptorEligibilityInput(
    val receipt: ScanPublicationReceipt,
    val provenance: RootReconciliationProvenance?,
    val observation: ScanObservationRow,
)

internal enum class DescriptorEligibilityFormat { Playlist, Cue, Gdi }

/** Finite metadata-only result; eligibility neither produces an event nor proves current state. */
internal sealed interface DescriptorEligibilityResult {
    data class Eligible(val documentId: String, val format: DescriptorEligibilityFormat) : DescriptorEligibilityResult
    data object Unsupported : DescriptorEligibilityResult
    data object Ineligible : DescriptorEligibilityResult
}

/** Reviewed one-observation eligibility fence for the existing pure descriptor reader vocabulary. */
internal object DescriptorEligibility {
    fun check(input: DescriptorEligibilityInput): DescriptorEligibilityResult {
        val receipt = input.receipt
        val provenance = input.provenance
        val observation = input.observation
        if (receipt.rootId.isBlank() || receipt.rootAvailabilityRevision <= 0L || receipt.receiptRevision <= 0L ||
            (provenance != null && (!provenance.isBoundTo(receipt) ||
                provenance.descriptorDocumentId?.let { it != observation.documentId } == true)) || observation.generationId != receipt.generationId.toString() ||
            observation.documentId.isBlank() || observation.mimeType == DIRECTORY_MIME_TYPE ||
            observation.sizeBytes?.let { it < 0L || it > MAX_DESCRIPTOR_BYTES } == true) {
            return DescriptorEligibilityResult.Ineligible
        }
        val name = observation.displayName ?: return DescriptorEligibilityResult.Ineligible
        if (name.isBlank() || name != name.trim() || name.length > MAX_DISPLAY_NAME_CHARS ||
            name.contains('/') || name.contains('\\') || name.contains('\u0000')) {
            return DescriptorEligibilityResult.Ineligible
        }
        val format = grammarForDisplayName(name) ?: return DescriptorEligibilityResult.Unsupported
        return DescriptorEligibilityResult.Eligible(observation.documentId, format)
    }

    /** Shared terminal grammar check; the caller still owns all identity and receipt fences. */
    internal fun grammarForDisplayName(displayName: String): DescriptorEligibilityFormat? {
        if (displayName.startsWith('.')) return null
        return when (displayName.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT)) {
            "m3u", "m3u8" -> DescriptorEligibilityFormat.Playlist
            "cue" -> DescriptorEligibilityFormat.Cue
            "gdi" -> DescriptorEligibilityFormat.Gdi
            else -> null
        }
    }

    private const val DIRECTORY_MIME_TYPE = "vnd.android.document/directory"
    private const val MAX_DESCRIPTOR_BYTES = 1_048_576L
    private const val MAX_DISPLAY_NAME_CHARS = 255
}
