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
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorEligibilityTest {
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000266")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)
    private val provenance = RootReconciliationProvenance("root", generation, 1, 1, "plan", 1)

    @Test fun supportedReaderFormatsUseOnlyTheOpaqueDocumentIdentity() {
        assertEquals(DescriptorEligibilityResult.Eligible("one", DescriptorEligibilityFormat.Playlist), check("one", "LIST.M3U"))
        assertEquals(DescriptorEligibilityResult.Eligible("two", DescriptorEligibilityFormat.Playlist), check("two", "list.m3U8"))
        assertEquals(DescriptorEligibilityResult.Eligible("three", DescriptorEligibilityFormat.Cue), check("three", "disc.CUE"))
        assertEquals(DescriptorEligibilityResult.Eligible("four", DescriptorEligibilityFormat.Gdi), check("four", "disc.gdi"))
    }

    @Test fun unknownOrNoncanonicalNamesAreFiniteWithoutLocatorInference() {
        assertEquals(DescriptorEligibilityResult.Unsupported, check("notes", "notes.txt"))
        assertEquals(DescriptorEligibilityResult.Unsupported, check("hidden", ".m3u"))
        assertEquals(DescriptorEligibilityResult.Ineligible, check("path", "folder/game.cue"))
        assertEquals(DescriptorEligibilityResult.Ineligible, check("space", " game.cue"))
    }

    @Test fun fencedDirectoryOversizeAndMalformedEvidenceRefuse() {
        assertEquals(DescriptorEligibilityResult.Ineligible, DescriptorEligibility.check(input(
            observation = observation("playlist", "game.cue").copy(generationId = "other"),
        )))
        assertEquals(DescriptorEligibilityResult.Ineligible, DescriptorEligibility.check(input(
            provenance = provenance.copy(provenanceRevision = 0),
        )))
        assertEquals(DescriptorEligibilityResult.Ineligible, DescriptorEligibility.check(input(
            observation = observation("directory", "game.cue").copy(mimeType = "vnd.android.document/directory"),
        )))
        assertEquals(DescriptorEligibilityResult.Ineligible, DescriptorEligibility.check(input(
            observation = observation("large", "game.cue").copy(sizeBytes = 1_048_577L),
        )))
        assertEquals(DescriptorEligibilityResult.Ineligible, check("blank", ""))
    }

    private fun check(documentId: String, name: String) = DescriptorEligibility.check(input(observation = observation(documentId, name)))

    private fun input(
        provenance: RootReconciliationProvenance = this.provenance,
        observation: ScanObservationRow = observation("playlist", "game.cue"),
    ) = DescriptorEligibilityInput(receipt, provenance, observation)

    private fun observation(documentId: String, name: String) = ScanObservationRow(
        generation.toString(), documentId, null, null, name, 1, 1, 0,
    )
}
