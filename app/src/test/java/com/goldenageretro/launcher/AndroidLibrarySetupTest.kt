/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.update.OnboardingStatus
import com.goldenageretro.persistence.LibraryChangeStamp
import com.goldenageretro.persistence.LibraryFolderReadiness
import com.goldenageretro.persistence.LibraryPages
import com.goldenageretro.persistence.providers.GameProviderKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidLibrarySetupTest {
    private val fresh = LibraryChangeStamp("generation", null, 0, 0, 0, 0)
    private val android = LibraryPages.providerKey(GameProviderKind.ANDROID) to 7L
    private val steam = LibraryPages.providerKey(GameProviderKind.STEAM) to 1L

    @Test fun androidCardsCanCoexistWithSetupBeforeAnyFolderIsChosen() {
        assertTrue(androidOnlySetupCandidate(fresh, 7L, listOf(android)))
        assertTrue(allowAndroidSetupLink(LibraryFolderReadiness.NoFolders, null))
        assertTrue(allowAndroidSetupLink(LibraryFolderReadiness.NoFolders, OnboardingStatus.NOT_STARTED))
    }

    @Test fun anExistingOrRemovedLibraryNeverLooksNewEvenIfOnlyAndroidGamesAreVisible() {
        assertFalse(androidOnlySetupCandidate(fresh.copy(roots = 2), 7L, listOf(android)))
        assertFalse(androidOnlySetupCandidate(fresh.copy(browseId = "published"), 7L, listOf(android)))
        assertFalse(allowAndroidSetupLink(LibraryFolderReadiness.Ready(1), null))
        assertFalse(allowAndroidSetupLink(LibraryFolderReadiness.PartiallyUnavailable(0, 1), null))
        assertFalse(allowAndroidSetupLink(LibraryFolderReadiness.Unavailable, null))
    }

    @Test fun incompleteCountsAndOtherConfiguredProvidersDoNotQualify() {
        assertFalse(androidOnlySetupCandidate(fresh, null, listOf(android)))
        assertFalse(androidOnlySetupCandidate(fresh, 0L, emptyList()))
        assertFalse(androidOnlySetupCandidate(fresh, 8L, listOf(android)))
        assertFalse(androidOnlySetupCandidate(fresh, 1L, listOf(steam)))
        assertFalse(androidOnlySetupCandidate(fresh, 8L, listOf(android, steam)))
    }

    @Test fun dismissalAndCompletionRemainAuthoritativeWithoutAnyFolders() {
        assertFalse(allowAndroidSetupLink(LibraryFolderReadiness.NoFolders, OnboardingStatus.DISMISSED))
        assertFalse(allowAndroidSetupLink(LibraryFolderReadiness.NoFolders, OnboardingStatus.COMPLETED))
    }
}
