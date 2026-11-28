/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * No shipped string sends the user to a control the Library no longer has (baseline 556; INV-50). Owner 397 removed
 * the Library's Show all; its uncertain-change notice still named it. The strings are read as they ship, from the
 * bundled English resources with Android's unescaping, and the notice's way back is checked against the Library's own
 * control labels, so renaming one of those controls turns this red as well. No Android runtime is used.
 */
class LibraryControlNamesCurrentTest {
    private val strings = ManualLibraryHelpCurrentTest.bundledStrings()

    @Test fun noShippedStringNamesAControlTheLibraryNoLongerHas() {
        for ((name, text) in strings) {
            if (name in RETIRED_LABELS) continue
            for (removed in REMOVED) {
                assertTrue("$name names \"$removed\", which the Library no longer has: $text",
                    !text.contains(removed, ignoreCase = true))
            }
        }
    }

    @Test fun theUncertainChangeNoticeNamesTheWayBackThatExists() {
        val notice = strings.getValue("browser_changes_uncertain")
        for (label in listOf("browser_all_platforms", "browser_clear")) {
            assertTrue("the notice names ${strings.getValue(label)}", strings.getValue(label) in notice)
        }
        assertTrue("the notice names the chosen letter", "the letter" in notice)
        assertTrue("the notice says what the way back shows", "every game" in notice)
    }

    private companion object {
        /** What owner 397 removed from the Library, as strings named it. */
        val REMOVED = listOf("Show all")

        /**
         * The removed control's own labels: no Library code shows them, but the 397-stale androidTests still read them
         * (baseline 556 RETURN); they go with those tests' reviewed replacement.
         */
        val RETIRED_LABELS = setOf("browser_show_all", "browser_show_all_name")
    }
}
