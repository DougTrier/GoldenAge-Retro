/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.catalog

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-18.05 (baseline 650), in a test-owned folder; the installed app's catalogs and favorites are never written. T122
 * (INV-122) a score keeps its reviewer and an unknown year stays unknown, never zero; T123 (INV-123) refreshing or
 * losing a platform's catalog never removes a catalog favorite; a damaged catalog reads as none rather than as an
 * empty list.
 */
@RunWith(AndroidJUnit4::class)
class CatalogStoresTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "catalog-test-${UUID.randomUUID()}")
    private val cache = CatalogCache(context, File(folder, "catalog"))
    private val favorites = CatalogFavorites(context, File(folder, "catalog-favorites"))

    @After fun cleanUp() { folder.deleteRecursively() }

    @Test fun aScoreKeepsItsReviewerAndAnUnknownYearStaysUnknown() {
        val list = CatalogList("snes", 1_760_000_000_000, 2, listOf(
            CatalogRelease("Q100", "Chrono Trigger", 1995, listOf("9.5/10" to "IGN")),
            CatalogRelease("Q200", "Unknown Year", null, emptyList())))
        assertTrue(cache.save(list))
        val read = checkNotNull(cache.read("snes"))
        assertEquals(1_760_000_000_000, read.fetchedAt)
        assertEquals(listOf("9.5/10" to "IGN"), read.releases[0].scores)
        assertNull("an unknown year is never a zero", read.releases[1].year)
        assertEquals(emptyList<Pair<String, String>>(), read.releases[1].scores)
    }

    @Test fun refreshingOrLosingACatalogNeverRemovesAFavorite() {
        cache.save(CatalogList("snes", 1, 1, listOf(CatalogRelease("Q100", "Chrono Trigger", 1995, emptyList()))))
        assertTrue(favorites.set("Q100", true))
        cache.save(CatalogList("snes", 2, 0, emptyList()))
        assertEquals(setOf("Q100"), favorites.read())
        File(folder, "catalog/snes.json").writeText("{damaged")
        assertNull("a damaged catalog reads as none, not as an empty list", cache.read("snes"))
        assertEquals(setOf("Q100"), favorites.read())
        // Not an item: refused and never written, so it can never make the kept list unreadable (the pre-audit sweep
        // before Codex's fourteenth re-audit; it used to be said kept and left out when read).
        assertFalse(favorites.set("not-an-item", true))
        assertEquals("only Wikidata items are kept", setOf("Q100"), favorites.read())
    }
}
