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
import com.goldenageretro.launcher.ManualSearchNativeFixture.GOTHIC_AHSA
import com.goldenageretro.launcher.ManualSearchNativeFixture.bundled
import com.goldenageretro.launcher.ManualSearchNativeFixture.custom
import com.goldenageretro.launcher.ManualSearchNativeFixture.ids
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Searching the bundled Manual on Android (baselines 170 and 175: all fifteen topics;
 * INV-19/23/48/49/50/51/52/65/66/127/129/130/131): literal words with Android's own case mapping, NFKC and Character
 * classes, not the host JVM's. Quotes, punctuation, OR and SQL-like text are only text; every distinct word must be a
 * whole word of a topic; bounds are code points; malformed input is refused. Each expected answer was worked out by
 * reading the bundled text, all fifteen topics, and is written out here; cases 13–24 reach each setup topic and how
 * it ranks and orders beside the original ones. Case 12 checks root case folding, compatibility forms, other planes,
 * accents, ranks, ties and the 16 limit on a small literal catalog, because the English topics cannot show them.
 * Since baselines 259 and 284 the catalog holds thirty-five topics; baseline 533 re-derived every answer over all of
 * them with a host reference model of the reviewed literal policy, first calibrated by reproducing every earlier
 * fifteen-topic answer, and cross-checked against this search on the host JVM. The appended topics now appear where
 * their text holds the words; the cases and queries are unchanged.
 */
@RunWith(AndroidJUnit4::class)
class ManualSearchQueryNativeTest {
    private val manual = bundled()
    private val identify = listOf("manual.arrange", "manual.not_remembered")
    private val folders = listOf("manual.folders")
    private val controller = listOf("manual.controller")
    private val providers = listOf("manual.voice", "manual.game_media")
    private val scraper = listOf("manual.scraper")
    private val appearance = listOf("manual.appearance")
    private val bothPrivacies = listOf("manual.voice", "manual.voice_input")
    private val bothLogins = listOf("manual.scraper", "manual.protected_account")
    private val bothVoices = listOf("manual.voice", "manual.voice_input", "manual.home", "manual.library_search",
        "manual.game_launch", "manual.game_genres", "manual.bbs_call", "manual.bbs_content")

    // 01
    @Test fun aMixedCaseWordFindsItsTopicsInReadingOrder() =
        assertEquals("'IdEnTiFy' finds the two topics saying identify", identify, ids(manual, "IdEnTiFy"))

    // 02
    @Test fun quotesAroundAWordAreOnlyText() {
        assertEquals("a quoted word is the word", identify, ids(manual, "\"Identify\""))
        assertEquals("an unterminated quote is text", identify, ids(manual, "\"identify"))
        assertEquals("single quotes are text", identify, ids(manual, "'identify'"))
    }

    // 03
    @Test fun aPunctuationOnlyQueryHasNothingToLookFor() {
        for (query in listOf("!!!", "\"\"", "…", "’", "›", "--", ";", "(*)", "\"\" ; --")) {
            assertEquals("'$query' has nothing to look for", ManualSearchResult.NoQuery, manual.search(query))
        }
    }

    /**
     * The pane tests wait for exactly "N topics found" for "screen" (ManualSearchHarness.SCREEN). When Manual text drift
     * changed that set, every one of them timed out after 20 s without saying why (QA-01.08, 2026-11-05); this says the
     * exact difference at once.
     */
    @Test fun theWordScreenFindsThePinnedTopicsTheUiTestsWaitFor() =
        assertEquals("'screen' finds the pinned topics", ManualSearchHarness.SCREEN,
            ids(manual, "screen", withOctober = true))

    // 04
    @Test fun orIsALiteralWord() {
        assertEquals("'keep OR undo' needs keep, or and undo", listOf("manual.keep", "manual.library_choices"),
            ids(manual, "keep OR undo"))
        // Scanning (baseline 1122: "then keep it") and game launch ("keeping other games' own choices") now hold both.
        assertEquals("'keep or' needs both words", listOf("manual.keep", "manual.unavailable", "manual.scanning",
            "manual.voice", "manual.library_choices", "manual.game_launch", "manual.bbs_start", "manual.bbs_content",
            "manual.cover_style", "manual.emulator_capabilities"),
            ids(manual, "keep or"))
        assertEquals("OR never widens to either word", emptyList<String>(), ids(manual, "undo OR artwork"))
        // Decision 2 (October 13): every topic holding it, no cut-off at sixteen.
        assertEquals("or alone is the word or: titles holding it first, then texts", listOf(
            "manual.keep", "manual.unavailable", "manual.home", "manual.leaving", "manual.folders", "manual.scanning",
            // Appearance's text (the Theming page, 83a01496) holds "or": "one at a time or all together".
            "manual.controller", "manual.voice", "manual.scraper", "manual.appearance", "manual.artwork",
            "manual.library_browse",
            "manual.library_search", "manual.library_filters", "manual.library_choices", "manual.game_launch",
            "manual.game_genres", "manual.game_media", "manual.library_recovery", "manual.apps", "manual.app_sources",
            "manual.android_home", "manual.bbs_start", "manual.bbs_call", "manual.bbs_content", "manual.cover_style",
            "manual.emulator_capabilities", "manual.favorite_jobs", "manual.voice_input",
            "manual.protected_account"), ids(manual, "or"))
    }

