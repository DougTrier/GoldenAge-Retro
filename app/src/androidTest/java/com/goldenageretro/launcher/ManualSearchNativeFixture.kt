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
import android.content.res.Resources
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/**
 * The bundled Manual's search on Android itself (baseline 170): the app's own resources from the instrumentation
 * target context, the real `ManualSearchTopics` adapter and the real index, with Android's own Normalizer, Character
 * and case mapping. No activity, screen, setting, file, store, grant or network is touched; a resource context for
 * another language is made from a copied Configuration and never changes the device's or the process's locale.
 *
 * Every expected id, title, text and ranked answer is written out in the tests or in `ManualHelpText` (the Manual
 * pages' own independent text); none is read from the adapter's sources or derived from the index's output.
 */
internal object ManualSearchNativeFixture {
    val resources: Resources get() = InstrumentationRegistry.getInstrumentation().targetContext.resources

    /**
     * The original fifteen bundled topics' stable ids, written out in reading order (baseline 175: six setup topics
     * added). They still lead the catalog, unchanged; [APPENDED_IDS] follow them (baseline 533).
     */
    val IDS = listOf("manual.home", "manual.leaving", "manual.arrange", "manual.keep", "manual.remembering",
        "manual.not_remembered", "manual.unconfirmed", "manual.unavailable", "manual.folders", "manual.scanning",
        "manual.controller", "manual.voice", "manual.scraper", "manual.appearance", "manual.artwork")

    /**
     * The thirty-one topics appended after artwork, written out in reading order: eight Library topics and six Apps
     * and Private BBS topics (baseline 259), six current launcher topics (baseline 284), then [OCTOBER_IDS] (618).
     */
    val APPENDED_IDS = listOf("manual.library_browse", "manual.library_search", "manual.library_filters",
        "manual.library_choices", "manual.game_launch", "manual.game_genres", "manual.game_media",
        "manual.library_recovery", "manual.apps", "manual.app_sources", "manual.android_home", "manual.bbs_start",
        "manual.bbs_call", "manual.bbs_content", "manual.cover_style", "manual.emulator_capabilities",
        "manual.folder_access", "manual.favorite_jobs", "manual.voice_input", "manual.protected_account") + OCTOBER_IDS

    /** Their bundled English titles, written out in the same order (baseline 553: no Show all, owner 397). */
    val APPENDED_TITLES = listOf("Browsing your Library", "Searching your games",
        "What narrows the list, and seeing all games", "Favorites and hidden games", "Playing a game",
        "Choosing a game’s genres", "Pictures, manuals and ScreenScraper", "When the Library can’t show everything",
        "Your apps and App actions", "App sources and Obtainium",
        "Android home screens", "Setting up your Private BBS", "Calling a friend's BBS", "BBS chat, boards and files",
        "Game cover style", "Emulators and core access", "Adding game folders", "Managing bulk favorites",
        "Voice search and speech privacy", "Protected accounts and scraper login") + OCTOBER_TITLES

    /** The eleven topics baseline 618 appends after the thirty-five, written out in reading order. */
    val OCTOBER_IDS: List<String> get() = listOf("manual.recordings", "manual.transfer", "manual.backup", "manual.look", "manual.achievements",
        "manual.steam", "manual.custom_source", "manual.panels", "manual.discover", "manual.collections", "manual.copies",
        "manual.share", "manual.bios",
        "manual.about", "manual.notice", "manual.licence_apache", "manual.licence_mpl_one",
        "manual.licence_mpl_two", "manual.licence_androidx", "manual.licence_monoton",
        "manual.licence_selawik", "manual.licence_vt", "manual.sound_credits",
        "manual.third_party", "manual.random_game") // Random game (1229) follows the original fifty-nine topics.

