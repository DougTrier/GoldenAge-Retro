/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameDetailsTimeMachinePolicyTest {
    @Test fun live07_emptyMetadataReleasesTheSpaceAbovePlay() {
        val policy = GameDetailsTimeMachinePolicy
        // 1240 x 1080 companion capture, including the 111 px Android navigation bar.
        val remaining = 579 - 203
        val full = 175
        val short = 83
        val controls = 397
        assertTrue(policy.metadataReserve(remaining, false, false, full, short, controls) == 0)
        assertTrue(policy.metadataReserve(remaining, false, true, full, short, controls) == 75)
        assertTrue(policy.metadataReserve(remaining, true, true, full, short, controls) == short)
        val immersive = remaining + 111
        assertTrue(immersive - policy.metadataReserve(immersive, true, true, full, short, controls) >= controls)
        assertTrue(policy.metadataReserve(850, true, true, full, short, controls) == full)
        assertTrue(policy.metadataReserve(0, true, true, full, short, controls) == 0)
    }


    @Test
    fun pairsSettingsAndPlayWithOnFlip2AndThorWidths() {
        assertTrue(GameDetailsTimeMachinePolicy.shouldPairPrimaryControls(390f, 1.0f, hasPlayWith = true))
        assertTrue(GameDetailsTimeMachinePolicy.shouldPairPrimaryControls(235f, 1.0f, hasPlayWith = true))
        assertTrue(GameDetailsTimeMachinePolicy.shouldPairPrimaryControls(200f, 1.0f, hasPlayWith = true))
    }

    @Test
    fun stacksControlsWhenPlayWithAbsentOrWidthTightOrFontEnlarged() {
        assertFalse(GameDetailsTimeMachinePolicy.shouldPairPrimaryControls(400f, 1.0f, hasPlayWith = false))
        assertFalse(GameDetailsTimeMachinePolicy.shouldPairPrimaryControls(199f, 1.0f, hasPlayWith = true))
        assertFalse(GameDetailsTimeMachinePolicy.shouldPairPrimaryControls(240f, 1.3f, hasPlayWith = true))
        assertFalse(GameDetailsTimeMachinePolicy.shouldPairPrimaryControls(Float.NaN, 1.0f, hasPlayWith = true))
        assertFalse(
            GameDetailsTimeMachinePolicy.shouldPairPrimaryControls(
                Float.POSITIVE_INFINITY,
                1.0f,
                hasPlayWith = true,
            ),
        )
    }

    @Test
    fun selectsWideBannerCopyOnlyWhenComfortable() {
        assertTrue(GameDetailsTimeMachinePolicy.useWideBannerCopy(390f, 1.0f))
        assertTrue(GameDetailsTimeMachinePolicy.useWideBannerCopy(290f, 1.0f))
        assertFalse(GameDetailsTimeMachinePolicy.useWideBannerCopy(240f, 1.0f))
        assertFalse(GameDetailsTimeMachinePolicy.useWideBannerCopy(340f, 1.25f))
        assertFalse(GameDetailsTimeMachinePolicy.useWideBannerCopy(Float.NaN, 1.0f))
    }

    @Test
    fun extractsValidReleaseYearsAndRejectsPlaceholders() {
        assertEquals(1991, GameDetailsTimeMachinePolicy.extractReleaseYear("1991"))
        assertEquals(1996, GameDetailsTimeMachinePolicy.extractReleaseYear("1996-06-23"))
        assertEquals(1985, GameDetailsTimeMachinePolicy.extractReleaseYear("September 13, 1985"))
        assertEquals(1962, GameDetailsTimeMachinePolicy.extractReleaseYear("1962"))
        assertEquals(1991, GameDetailsTimeMachinePolicy.extractReleaseYear("19910823T000000"))
        assertEquals(2026, GameDetailsTimeMachinePolicy.extractReleaseYear("2026"))
        assertNull(GameDetailsTimeMachinePolicy.extractReleaseYear(null))
        assertNull(GameDetailsTimeMachinePolicy.extractReleaseYear(""))
        assertNull(GameDetailsTimeMachinePolicy.extractReleaseYear("0000"))
        assertNull(GameDetailsTimeMachinePolicy.extractReleaseYear("1950"))
        assertNull(GameDetailsTimeMachinePolicy.extractReleaseYear("N/A"))
    }

    @Test
    fun cleansExtendedRomFolderAndFlashExtensionsWhilePreservingRegionLookup() {
        val ps3Title = "Dead or Alive 5 (USA) (En,Ja,Fr,De,Es,It).ps3folder"
        assertEquals(
            "Dead or Alive 5",
            com.goldenageretro.launcher.catalog.timemachine.cleanNewspaperGameTitle(ps3Title),
        )
        assertEquals(
            "SampleFlash",
            com.goldenageretro.launcher.catalog.timemachine.cleanNewspaperGameTitle("SampleFlash.swf"),
        )
        assertEquals(
            "dead or alive 5",
            com.goldenageretro.launcher.catalog.timemachine.normalizedMatchTitle(ps3Title),
        )
        assertEquals(
            "sampleflash",
            com.goldenageretro.launcher.catalog.timemachine.normalizedMatchTitle("SampleFlash.swf"),
        )
        assertEquals(
            "sonic adventure",
            com.goldenageretro.launcher.catalog.timemachine.normalizedMatchTitle("Sonic Adventure (USA).gdi"),
        )
        val regions = com.goldenageretro.launcher.catalog.timemachine.LocalOwnershipMatcher
            .extractExplicitRegionsExcludingCanonical(ps3Title, "Dead or Alive 5")
        assertTrue("Expected NA region retained from raw .ps3folder title", "NA" in regions)
    }
}
