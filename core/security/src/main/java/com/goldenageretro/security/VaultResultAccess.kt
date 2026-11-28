/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Shared fixed journal errors; no raw platform causes escape. */
internal object VaultResultAccess {
    fun <T> cryptoValue(result: VaultCryptoResult<T>, missing: VaultJournalFailure): T = when (result) {
        is VaultCryptoResult.Success -> result.value
        is VaultCryptoResult.Failure -> VaultAdmission.reject(when (result.reason) {
            CryptoFailure.MissingKey, CryptoFailure.ReauthenticationRequired -> missing
            CryptoFailure.TemporarilyUnavailable, CryptoFailure.Busy -> VaultJournalFailure.TemporarilyUnavailable
            CryptoFailure.BudgetExceeded -> VaultJournalFailure.BudgetExceeded
            else -> VaultJournalFailure.RecoveryRequired
        })
    }

    fun <T> fileValue(result: VaultFileResult<T>): T = when (result) {
        is VaultFileResult.Success -> result.value
        is VaultFileResult.Failure -> VaultAdmission.reject(when (result.reason) {
            VaultFileFailure.Busy, VaultFileFailure.TemporarilyUnavailable -> VaultJournalFailure.TemporarilyUnavailable
            VaultFileFailure.OutcomeUnknown -> VaultJournalFailure.OutcomeUnknown
            VaultFileFailure.BudgetExceeded -> VaultJournalFailure.BudgetExceeded
            else -> VaultJournalFailure.RecoveryRequired
        })
    }
}
