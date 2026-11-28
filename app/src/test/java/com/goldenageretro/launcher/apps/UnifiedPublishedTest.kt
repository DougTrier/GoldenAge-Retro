/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.apps

import com.goldenageretro.launcher.SourceRule
import com.goldenageretro.persistence.UnifiedLibraryRefresh
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The open Library hears that the unified index was published (INV-747). Found on the Thor, 2026-11-03: Find games
 * brought two Sunshine titles into the index, but the open Library still said "No games yet" until it was restarted,
 * because its change watch reads only the scanned library's clocks.
 */
class UnifiedPublishedTest {
    @Test fun onlyAPublicationIsCounted() {
        val before = AndroidGameList.unifiedPublished.value
        AndroidGameList.notePublished(UnifiedLibraryRefresh.Outcome.PUBLISHED)
        assertEquals(before + 1, AndroidGameList.unifiedPublished.value)
        for (other in UnifiedLibraryRefresh.Outcome.entries.filter { it != UnifiedLibraryRefresh.Outcome.PUBLISHED }) {
            AndroidGameList.notePublished(other)
        }
        assertEquals(before + 1, AndroidGameList.unifiedPublished.value)
    }

    @Test fun theLibraryReloadsOnAPublication() {
        val browser = SourceRule.wiring("src/main/java/com/goldenageretro/launcher/LibraryBrowser.kt",
            until = "phase 4: the Library's state holder (Q07)")
        assertTrue(Regex("""AndroidGameList\.unifiedPublished\b[\s\S]{0,400}libraryChanged\(\)""").containsMatchIn(browser))
    }
}