    /** Their bundled English titles, in the same order. */
    val OCTOBER_TITLES: List<String> get() = listOf("Recording and streaming", "Copying games from a computer", "Backup and restore",
        "Changing how Goldenage looks", "RetroAchievements", "PC and Steam games", "Your own art source",
        "Library panels", "Discover", "Collections", "Copies of network games",
        "Sharing Goldenage with another device", "BIOS files",
        "About Goldenage Retro", "Project NOTICE", "Apache License 2.0",
        "Mozilla Public License 2.0 — part one", "Mozilla Public License 2.0 — part two",
        "AndroidX upstream licence", "Monoton font licence", "Selawik font licence", "VT323 font licence",
        "BBS sound credits", "Third-party runtime notices", "Random game and the slot machine")

    /**
     * The whole bundled catalog's forty-six ids in reading order: the original fifteen, the twenty appended in baselines
     * 259 and 284, then the eleven of baseline 618.
     */
    val CATALOG_IDS = IDS + APPENDED_IDS

    /** The nine ids the catalog had before baseline 175, in their reading order. */
    val ORIGINAL_IDS = listOf("manual.home", "manual.leaving", "manual.arrange", "manual.keep", "manual.remembering",
        "manual.not_remembered", "manual.unconfirmed", "manual.unavailable", "manual.artwork")

    /** The six setup topics' ids, in reading order, between unavailable and artwork. */
    val SETUP_IDS = listOf("manual.folders", "manual.scanning", "manual.controller", "manual.voice", "manual.scraper",
        "manual.appearance")

    /** The ready index the adapter builds over [from]; a refused catalog fails by name. */
    fun bundled(from: Resources = resources): ManualSearch {
        val built = ManualSearchTopics.catalog(from)
        assertTrue("prerequisite: the bundled catalog is ready, but was $built", built is ManualCatalog.Ready)
        return (built as ManualCatalog.Ready).index
    }

    /** The app's resources seen through a copy of its configuration set to [tag]; nothing global changes. */
    fun resourcesIn(tag: String): Resources {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration =
            Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
        return context.createConfigurationContext(configuration).resources
    }

    /** A ready index over [topics] built on Android, for policy cases the English resources cannot show. */
    fun custom(vararg topics: ManualTopic): ManualSearch {
        val built = ManualSearch.build(topics.toList())
        assertTrue("prerequisite: the literal catalog is ready, but was $built", built is ManualCatalog.Ready)
        return (built as ManualCatalog.Ready).index
    }

    /**
     * The ids [query] matched, in order; any other answer fails by name. The October topics (baseline 618) are left
     * out unless [withOctober]: they are appended help whose words legitimately match older queries, so each older
     * case keeps asserting exactly its own topics' answers, and ManualFeatureTopicsTest proves the October ones.
     */
    fun ids(index: ManualSearch, query: String, withOctober: Boolean = false): List<String> {
        val result = index.search(query)
        assertTrue("'$query' answers Matches, but was $result", result is ManualSearchResult.Matches)
        return (result as ManualSearchResult.Matches).topics.map { it.id }.filter { withOctober || it !in OCTOBER }
    }

    /** The topics appended in baseline 618. */
    val OCTOBER: Set<String> get() = OCTOBER_IDS.toSet()

    /** The bundled topic at reading [position], with its literal id, title and text, appearing once. */
    fun assertBundled(position: Int, id: String, title: String, body: String) {
        val topics = bundled().topics
        assertTrue("prerequisite: the bundled catalog reaches reading position ${position + 1}", topics.size > position)
        val topic = topics[position]
        assertEquals("topic ${position + 1} is $id", id, topic.id)
        assertEquals("$id's title is the bundled title, exactly", title, topic.title)
        assertEquals("$id's text is the bundled text, exactly", body, topic.body)
        assertEquals("$id appears once", 1, topics.count { it.id == id })
    }

    /** A Gothic letter (U+10330): one code point, two UTF-16 units. */
    const val GOTHIC_AHSA = "𐌰"
}
