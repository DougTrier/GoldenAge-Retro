/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.persistence

import org.junit.Assert.*
import org.junit.Test

class DisplayedTitleCaptureTest {
    @Test fun captureUsesTheSameAliasPredicateAsSearch() {
        val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null, "en-US",
            LibraryGameQuery.Order.Ranking,
            SearchQuery(SearchIntent.Find, "astral courier", emptySet(), emptySet(), ""))
            .forUnified().withDisplayedTitles(mapOf("00000000-0000-0000-0000-000000000001" to "Astral Courier"))
        val id = java.util.UUID.fromString("00000000-0000-0000-0000-000000000001")
        assertTrue(query.matchesPreview(id, "abc123.zip", "nes", false))
        assertTrue(query.matches(id, "abc123.zip", "nes", false))
        assertFalse(query.matchesPreview(java.util.UUID.randomUUID(), "abc123.zip", "nes", false))
    }
}
