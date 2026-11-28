/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import com.goldenageretro.persistence.NativeGameImportPreparation.Ready
import com.goldenageretro.persistence.NativeGameImportPreparation.Refused

/**
 * Translates backend preparation and store operations into truthful pure feedback.
 * This establishes no-effect adapter boundaries; STORED and PREPARED report operation outcomes,
 * but are never interpreted here as gameplay qualification or immediate system availability.
 */
object NativeGameImportFeedback {
    fun prepared(result: NativeGameImportPreparation): NativeImportFeedback = when (result) {
        is Ready -> NativeImportFeedback.PREPARED
        is Refused -> when (result.reason) {
            NativeGameImportRefusal.INVALID_GROUP -> NativeImportFeedback.REFUSED
            NativeGameImportRefusal.SOURCE_MISSING -> NativeImportFeedback.REFUSED
            NativeGameImportRefusal.SOURCE_KIND -> NativeImportFeedback.REFUSED
            NativeGameImportRefusal.CHANGED -> NativeImportFeedback.CHANGED
            NativeGameImportRefusal.INELIGIBLE_BINDING -> NativeImportFeedback.REFUSED
        }
    }

    fun write(result: ProviderWrite?): NativeImportFeedback = when (result) {
        is ProviderWrite.Durable -> NativeImportFeedback.STORED
        is ProviderWrite.Conflict -> NativeImportFeedback.CHANGED
        is ProviderWrite.IdentityChanged -> NativeImportFeedback.CHANGED
        is ProviderWrite.OwnershipChanged -> NativeImportFeedback.CHANGED
        is ProviderWrite.WrongGeneration -> NativeImportFeedback.CHANGED
        is ProviderWrite.OutcomeExpired -> NativeImportFeedback.CHANGED
        is ProviderWrite.InvalidCommand -> NativeImportFeedback.REFUSED
        is ProviderWrite.KindChanged -> NativeImportFeedback.REFUSED
        is ProviderWrite.NotFound -> NativeImportFeedback.REFUSED
        is ProviderWrite.Capacity -> NativeImportFeedback.REFUSED
        is ProviderWrite.RevisionExhausted -> NativeImportFeedback.REFUSED
        is ProviderWrite.OperationIdReused -> NativeImportFeedback.REFUSED
        null -> NativeImportFeedback.OUTCOME_UNKNOWN
    }
}