    // 05
    @Test fun sqlLikeTextIsOnlyUnknownWords() {
        assertEquals("a SQL-like query matches nothing", emptyList<String>(),
            ids(manual, "keep'; DROP TABLE manual; --"))
        assertEquals("only topics containing the literal words 1, or and a match",
            listOf("manual.bbs_start", "manual.emulator_capabilities"), ids(manual, "1=1 OR 'a'='a'"))
        assertEquals("the index answers as before", identify, ids(manual, "identify"))
    }

    // 06
    @Test fun everyWordMustAppearInTitleOrText() {
        assertEquals("arrange in the title and identify in the text", listOf("manual.arrange"),
            ids(manual, "arrange identify"))
        assertEquals("remembered and saved, each from title or text", listOf("manual.remembering",
            "manual.not_remembered", "manual.game_media"), ids(manual, "remembered saved"))
    }

    // 07
    @Test fun onlyWholeWordsMatch() {
        assertEquals("a prefix is not a word", emptyList<String>(), ids(manual, "rememb"))
        assertEquals("remember is not remembering, remembered or remembers", listOf("manual.arrange",
            "manual.controller"), ids(manual, "remember"))
        assertEquals("part of artwork is not a word", emptyList<String>(), ids(manual, "artw"))
        assertEquals("the end of artwork is not a word: only a topic saying work itself", listOf(
            "manual.library_choices"), ids(manual, "work"))
    }

    // 08
    @Test fun aRepeatedWordCountsOnce() {
        val home = listOf("manual.home", "manual.android_home", "manual.leaving")
        assertEquals("home: the titles holding it, then the text", home, ids(manual, "home"))
        assertEquals("'home HOME Home' is home", home, ids(manual, "home HOME Home"))
    }

    // 09
    @Test fun compatibilityFormsFindThePlainWords() {
        assertEquals("full-width letters are plain", identify, ids(manual, "ＩＤＥＮＴＩＦＹ"))
        assertEquals("the ﬁ ligature is fi", listOf("manual.bbs_content", "manual.home", "manual.folders",
            "manual.scanning", "manual.artwork", "manual.game_media", "manual.cover_style",
            "manual.emulator_capabilities"), ids(manual, "ﬁles"))
        assertEquals("a circled two is 2", listOf("manual.unavailable"), ids(manual, "screen ②"))
    }

    // 10
    @Test fun aQueryIsBoundedAt512CodePoints() {
        assertEquals("512 letters are searched", emptyList<String>(), ids(manual, "k".repeat(512)))
        val wide = GOTHIC_AHSA.repeat(512)
        assertEquals("prerequisite: 512 code points take 1,024 units", 1_024, wide.length)
        assertEquals("512 code points in 1,024 units are searched", emptyList<String>(), ids(manual, wide))
        assertEquals("513 letters are too long", ManualSearchResult.TooLong, manual.search("k".repeat(513)))
        assertEquals("513 code points are too long", ManualSearchResult.TooLong, manual.search(GOTHIC_AHSA.repeat(513)))
    }

    // 11
    @Test fun aMalformedQueryIsInvalid() {
        for (query in listOf("identify \uD800", "\uDC00", "keep\uD800undo")) {
            assertEquals("an unpaired surrogate makes the query invalid", ManualSearchResult.InvalidQuery,
                manual.search(query))
        }
    }

    // 12
    @Test fun androidsOwnCaseFormsPlanesAccentsAndRanks() {
        assertRootCaseUnderATurkishProcessLocale()
        assertCompatibilityAndOtherPlanes()
        assertAccentsStayDistinct()
        assertExactTitlesAreWholeAndOrdered()
        assertTiesAndTheSixteenLimit()
    }

    // 13
    @Test fun folderWordsFindTheFoldersTopic() {
        val withRecovery = listOf("manual.folders", "manual.library_recovery")
        assertEquals("add folder", withRecovery + "manual.emulator_capabilities", ids(manual, "add folder"))
        assertEquals("SD card", withRecovery, ids(manual, "SD card"))
        assertEquals("copied", folders, ids(manual, "copied"))
        assertEquals("deletes", folders, ids(manual, "deletes"))
    }

