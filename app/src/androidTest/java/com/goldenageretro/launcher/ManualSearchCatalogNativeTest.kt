/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualSearchNativeFixture.APPENDED_IDS
import com.goldenageretro.launcher.ManualSearchNativeFixture.APPENDED_TITLES
import com.goldenageretro.launcher.ManualSearchNativeFixture.CATALOG_IDS
import com.goldenageretro.launcher.ManualSearchNativeFixture.IDS
import com.goldenageretro.launcher.ManualSearchNativeFixture.ORIGINAL_IDS
import com.goldenageretro.launcher.ManualSearchNativeFixture.SETUP_IDS
import com.goldenageretro.launcher.ManualSearchNativeFixture.assertBundled
import com.goldenageretro.launcher.ManualSearchNativeFixture.bundled
import com.goldenageretro.launcher.ManualSearchNativeFixture.ids
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The bundled Manual catalog the search reads, on Android (baselines 170 and 175; INV-09/40/49/50/127/130/164/165):
 * each of the original fifteen topics at its reading position under its stable id, with exactly the Manual's own
 * title and text (the six setup topics just before artwork); since baselines 259 and 284 the twenty appended topics
 * follow artwork, in order, with their written-out titles (baseline 533); no topic missing, added or reordered; the
 * same English topics through a Turkish resource configuration, which has no translation; and a catalog and results
 * no caller can change. Expected text is the Manual pages' own written-out `ManualHelpText` and `ManualSetupText`,
 * and the appended ids and titles written out in `ManualSearchNativeFixture`, never the adapter's sources.
 */
@RunWith(AndroidJUnit4::class)
class ManualSearchCatalogNativeTest {
    // 01
    @Test fun theFirstTopicIsMakeYourselfAtHome() =
        assertBundled(0, "manual.home", ManualHelpText.HOME_TITLE, ManualHelpText.HOME)

    // 02
    @Test fun theSecondTopicIsLeavingAGame() =
        assertBundled(1, "manual.leaving", ManualHelpText.LEAVING_TITLE, ManualHelpText.LEAVING)

    // 03
    @Test fun theThirdTopicIsArrangeYourScreens() =
        assertBundled(2, "manual.arrange", ManualHelpText.ARRANGE_TITLE, ManualHelpText.ARRANGE)

    // 04
    @Test fun theFourthTopicIsKeepOrUndo() =
        assertBundled(3, "manual.keep", ManualHelpText.KEEP_TITLE, ManualHelpText.KEEP)

    // 05
    @Test fun theFifthTopicIsRememberingYourChoice() =
        assertBundled(4, "manual.remembering", ManualHelpText.REMEMBERING_TITLE, ManualHelpText.REMEMBERING)

    // 06
    @Test fun theSixthTopicIsYourChoiceWasNotRemembered() =
        assertBundled(5, "manual.not_remembered", ManualHelpText.NOT_REMEMBERED_TITLE, ManualHelpText.NOT_REMEMBERED)

    // 07
    @Test fun theSeventhTopicIsWeCouldNotConfirmYourChoice() =
        assertBundled(6, "manual.unconfirmed", ManualHelpText.UNCONFIRMED_TITLE, ManualHelpText.UNCONFIRMED)

    // 08
    @Test fun theEighthTopicIsStorageOrAScreenUnavailable() =
        assertBundled(7, "manual.unavailable", ManualHelpText.UNAVAILABLE_TITLE, ManualHelpText.UNAVAILABLE)

    // 09 (name kept from baseline 170; since baseline 175 artwork is the fifteenth topic, still the last)
    @Test fun theNinthTopicIsArtworkFromThePlatformMenu() =
        assertBundled(14, "manual.artwork", ManualHelpText.ARTWORK_TITLE, ManualHelpText.ARTWORK)

    // 10 (name kept from baseline 170; fifteen topics since baseline 175, thirty-five since baselines 259 and 284)
    @Test fun exactlyTheNineTopicsInReadingOrder() {
        val topics = bundled().topics
        // Forty-six since baseline 618: the thirty-five stay the exact prefix, the eleven October topics follow.
        assertEquals("exactly sixty bundled topics", 60, topics.size)
        assertEquals("the sixty stable ids in reading order", CATALOG_IDS, topics.map { it.id })
        assertEquals("the original fifteen still lead, in reading order", IDS, topics.take(15).map { it.id })
        assertEquals("every id is distinct", 60, topics.map { it.id }.toSet().size)
        assertEquals("Random game follows the original fifty-nine topics", "manual.random_game", topics[59].id)
    }

