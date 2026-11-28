/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.security

/** Fixed filesystem status; no paths, aliases or OS exception detail enters the result. */
internal enum class VaultFileFailure {
    Missing, Conflict, CorruptOrUnsafe, TemporarilyUnavailable, OutcomeUnknown, InvalidInput, Busy, BudgetExceeded,
}

/** A filesystem result never establishes credential activation, authority or Forget completion. */
internal sealed interface VaultFileResult<out T> {
    class Success<T>(val value: T) : VaultFileResult<T> {
        override fun toString(): String = "VaultFileSuccess"
    }
    class Failure(val reason: VaultFileFailure) : VaultFileResult<Nothing> {
        override fun toString(): String = "VaultFileFailure(${reason.name})"
    }
}

/** True filesystem boundaries, shared with inert release instrumentation. */
internal enum class VaultFileStep {
    PendingCreated, PartialWritten, FileSynced, Renamed, PublicationSynced,
    PendingFileRemoved, PendingRemoved, CleanupSynced,
    RevokedPayloadRemoved, RevokedBundleRemoved, RevokedCleanupSynced,
}
