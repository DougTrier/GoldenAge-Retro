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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DescriptorObservationForegroundHandoffTest {
    private val generation = UUID.fromString("00000000-0000-0000-0000-000000000278")
    private val receipt = ScanPublicationReceipt("root", generation, 1, 1)
    private val provenance = RootReconciliationProvenance("root", generation, 1, 1, "plan", 1)
    private val request = DescriptorObservationNominationRequest(receipt, provenance, "playlist")
    private val current = DescriptorObservationNominationResult.Current(ScanObservationRow(generation.toString(), "playlist", null,
        "audio/x-mpegurl", "collection.m3u", 1, null, null))

    @Test fun currentEligibleObservationRelaysExactlyOnce() = runBlocking {
        var nominations = 0; var relays = 0
        val handoff = DescriptorObservationForegroundHandoff(DescriptorObservationNominationSource { nominations++; current }) { event ->
            relays++; assertEquals("playlist", event.descriptorDocumentId); DescriptorReaderForegroundEventResult.Closed
        }
        assertEquals(DescriptorObservationForegroundHandoffResult.Relay(DescriptorReaderForegroundEventResult.Closed), handoff.handoff(request))
        assertEquals(1, nominations); assertEquals(1, relays)
        assertEquals(DescriptorObservationForegroundHandoffResult.Closed, handoff.handoff(request))
    }

    @Test fun nominationAndEligibilityRefusalsSkipRelayAndCloseIsFinite() = runBlocking {
        var relays = 0
        val missing = DescriptorObservationForegroundHandoff(DescriptorObservationNominationSource { DescriptorObservationNominationResult.Missing }) { relays++; DescriptorReaderForegroundEventResult.Closed }
        assertEquals(DescriptorObservationForegroundHandoffResult.Nomination(DescriptorObservationNominationResult.Missing), missing.handoff(request))
        assertEquals(0, relays)
        val unsupportedObservation = current.observation.copy(displayName = "unsupported.bin")
        val unsupported = DescriptorObservationForegroundHandoff(DescriptorObservationNominationSource { DescriptorObservationNominationResult.Current(unsupportedObservation) }) { relays++; DescriptorReaderForegroundEventResult.Closed }
        assertEquals(DescriptorObservationForegroundHandoffResult.Eligibility(DescriptorEligibilityResult.Unsupported), unsupported.handoff(request))
        assertEquals(0, relays)
        unsupported.close()
        assertEquals(DescriptorObservationForegroundHandoffResult.Closed, unsupported.handoff(request))
        assertTrue(relays == 0)
    }
}
