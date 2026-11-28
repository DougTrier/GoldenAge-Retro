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
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class NativeGameImportFeedbackTest {
    @Test
    fun enumeratesEveryPreparationRefusal() {
        val cmd = GameProviderCommand(UUID.randomUUID(), 1L, UUID.randomUUID(), 1L, ProviderAction.Choose(UUID.randomUUID(), 1L, null, 1L))
        assertEquals(NativeImportFeedback.PREPARED, NativeGameImportFeedback.prepared(Ready(cmd, true)))

        assertEquals(NativeImportFeedback.REFUSED, NativeGameImportFeedback.prepared(Refused(NativeGameImportRefusal.INVALID_GROUP)))
        assertEquals(NativeImportFeedback.REFUSED, NativeGameImportFeedback.prepared(Refused(NativeGameImportRefusal.SOURCE_MISSING)))
        assertEquals(NativeImportFeedback.REFUSED, NativeGameImportFeedback.prepared(Refused(NativeGameImportRefusal.SOURCE_KIND)))
        assertEquals(NativeImportFeedback.CHANGED, NativeGameImportFeedback.prepared(Refused(NativeGameImportRefusal.CHANGED)))
        assertEquals(NativeImportFeedback.REFUSED, NativeGameImportFeedback.prepared(Refused(NativeGameImportRefusal.INELIGIBLE_BINDING)))
    }

    @Test
    fun enumeratesEveryProviderWriteRefusal() {
        assertEquals(NativeImportFeedback.OUTCOME_UNKNOWN, NativeGameImportFeedback.write(null))
        assertEquals(NativeImportFeedback.STORED, NativeGameImportFeedback.write(ProviderWrite.Durable(UUID.randomUUID(), 1L, ProviderActionKind.ADMIT)))

        // Changed mapping
        assertEquals(NativeImportFeedback.CHANGED, NativeGameImportFeedback.write(ProviderWrite.Conflict(1L)))
        assertEquals(NativeImportFeedback.CHANGED, NativeGameImportFeedback.write(ProviderWrite.IdentityChanged))
        assertEquals(NativeImportFeedback.CHANGED, NativeGameImportFeedback.write(ProviderWrite.OwnershipChanged))
        assertEquals(NativeImportFeedback.CHANGED, NativeGameImportFeedback.write(ProviderWrite.WrongGeneration))
        assertEquals(NativeImportFeedback.CHANGED, NativeGameImportFeedback.write(ProviderWrite.OutcomeExpired))

        // Refused mapping
        assertEquals(NativeImportFeedback.REFUSED, NativeGameImportFeedback.write(ProviderWrite.InvalidCommand))
        assertEquals(NativeImportFeedback.REFUSED, NativeGameImportFeedback.write(ProviderWrite.KindChanged))
        assertEquals(NativeImportFeedback.REFUSED, NativeGameImportFeedback.write(ProviderWrite.NotFound))
        assertEquals(NativeImportFeedback.REFUSED, NativeGameImportFeedback.write(ProviderWrite.Capacity))
        assertEquals(NativeImportFeedback.REFUSED, NativeGameImportFeedback.write(ProviderWrite.RevisionExhausted))
        assertEquals(NativeImportFeedback.REFUSED, NativeGameImportFeedback.write(ProviderWrite.OperationIdReused))
    }
}