    // 11
    @Test fun aTurkishResourceConfigurationKeepsTheEnglishTopics() {
        val processLocale = Locale.getDefault()
        val turkish = ManualSearchNativeFixture.resourcesIn("tr-TR")
        assertEquals("prerequisite: the resources are configured for Turkish", "tr",
            turkish.configuration.locales[0].language)
        val topics = bundled(turkish).topics
        assertEquals("the same sixty ids in reading order", CATALOG_IDS, topics.map { it.id })
        assertEquals("the English titles, exactly", ALL_TITLES, topics.map { it.title })
        assertEquals("the original fifteen's English texts, exactly", BODIES, topics.take(15).map { it.body })
        assertEquals("the appended topics' texts are the English ones", bundled().topics.drop(15).map { it.body },
            topics.drop(15).map { it.body })
        assertEquals("the process locale is untouched", processLocale, Locale.getDefault())
    }

    // 12
    @Test fun noCallerCanChangeTheCatalogOrAResult() {
        val index = bundled()
        assertThrows("the catalog list refuses changes", UnsupportedOperationException::class.java) {
            (index.topics as MutableList<ManualTopic>).clear()
        }
        val found = index.search("identify") as ManualSearchResult.Matches
        assertThrows("a result list refuses changes", UnsupportedOperationException::class.java) {
            (found.topics as MutableList<ManualTopic>).clear()
        }
        assertEquals("the same index still has sixty topics", 60, index.topics.size)
        assertEquals("the same index still answers the same", listOf("manual.arrange", "manual.not_remembered"),
            ids(index, "identify"))
        assertEquals("a fresh catalog from the resources is unaffected", CATALOG_IDS, bundled().topics.map { it.id })
    }

    // 13
    @Test fun theNinthTopicIsNowAddingYourGameFolders() =
        assertBundled(8, "manual.folders", ManualSetupText.FOLDERS_TITLE, ManualSetupText.FOLDERS)

    // 14
    @Test fun theTenthTopicIsScanningAndPickingUpAgain() =
        assertBundled(9, "manual.scanning", ManualSetupText.SCANNING_TITLE, ManualSetupText.SCANNING)

    // 15
    @Test fun theEleventhTopicIsTeachingGoldenageYourController() =
        assertBundled(10, "manual.controller", ManualSetupText.CONTROLLER_TITLE, ManualSetupText.CONTROLLER)

    // 16
    @Test fun theTwelfthTopicIsVoiceSearchAndYourPrivacy() =
        assertBundled(11, "manual.voice", ManualSetupText.VOICE_TITLE, ManualSetupText.VOICE)

    // 17
    @Test fun theThirteenthTopicIsSigningInToScreenScraper() =
        assertBundled(12, "manual.scraper", ManualSetupText.SCRAPER_TITLE, ManualSetupText.SCRAPER)

    // 18
    @Test fun theFourteenthTopicIsHowGoldenageLooks() =
        assertBundled(13, "manual.appearance", ManualSetupText.APPEARANCE_TITLE, ManualSetupText.APPEARANCE)

    // 19 (name kept from baseline 175; since baselines 259 and 284 artwork is the last of the original fifteen, and
    // the appended topics follow it)
    @Test fun artworkIsStillTheLastTopic() {
        val topics = bundled().topics
        assertEquals("artwork is the last of the original fifteen", "manual.artwork", topics[14].id)
        assertEquals("artwork keeps its exact text", ManualHelpText.ARTWORK, topics[14].body)
        assertEquals("exactly the appended topics follow artwork, in order", APPENDED_IDS,
            topics.drop(15).map { it.id })
    }

    // 20
    @Test fun theSixSetupTopicsSitBetweenUnavailableAndArtwork() {
        val ids = bundled().topics.map { it.id }
        assertEquals("unavailable comes just before the setup topics", "manual.unavailable", ids[7])
        assertEquals("the six setup topics, in order, just before artwork", SETUP_IDS, ids.subList(8, 14))
    }

