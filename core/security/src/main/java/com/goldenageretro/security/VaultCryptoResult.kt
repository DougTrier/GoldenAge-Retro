/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Fixed safe observations, never provider exception messages or evidence of durability. */
internal enum class CryptoFailure {
    MissingKey, ReauthenticationRequired, CorruptOrUnsupported,
    TemporarilyUnavailable, AliasAlreadyExists, InvalidInput, Busy, BudgetExceeded,
}

/**
 * Internal primitive result. Success owns its output; a decrypted buffer must be cleared
 * by its scoped owner. String conversion never renders values, aliases or secret bytes.
 */
internal sealed interface VaultCryptoResult<out T> {
    class Success<T>(val value: T) : VaultCryptoResult<T> {
        override fun toString(): String = "CryptoSuccess"
    }
    class Failure(val reason: CryptoFailure) : VaultCryptoResult<Nothing> {
        override fun toString(): String = "CryptoFailure(${reason.name})"
    }
}

/** Actual platform observation; API30 cannot distinguish hardware implementation types. */
internal enum class KeySecurity {
    Software, TrustedEnvironment, StrongBox, HardwareUndifferentiated, Unknown,
}