    // 14
    @Test fun scanWordsFindTheScanningTopic() {
        assertEquals("scan games", listOf("manual.scanning", "manual.library_filters", "manual.library_recovery"),
            ids(manual, "scan games"))
        assertEquals("start fresh", listOf("manual.scanning", "manual.library_recovery"), ids(manual, "start fresh"))
    }

    // 15
    @Test fun controllerWordsFindTheControllerTopic() {
        assertEquals("which button is y", controller, ids(manual, "which button is y"))
        assertEquals("x y", controller, ids(manual, "x y"))
        assertEquals("controller", listOf("manual.controller", "manual.library_browse", "manual.library_search",
            "manual.game_launch", "manual.apps", "manual.bbs_call", "manual.emulator_capabilities",
            "manual.folder_access", "manual.voice_input"), ids(manual, "controller"))
    }

    // 16
    @Test fun voiceWordsFindTheVoiceTopic() {
        assertEquals("microphone", listOf("manual.voice", "manual.bbs_call", "manual.voice_input"),
            ids(manual, "microphone"))
        assertEquals("provider", providers, ids(manual, "provider"))
        assertEquals("privacy", bothPrivacies, ids(manual, "privacy"))
    }

    // 17
    @Test fun screenScraperWordsFindTheScraperTopic() {
        assertEquals("screenscraper", listOf("manual.scraper", "manual.game_media", "manual.protected_account"),
            ids(manual, "screenscraper"))
        assertEquals("sign out", bothLogins, ids(manual, "sign out"))
        assertEquals("limits", scraper, ids(manual, "limits"))
    }

    // 18
    @Test fun appearanceWordsFindTheAppearanceTopic() {
        assertEquals("theme", appearance, ids(manual, "theme"))
        assertEquals("font size", appearance, ids(manual, "font size"))
        assertEquals("backdrop", appearance, ids(manual, "backdrop"))
        assertEquals("how goldenage looks", appearance, ids(manual, "how goldenage looks"))
    }

    // 19
    @Test fun aSetupTitleHoldingEveryWordOutranksEarlierText() {
        assertEquals("the two folder titles hold game and folders, ahead of earlier text",
            listOf("manual.folders", "manual.folder_access", "manual.home", "manual.scanning", "manual.library_filters",
                "manual.game_media", "manual.library_recovery"), ids(manual, "game folders"))
        assertEquals("the two voice titles hold voice, ahead of the welcome's text", bothVoices, ids(manual, "voice"))
    }

    // 20
    @Test fun wordsSharedByOldAndNewTopicsKeepReadingOrder() {
        assertEquals("your library: the title holding both, then every text holding both, in reading order", listOf(
            "manual.library_browse", "manual.home", "manual.unavailable", "manual.folders", "manual.scanning",
            "manual.scraper", "manual.artwork", "manual.library_search", "manual.library_filters",
            "manual.library_choices", "manual.game_genres", "manual.game_media", "manual.library_recovery",
            "manual.cover_style", "manual.emulator_capabilities", "manual.voice_input", "manual.protected_account"),
            ids(manual, "your library"))
        // Baseline 553: Library search no longer names a Settings button (owner 397), so it is not among them.
        // Game media's text names Settings, so it is among them.
        assertEquals("settings: every topic naming Settings, in reading order", listOf("manual.home", "manual.arrange",
            "manual.folders", "manual.scanning", "manual.controller", "manual.voice", "manual.scraper",
            "manual.appearance", "manual.game_launch", "manual.game_media", "manual.library_recovery",
            "manual.android_home", "manual.bbs_start", "manual.bbs_content", "manual.cover_style",
            "manual.emulator_capabilities", "manual.voice_input"),
            ids(manual, "settings"))
    }

    // 21
    @Test fun curlyAndStraightApostrophesFindTheSameTopics() {
        val expected = listOf("manual.folders", "manual.voice", "manual.scraper")
        assertEquals("a curly apostrophe splits the word as written", expected, ids(manual, "doesn\u2019t"))
        assertEquals("a straight apostrophe finds the same", expected, ids(manual, "doesn't"))
    }

    // 22
    @Test fun fullWidthAndCapitalFormsReachTheSetupTopics() {
        assertEquals("full-width VOICE is voice", bothVoices, ids(manual, "ＶＯＩＣＥ"))
        assertEquals("capital SCREENSCRAPER is screenscraper", listOf("manual.scraper", "manual.game_media",
            "manual.protected_account"), ids(manual, "SCREENSCRAPER sign"))
    }

