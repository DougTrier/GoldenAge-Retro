/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.util.Collections
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/** Exact resource arithmetic; synthetic counts/space are not actual ENOSPC or provider qualification. */
class VaultReplacementCapacityTest {
    @Test fun preparationAndControlSpaceRequireExactAdditionalHeadroom() {
        val minimum = VaultReplacementCapacity.MIN_AVAILABLE_BYTES
        assertEquals(4L * 1024 * 1024 + 16 * 1024, minimum)
        for (available in listOf(Long.MIN_VALUE, -1, 0, minimum - 1)) assertFalse(permits(available = available))
        for (available in listOf(minimum, minimum + 1, Long.MAX_VALUE)) assertTrue(permits(available = available))
    }

    @Test fun journalCipherBundleAndControlBoundsNeverOverflow() {
        val journal = 28L * 1024 * 1024
        val cipher = 24L * 1024 * 1024
        val control = 8192L - 3 * 512
        assertTrue(permits(journal = journal, cipher = cipher, control = control, bundles = 704))
        for (bad in listOf(-1L, journal + 1, Long.MAX_VALUE)) assertFalse(permits(journal = bad))
        for (bad in listOf(-1L, cipher + 1, Long.MAX_VALUE)) assertFalse(permits(cipher = bad))
        for (bad in listOf(-1L, control + 1, Long.MAX_VALUE)) assertFalse(permits(control = bad))
        for (bad in listOf(-1, 705, Int.MAX_VALUE)) assertFalse(permits(bundles = bad))
    }

    @Test fun atMostThreeSourcesLeaveExactlyOneCandidateSlot() {
        for (count in 0..3) assertTrue(permits(roots = count))
        for (count in 4..5) assertFalse(permits(roots = count))
    }

    @Test fun emptyCandidateNeedsOneMacButNoNewAesKey() {
        for (epochs in 0..3) for (records in listOf(0, 351, 352)) {
            assertTrue(permits(epochs = epochs, records = records))
        }
        assertFalse(permits(epochs = 4))
        assertFalse(permits(epochs = 5))
        assertFalse(permits(records = 353))
        assertFalse(permits(records = 352, epochs = 4))
    }

    private fun permits(journal: Long = 0, cipher: Long = 0, control: Long = 0, bundles: Int = 0,
        roots: Int = 0, records: Int = 0, epochs: Int = 0,
        available: Long = VaultReplacementCapacity.MIN_AVAILABLE_BYTES): Boolean {
        val names = List(records) { GenerationKey.PREFIX + "fixture-$it" } +
            List(epochs) { EpochKey.PREFIX + "fixture-$it" }
        val inventory = (VaultKeyInventory.read(Collections.enumeration(names)) as VaultCryptoResult.Success).value
        val sources = List(roots) { VaultRootObservation(VaultRootIdentity(UUID(0, it + 10L), null),
            1, it + 10L, VaultControlDigest(ByteArray(32))) }
        val snapshot = VaultLayoutSnapshot(VaultDirectoryIdentity(1, 1), VaultDirectoryIdentity(1, 2),
            VaultDirectoryIdentity(1, 3), sources, emptyMap(), journal, cipher, bundles, control)
        return VaultReplacementCapacity.permits(snapshot, inventory, available)
    }
}
