/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.GenreWords
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Eight catalog/resource/fallback tests, without changing the device's language or a user's choice. */
@RunWith(AndroidJUnit4::class)
class GenreLabelsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun everyVersionOneCanonicalIdHasExactlyOneUniqueResourceAndRow() {
        assertEquals(1, GenreWords.VERSION)
        assertEquals(45, GenreLabels.rows.size)
        assertEquals(GenreWords.IDS, GenreLabels.rows.map { it.id }.toSet())
        assertEquals(45, GenreLabels.rows.map { it.resource }.toSet().size)
        GenreLabels.rows.forEach { assertEquals(it.resource, GenreLabels.resource(it.id)) }
    }

    @Test fun eachChildRetainsTheCanonicalParentAndFollowsItBeforeTheNextParent() {
        val rows = GenreLabels.rows
        assertEquals(GenreWords.PARENT, rows.filter { it.parent != null }.associate { it.id to it.parent })
        rows.forEachIndexed { index, row ->
            if (row.parent != null) {
                val root = rows.indexOfFirst { it.id == row.parent }
                assertTrue(root in 0 until index)
                assertTrue(rows.subList(root + 1, index + 1).all { it.parent == row.parent })
            }
        }
    }

    @Test fun labelsResolveFromAndroidResourcesAndNeverExposeAnUnknownId() {
        GenreLabels.rows.forEach {
            assertTrue(context.resources.getResourceEntryName(it.resource).startsWith("genre_label_"))
            assertFalse(context.getString(it.resource).isBlank())
        }
        assertEquals(R.string.genre_label_unavailable, GenreLabels.resource("provider-unverified-name"))
        assertEquals("Genre unavailable", english().getString(GenreLabels.resource("provider-unverified-name")))
    }

    @Test fun longChildrenAndRacingUseTheReviewedEnglishNames() {
        val resources = english()
        assertEquals("First-person shooter", resources.getString(GenreLabels.resource("first-person-shooter")))
        assertEquals("Tactical role-playing", resources.getString(GenreLabels.resource("tactical-rpg")))
        assertEquals("Racing and driving", resources.getString(GenreLabels.resource("racing")))
        assertEquals("Board and card games", resources.getString(GenreLabels.resource("board-card")))
    }

    @Test fun japaneseWithoutAdvertisedGenreTranslationsInheritsTheShippedEnglishLabels() {
        val resources = localized("ja")
        GenreLabels.rows.forEach { assertEquals(english().getString(it.resource), resources.getString(it.resource)) }
    }

    @Test fun spanishAndBothChineseVariantsHaveAnOfflineResourceFallbackForEveryId() {
        listOf("es", "zh-Hans", "zh-Hant").forEach { tag ->
            val resources = localized(tag)
            GenreLabels.rows.forEach {
                assertEquals(english().getString(it.resource), resources.getString(it.resource))
            }
        }
    }

    @Test fun resetAndEmptyCopyCannotCollapseIntoTheSameVisibleChoice() {
        val resources = english()
        assertEquals("Use metadata", GenreLabels.choice(resources, null))
        assertEquals("No genre", GenreLabels.choice(resources, emptyList()))
        assertEquals("Racing and driving, Puzzle", GenreLabels.choice(resources, listOf("racing", "puzzle")))
    }

    @Test fun theSharedCatalogCannotBeMutatedThroughAnotherCaller() {
        var refused = false
        try { (GenreLabels.rows as MutableList<GenreLabel>).clear() }
        catch (_: UnsupportedOperationException) { refused = true }
        assertTrue("Catalog is immutable", refused)
        assertEquals(45, GenreLabels.rows.size)
        assertEquals("action", GenreLabels.rows.first().id)
        assertEquals("compilation", GenreLabels.rows.last().id)
    }

    private fun english() = localized("en")
    private fun localized(tag: String) = context.createConfigurationContext(
        Configuration(context.resources.configuration).apply { setLocales(LocaleList(Locale.forLanguageTag(tag))) }
    ).resources
}