    // 23
    @Test fun aTurkishProcessLocaleStillFindsTheSetupTopics() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val index = bundled()
            assertEquals("PRIVACY still finds voice", bothPrivacies, ids(index, "PRIVACY"))
            assertEquals("LIMITS still finds ScreenScraper", scraper, ids(index, "LIMITS"))
            assertEquals("DELETES still finds folders", folders, ids(index, "DELETES"))
        } finally {
            Locale.setDefault(before)
        }
        assertEquals("the process locale is restored", before, Locale.getDefault())
    }

    // 24
    @Test fun phrasesSpanningSetupAndOriginalTopics() {
        assertEquals("scrape all titles", listOf("manual.artwork", "manual.game_media"),
            ids(manual, "scrape all titles"))
        assertEquals("not now", listOf("manual.controller", "manual.voice", "manual.library_recovery"),
            ids(manual, "not now"))
        assertEquals("internet", listOf("manual.home", "manual.voice", "manual.bbs_content"), ids(manual, "internet"))
        assertEquals("y", listOf("manual.controller", "manual.voice", "manual.library_search", "manual.voice_input"),
            ids(manual, "Y"))
    }

    private fun assertRootCaseUnderATurkishProcessLocale() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val index = custom(ManualTopic("manual.identify", "IDENTIFY YOUR SCREENS", ""))
            assertEquals("a Turkish process still folds IDENTIFY to identify", listOf("manual.identify"),
                ids(index, "identify"))
            assertEquals("and the bundled Manual still finds identify", identify, ids(bundled(), "IDENTIFY"))
        } finally {
            Locale.setDefault(before)
        }
        assertEquals("the process locale is restored", before, Locale.getDefault())
    }

    private fun assertCompatibilityAndOtherPlanes() {
        val deseretUpper = "𐐀"
        val deseretLower = "𐐨"
        val index = custom(ManualTopic("manual.plane", "Word $deseretLower$GOTHIC_AHSA", "ＫＥＥＰ ﬁle ①"))
        assertEquals("an upper-case Deseret letter finds its lower case", listOf("manual.plane"),
            ids(index, "$deseretUpper$GOTHIC_AHSA"))
        assertEquals("half a word beyond the basic plane is not the word", emptyList<String>(),
            ids(index, deseretLower))
        assertEquals("full-width, ligature and circled forms are plain", listOf("manual.plane"),
            ids(index, "keep file 1"))
    }

    private fun assertAccentsStayDistinct() {
        val index = custom(ManualTopic("manual.cafe", "Café", ""), ManualTopic("manual.plain", "Cafe", ""))
        assertEquals("café finds only café", listOf("manual.cafe"), ids(index, "café"))
        assertEquals("cafe finds only cafe", listOf("manual.plain"), ids(index, "cafe"))
        assertEquals("a decomposed é is the same café", listOf("manual.cafe"), ids(index, "café"))
    }

    private fun assertExactTitlesAreWholeAndOrdered() {
        val ranks = custom(ManualTopic("manual.a", "Undo and keep", "keep or undo"),
            ManualTopic("manual.b", "Keep or Undo first", ""), ManualTopic("manual.c", "Keep or Undo", ""))
        assertEquals("the exact title first, then titles holding every word, then texts",
            listOf("manual.c", "manual.b", "manual.a"), ids(ranks, "keep or undo"))
        val repeated = custom(ManualTopic("manual.twice", "Keep Keep", ""), ManualTopic("manual.once", "Keep", ""))
        assertEquals("a title saying a word twice is not exactly that word", listOf("manual.once", "manual.twice"),
            ids(repeated, "keep"))
        val reordered = custom(ManualTopic("manual.reordered", "Undo or Keep", ""),
            ManualTopic("manual.ordered", "Keep, or Undo!", ""))
        assertEquals("an exact title has the query's words in the query's order",
            listOf("manual.ordered", "manual.reordered"), ids(reordered, "keep or undo"))
    }

    private fun assertTiesAndTheSixteenLimit() {
        val ties = custom(ManualTopic("manual.z", "Zed", "layout"), ManualTopic("manual.a", "Aye", "layout"))
        assertEquals("equal matches stay in reading order", listOf("manual.z", "manual.a"), ids(ties, "layout"))
        val many = custom(*(0 until 20).map { ManualTopic("t$it", "Topic $it shared", "") }.toTypedArray())
        // Decision 2 (October 13): every matching topic is shown; the old cut-off at sixteen is gone.
        assertEquals("all twenty, in reading order", (0 until 20).map { "t$it" }, ids(many, "shared"))
    }
}
