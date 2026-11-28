/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

import java.util.Enumeration

/**
 * Complete conservative resource counts only, never ownership or deletion authority (INV-113).
 * Retains no aliases. A malformed suffix still consumes its known prefix's capacity.
 */
internal class VaultKeyInventory private constructor(val records: Int, val epochs: Int, val examined: Int) {
    val canProvisionRecord: Boolean get() = records < MAX_RECORDS
    val canProvisionEpoch: Boolean get() = epochs < MAX_EPOCHS
    override fun toString(): String = "VaultKeyInventory"

    companion object {
        const val MAX_RECORDS = 352
        const val MAX_EPOCHS = 4
        const val MAX_EXAMINED = 1_024

        /**
         * Bound application enumeration work, including unrelated entries, and reject incomplete counts.
         * Provider exceptions deliberately propagate to the existing KeystoreAccess error boundary.
         * This cannot bound provider-internal allocation/latency before the enumeration is returned.
         */
        fun read(aliases: Enumeration<out String?>): VaultCryptoResult<VaultKeyInventory> {
            var records = 0
            var epochs = 0
            var examined = 0
            while (aliases.hasMoreElements()) {
                if (examined == MAX_EXAMINED) return VaultCryptoResult.Failure(CryptoFailure.BudgetExceeded)
                val alias = aliases.nextElement() ?: return VaultCryptoResult.Failure(CryptoFailure.CorruptOrUnsupported)
                examined++
                when {
                    alias.startsWith(GenerationKey.PREFIX) -> records++
                    alias.startsWith(EpochKey.PREFIX) -> epochs++
                }
            }
            return VaultCryptoResult.Success(VaultKeyInventory(records, epochs, examined))
        }
    }
}