    // 21
    @Test fun theNineOriginalTopicsKeepTheirOrderAndText() {
        val original = bundled().topics.filter { it.id in ORIGINAL_IDS }
        assertEquals("the nine original ids keep their order", ORIGINAL_IDS, original.map { it.id })
        assertEquals("the nine original titles are unchanged", ORIGINAL_TITLES, original.map { it.title })
        assertEquals("the nine original texts are unchanged", ORIGINAL_BODIES, original.map { it.body })
    }

    // 22
    @Test fun aTurkishConfigurationKeepsTheSetupTopicsEnglish() {
        val processLocale = Locale.getDefault()
        val turkish = ManualSearchNativeFixture.resourcesIn("tr-TR")
        assertEquals("prerequisite: the resources are configured for Turkish", "tr",
            turkish.configuration.locales[0].language)
        val setup = bundled(turkish).topics.filter { it.id in SETUP_IDS }
        assertEquals("the six setup ids in order", SETUP_IDS, setup.map { it.id })
        assertEquals("the setup titles in English, exactly", TITLES.subList(8, 14), setup.map { it.title })
        assertEquals("the setup texts in English, exactly", BODIES.subList(8, 14), setup.map { it.body })
        assertEquals("the process locale is untouched", processLocale, Locale.getDefault())
    }

    // 23
    @Test fun twoFreshCatalogsAreTheSame() {
        val first = bundled().topics
        val second = bundled().topics
        assertEquals("two catalogs from the same resources hold the same topics", first, second)
        assertEquals("both hold the sixty titles, exactly", ALL_TITLES, second.map { it.title })
    }

    // 24
    @Test fun noTwoTopicsShareAnIdOrATitle() {
        val topics = bundled().topics
        assertEquals("sixty distinct ids", 60, topics.map { it.id }.toSet().size)
        assertEquals("sixty distinct titles", 60, topics.map { it.title }.toSet().size)
        val plain = Regex("manual\\.[a-z_]+")
        assertEquals("every id is plain and stable", CATALOG_IDS, topics.map { it.id }.filter { it.matches(plain) })
    }

    private companion object {
        val ORIGINAL_TITLES = listOf(ManualHelpText.HOME_TITLE, ManualHelpText.LEAVING_TITLE,
            ManualHelpText.ARRANGE_TITLE, ManualHelpText.KEEP_TITLE, ManualHelpText.REMEMBERING_TITLE,
            ManualHelpText.NOT_REMEMBERED_TITLE, ManualHelpText.UNCONFIRMED_TITLE, ManualHelpText.UNAVAILABLE_TITLE,
            ManualHelpText.ARTWORK_TITLE)
        val ORIGINAL_BODIES = listOf(ManualHelpText.HOME, ManualHelpText.LEAVING, ManualHelpText.ARRANGE,
            ManualHelpText.KEEP, ManualHelpText.REMEMBERING, ManualHelpText.NOT_REMEMBERED, ManualHelpText.UNCONFIRMED,
            ManualHelpText.UNAVAILABLE, ManualHelpText.ARTWORK)
        val SETUP_TITLES = listOf(ManualSetupText.FOLDERS_TITLE, ManualSetupText.SCANNING_TITLE,
            ManualSetupText.CONTROLLER_TITLE, ManualSetupText.VOICE_TITLE, ManualSetupText.SCRAPER_TITLE,
            ManualSetupText.APPEARANCE_TITLE)
        val SETUP_BODIES = listOf(ManualSetupText.FOLDERS, ManualSetupText.SCANNING, ManualSetupText.CONTROLLER,
            ManualSetupText.VOICE, ManualSetupText.SCRAPER, ManualSetupText.APPEARANCE)

        /** All fifteen in reading order: the eight topics before the setup topics, the six, then artwork. */
        val TITLES = ORIGINAL_TITLES.dropLast(1) + SETUP_TITLES + ORIGINAL_TITLES.last()
        val BODIES = ORIGINAL_BODIES.dropLast(1) + SETUP_BODIES + ORIGINAL_BODIES.last()

        /** All thirty-five titles in reading order: the fifteen, then the twenty appended (baseline 533). */
        val ALL_TITLES = TITLES + APPENDED_TITLES
    }
}
