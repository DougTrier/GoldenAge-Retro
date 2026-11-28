/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import com.goldenageretro.launcher.R
import org.junit.Assert.assertEquals
import org.junit.Test

/** INV-835: a Windows game's free art is said in Steam's words; every other system keeps the free library's. */
class FreeArtWords1146Test {
    @Test fun aWindowsGameIsToldAboutSteam() {
        assertEquals(R.string.steamart1146_asking, FreeArtWords.line(true, null, steam = true))
        assertEquals(R.string.steamart1146_saved, FreeArtWords.line(false, FreeArtOutcome.Saved(1), steam = true))
        assertEquals(R.string.steamart1146_not_found, FreeArtWords.line(false, FreeArtOutcome.Saved(0), steam = true))
        assertEquals(R.string.freeart_save_failed, FreeArtWords.line(false, FreeArtOutcome.Saved(0, 1), steam = true))
        assertEquals(R.string.freeart_rate_limited,
            FreeArtWords.line(false, FreeArtOutcome.Blocked(FreeArtStop.RateLimited), steam = true))
        assertEquals(R.string.steamart1146_no_id, FreeArtWords.line(false, FreeArtOutcome.NoSystem, steam = true))
        assertEquals(R.string.steamart1146_not_found, FreeArtWords.line(false, FreeArtOutcome.NotFound, steam = true))
        assertEquals(R.string.steamart1146_unavailable, FreeArtWords.line(false, FreeArtOutcome.Unavailable, steam = true))
    }

    @Test fun otherSystemsKeepTheFreeLibrarysWords() {
        assertEquals(R.string.freeart_asking, FreeArtWords.line(true, null, steam = false))
        assertEquals(R.string.freeart_saved, FreeArtWords.line(false, FreeArtOutcome.Saved(2), steam = false))
        assertEquals(R.string.freeart_no_system, FreeArtWords.line(false, FreeArtOutcome.NoSystem, steam = false))
        assertEquals(R.string.freeart_not_found, FreeArtWords.line(false, FreeArtOutcome.NotFound, steam = false))
        assertEquals(R.string.freeart_unavailable, FreeArtWords.line(false, FreeArtOutcome.Unavailable, steam = false))
        assertEquals(R.string.freeart_lookup_incomplete,
            FreeArtWords.line(false, FreeArtOutcome.LookupIncomplete, steam = false))
        assertEquals(R.string.freeart_identity_conflict,
            FreeArtWords.line(false, FreeArtOutcome.IdentityConflict, steam = false))
        assertEquals("both", R.string.freeart_already, FreeArtWords.line(false, FreeArtOutcome.AlreadyHasArt, steam = true))
        assertEquals(null, FreeArtWords.line(false, null, steam = true))
    }
}
