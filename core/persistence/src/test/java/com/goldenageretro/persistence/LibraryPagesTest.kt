/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import org.junit.Assert.assertEquals
import org.junit.Test

/** Step 2 of docs/plans/UNIFIED-LIBRARY-UI.md: the unified source answers the screen in the local source's terms. */
class LibraryPagesTest {
    /** Step 7 (baseline 648): with the local page source retired, a stored platform key is still never a provider. */
    @Test fun noStoredPlatformKeyIsReadAsAProvider() {
        for (platform in listOf("nes", "provider", "android-game", "provider:", "provider:unknown", "PROVIDER:moonlight")) {
            assertEquals(platform, UnifiedLibrarySelection.RetroPlatform(platform),
                LibraryPages.selection(LibraryPlatformFilter(platform)))
        }
    }

    @Test fun everyLocalScopeHasItsOwnUnifiedScope() {
        val mapped = LibraryBrowseScope.entries.associateWith { LibraryPages.scope(it) }
        assertEquals("one for one", LibraryBrowseScope.entries.size, mapped.values.toSet().size)
        assertEquals(UnifiedLibraryScope.LIBRARY_VISIBLE, mapped[LibraryBrowseScope.LIBRARY_VISIBLE])
        assertEquals(UnifiedLibraryScope.FAVORITES_VISIBLE, mapped[LibraryBrowseScope.LOCAL_FAVORITES_VISIBLE])
        assertEquals(UnifiedLibraryScope.HIDDEN, mapped[LibraryBrowseScope.LOCAL_HIDDEN])
    }

    @Test fun aFilterIsAllNoSystemYetOrThatPlatform() {
        assertEquals(UnifiedLibrarySelection.All, LibraryPages.selection(null))
        assertEquals(UnifiedLibrarySelection.UnresolvedLocal, LibraryPages.selection(LibraryPlatformFilter(null)))
        assertEquals(UnifiedLibrarySelection.RetroPlatform("nes"), LibraryPages.selection(LibraryPlatformFilter("nes")))
    }

    /** Step 3: a provider's row is a reserved key, read as that provider's games and never as a retro platform. */
    @Test fun aProvidersReservedKeySelectsItsGamesAndComesBackAsTheSameKey() {
        for (kind in LibraryPages.PROVIDER_ROWS) {
            val key = LibraryPages.providerKey(kind)
            assertEquals(kind, LibraryPages.providerKind(key))
            val selection = LibraryPages.selection(LibraryPlatformFilter(key))
            assertEquals(UnifiedLibrarySelection.ProviderKind(kind), selection)
            assertEquals("the screen holds the same key back", key, LibraryPages.viewKey(selection))
        }
        assertEquals("an unknown provider is no provider", null, LibraryPages.providerKind("provider:unknown"))
        assertEquals("a platform key is never a provider", null, LibraryPages.providerKind("nes"))
        assertEquals("a platform is still that platform", "nes",
            LibraryPages.viewKey(LibraryPages.selection(LibraryPlatformFilter("nes"))))
        assertEquals("All holds no key", null, LibraryPages.viewKey(UnifiedLibrarySelection.All))
    }

    @Test fun everyOutcomeButAPageKeepsItsMeaning() {
        val pairs = listOf(
            UnifiedLibraryView.NoView to LibraryBrowseView.NoView,
            UnifiedLibraryView.LocaleChanged to LibraryBrowseView.LocaleChanged,
            UnifiedLibraryView.InvalidView to LibraryBrowseView.InvalidView,
            UnifiedLibraryView.StoreChanged to LibraryBrowseView.StoreChanged,
            UnifiedLibraryView.Unavailable to LibraryBrowseView.Unavailable,
            UnifiedLibraryView.Cancelled to LibraryBrowseView.Cancelled,
            UnifiedLibraryView.Busy to LibraryBrowseView.Busy,
            UnifiedLibraryView.Closed to LibraryBrowseView.Closed,
            UnifiedLibraryView.Changed to LibraryBrowseView.Changed,
        )
        for ((unified, local) in pairs) assertEquals(local, LibraryPages.view(unified, LibraryBrowseScope.LIBRARY_VISIBLE))
    }
}
