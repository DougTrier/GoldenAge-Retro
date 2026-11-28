/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Admission arithmetic only; observed space/counts are not reservations or permission to delete retained data. */
internal object VaultReplacementCapacity {
    const val PREPARATION_BYTES = 4L * 1024 * 1024
    const val CONTROL_WORK_BYTES = 16L * 1024
    const val MIN_AVAILABLE_BYTES = PREPARATION_BYTES + CONTROL_WORK_BYTES
    private const val MAX_JOURNAL_BYTES = 32L * 1024 * 1024
    private const val MAX_CIPHER_BYTES = 24L * 1024 * 1024
    private const val MAX_CONTROL_BYTES = 8192L
    private const val MAX_BUNDLES = 704

    fun permits(snapshot: VaultLayoutSnapshot, inventory: VaultKeyInventory, availableBytes: Long): Boolean =
        snapshot.roots.size <= VaultControlRecord.MAX_PRESERVED &&
            snapshot.journalBytes in 0..(MAX_JOURNAL_BYTES - PREPARATION_BYTES) &&
            snapshot.cipherBytes in 0..MAX_CIPHER_BYTES && snapshot.bundles in 0..MAX_BUNDLES &&
            snapshot.controlBytes in 0..(MAX_CONTROL_BYTES - CONTROL_WORK_RECORD_BYTES) &&
            inventory.records <= VaultKeyInventory.MAX_RECORDS && inventory.canProvisionEpoch &&
            availableBytes >= MIN_AVAILABLE_BYTES

    // One bounded final record for each of intent, selection and completion can coexist with retained controls.
    private const val CONTROL_WORK_RECORD_BYTES = 3L * VaultControlFileObservation.MAX_BYTES
}
