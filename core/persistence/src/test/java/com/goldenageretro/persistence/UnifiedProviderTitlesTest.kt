/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Step 6 (baseline 643): which unified games the Library's search strip offers. */
class UnifiedProviderTitlesTest {
    private val id = UUID(1, 2)

    @Test fun aProviderOnlyVisibleTitledGameIsOffered() {
        assertEquals(UnifiedProviderTitle(id, "Hades"), UnifiedProviderTitles.offered(id, "Hades", null, false, true))
        assertEquals("unknown Hidden is not hidden", UnifiedProviderTitle(id, "Hades"),
            UnifiedProviderTitles.offered(id, "Hades", null, null, true))
    }

    @Test fun aHiddenGameIsNeverOffered() {
        assertNull(UnifiedProviderTitles.offered(id, "Hades", null, true, true))
    }

    @Test fun aGameWithALocalPlatformIsTheLibrarysOwnSearchs() {
        assertNull(UnifiedProviderTitles.offered(id, "Hades", "snes", false, true))
    }

    @Test fun noProviderOrNoTitleIsNotOffered() {
        assertNull(UnifiedProviderTitles.offered(id, "Hades", null, false, false))
        assertNull(UnifiedProviderTitles.offered(id, null, null, false, true))
        assertNull(UnifiedProviderTitles.offered(id, "  ", null, false, true))
    }
}
