/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Positive and negative regression tests for GA-FA-05 (bounded retry for permanently unavailable format reads)
 * and GA-FA-06 (version-2 publication basis reuse on upgrade from versionCode 6).
 */
class PublicationBasisReuseAndRetryTest {

    @Test fun upgradeFromCodeSixVersionTwoRemainsReusable() {
        assertTrue(PublicationBasis.reuseVersion(PublicationBasis.VERSION))
        assertTrue(PublicationBasis.reuseVersion(PublicationBasis.RETRY_VERSION))
        assertTrue(PublicationBasis.reuseVersion(PublicationBasis.LEGACY_REUSE_VERSION))

        assertEquals(PublicationBasis.VERSION, PublicationBasis.digestVersionForReuse(PublicationBasis.VERSION))
        assertEquals(PublicationBasis.VERSION, PublicationBasis.digestVersionForReuse(PublicationBasis.RETRY_VERSION))
        assertEquals(PublicationBasis.LEGACY_REUSE_VERSION, PublicationBasis.digestVersionForReuse(PublicationBasis.LEGACY_REUSE_VERSION))
    }

    @Test fun unknownOrOlderBasisVersionsAreRefusedForReuse() {
        for (bad in listOf(0L, 1L, -1L, -2L, 4L, -4L)) {
            assertFalse("version $bad must not reuse", PublicationBasis.reuseVersion(bad))
            assertNull("version $bad must have no digest version", PublicationBasis.digestVersionForReuse(bad))
        }
    }

    @Test fun firstIncompleteScanRequestsOneFollowUpRetryThenSettlesForPermanentUnavailable() {
        val digest = "abc123"
        // First scan with unreadable file schedules one automatic retry.
        val first = PublicationBasis.nextBasisVersion(null, null, digest, needsEvidenceRetry = true)
        assertEquals(PublicationBasis.RETRY_VERSION, first)

        // Second scan on the same unchanged digest where the file is still permanently unavailable settles to VERSION
        // so the third unchanged scan restores the fast path instead of disabling it forever (GA-FA-05).
        val second = PublicationBasis.nextBasisVersion(digest, first, digest, needsEvidenceRetry = true)
        assertEquals(PublicationBasis.VERSION, second)

        // If the basis digest changes (e.g. rules or folder choices changed), retry budget resets cleanly.
        val afterChange = PublicationBasis.nextBasisVersion(digest, first, "def456", needsEvidenceRetry = true)
        assertEquals(PublicationBasis.RETRY_VERSION, afterChange)

        // A clean scan with no pending retries always records VERSION.
        assertEquals(PublicationBasis.VERSION, PublicationBasis.nextBasisVersion(digest, first, digest, needsEvidenceRetry = false))
    }
}
