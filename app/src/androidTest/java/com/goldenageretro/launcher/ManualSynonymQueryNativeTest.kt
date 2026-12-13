/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.app.Instrumentation
import android.content.IntentFilter
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.ManualSearchNativeFixture.CATALOG_IDS
import com.goldenageretro.launcher.ManualSearchNativeFixture.resourcesIn
import com.goldenageretro.launcher.ManualSynonymNativeFixture.bundled
import com.goldenageretro.launcher.ManualSynonymNativeFixture.ids
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Searching the bundled Manual with its English phrases on Android (baseline 177; INV-09/48/49/50/52/89/130):
 * whole phrases in order only, the literal answer first, Android's own width, case and punctuation handling, a
 * Turkish process locale, other device languages that fall back to the English text, each topic once, unchangeable
 * snapshots and answers, no activity started by a query naming an action, and nothing widened by parts, repeats,
 * misspellings or combined phrases. Every expected answer was worked out by the host reference model
 * (`analysis/review177.py`) over the bundled text, never by running this search. Since baselines 259 and 284 the
 * catalog holds thirty-five topics; baseline 533 re-derived every answer over all of them with a host reference model
 * of the same policy, calibrated by reproducing every earlier fifteen-topic answer and cross-checked against this
 * search on the host JVM. The queries are unchanged; the appended topics appear where their text holds the words.
 */
@RunWith(AndroidJUnit4::class)
class ManualSynonymQueryNativeTest {
    private val search = bundled()
    private val arrange = listOf("manual.arrange")
    private val folders = listOf("manual.folders")
    private val talk = listOf("manual.library_search", "manual.voice")
    private val signing = listOf("manual.scraper", "manual.protected_account")
    private val signIn = listOf("manual.scraper", "manual.game_media", "manual.protected_account")
    private val login = listOf("manual.protected_account", "manual.scraper")
    private val dPad = listOf("manual.library_browse", "manual.voice_input", "manual.controller")
    private val saved = listOf("manual.remembering", "manual.unconfirmed", "manual.unavailable",
        "manual.library_choices", "manual.game_launch", "manual.game_media", "manual.library_recovery",
        "manual.app_sources", "manual.emulator_capabilities")

    // 01
    @Test fun aPhraseMustBeWholeAndInOrder() {
        assertEquals("the whole phrase", folders, ids(search, "where are my games"))
        assertEquals("in capitals", folders, ids(search, "WHERE ARE MY GAMES"))
        for (query in listOf("where are my games now", "my games where are", "games my are where",
            "second screen please", "screen second")) {
            assertEquals("'$query' is no phrase and no literal match", emptyList<String>(), ids(search, query))
        }
    }

    // 02
    @Test fun theLiteralAnswerComesFirstAndStaysUnchanged() {
        assertEquals("unavailable says it literally; the phrase adds not remembered after it",
            listOf("manual.unavailable", "manual.not_remembered"), ids(search, "layout not saved"))
        assertEquals("a word that is no phrase keeps its literal answer",
            listOf("manual.unavailable", "manual.home", "manual.leaving", "manual.arrange", "manual.library_browse",
                "manual.library_search", "manual.library_filters", "manual.game_genres", "manual.game_media",
                "manual.apps", "manual.android_home", "manual.bbs_call", "manual.bbs_content",
                "manual.emulator_capabilities", "manual.voice_input"), ids(search, "screen"))
        assertEquals("layout keeps its literal answer", listOf("manual.keep", "manual.remembering",
            "manual.not_remembered", "manual.unconfirmed", "manual.unavailable", "manual.controller"),
            ids(search, "layout"))
    }

    // 03
    @Test fun widthCaseAndPunctuationReachPhrasesAsLiteralWords() {
        val expected = mapOf("ＳＤ ＣＡＲＤ" to listOf("manual.folders", "manual.library_recovery"), "D-PAD" to dPad,
            "d-pad" to dPad, "Hold-Y" to listOf("manual.voice", "manual.library_search", "manual.voice_input"),
            "ｈｅｌｐ" to listOf("manual.home"), "Ｓｅｃｏｎｄ Ｓｃｒｅｅｎ" to arrange,
            "Getting-Started" to listOf("manual.home"), "where   are my\tgames" to folders, "Is It Saved?" to saved)
        for ((query, answer) in expected) assertEquals("'$query'", answer, ids(search, query))
    }

    // 04
    @Test fun aTurkishProcessLocaleStillFindsThePhrases() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val turkish = bundled()
            assertEquals("IS IT SAVED", saved, ids(turkish, "IS IT SAVED"))
            assertEquals("LOGIN", login, ids(turkish, "LOGIN"))
            assertEquals("SIGN IN", signIn, ids(turkish, "SIGN IN"))
            assertEquals("TALK", talk, ids(turkish, "TALK"))
            // Phrase answers whose capital I would become a dotless ı under a Turkish lower case: each phrase's own
            // topic still follows the literal answer.
            assertEquals("MISSING SCREEN", listOf("manual.apps", "manual.emulator_capabilities",
                "manual.voice_input", "manual.unavailable"), ids(turkish, "MISSING SCREEN"))
            assertEquals("FIND GAMES", listOf("manual.game_genres", "manual.voice_input", "manual.scanning"),
                ids(turkish, "FIND GAMES"))
            assertEquals("PENDING LAYOUT", listOf("manual.remembering"), ids(turkish, "PENDING LAYOUT"))
        } finally {
            Locale.setDefault(before)
        }
        assertEquals("the process locale is restored", before, Locale.getDefault())
    }

    // 05
    @Test fun otherDeviceLanguagesFallBackToTheEnglishPhrases() {
        for (tag in listOf("de-DE", "ja-JP", "tr-TR", "ar-EG")) {
            val fallback = bundled(resourcesIn(tag))
            assertEquals("$tag keeps every topic's phrases", CATALOG_IDS, fallback.aliases.keys.toList())
            assertEquals("$tag keeps the same phrases", search.aliases, fallback.aliases)
            assertEquals("$tag: second screen", arrange, ids(fallback, "second screen"))
            assertEquals("$tag: talk", talk, ids(fallback, "talk"))
        }
    }

    // 06
    @Test fun aTopicFoundBothWaysAppearsOnce() {
        assertEquals("sign out", signing, ids(search, "sign out"))
        assertEquals("account: four topics literally, scraper once", listOf("manual.home", "manual.scraper",
            "manual.game_media", "manual.protected_account"), ids(search, "account"))
        assertEquals("keep layout: keep once, first",
            listOf("manual.keep", "manual.not_remembered", "manual.unavailable"), ids(search, "keep layout"))
        assertEquals("is it saved: remembering once", saved, ids(search, "is it saved"))
    }

    // 07
    @Test fun snapshotsAndAnswersCannotBeChanged() {
        assertThrows("the phrase table refuses change", UnsupportedOperationException::class.java) {
            (search.aliases as MutableMap<*, *>).clear()
        }
        assertThrows("a topic's phrases refuse change", UnsupportedOperationException::class.java) {
            (search.aliases.getValue("manual.voice") as MutableList<*>).clear()
        }
        val answer = search.search("talk") as ManualSearchResult.Matches
        assertThrows("an answer refuses change", UnsupportedOperationException::class.java) {
            (answer.topics as MutableList<*>).clear()
        }
        assertEquals("talk still finds voice", talk, ids(search, "talk"))
        assertEquals("the phrase table still has every topic", CATALOG_IDS, search.aliases.keys.toList())
    }

    // 08
    @Test fun aQueryNamingAnActionStartsNothing() {
        val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = instrumentation.addMonitor(null as IntentFilter?, null, false)
        try {
            val expected = mapOf("sign out" to signing, "sign in" to signIn,
                "download art" to listOf("manual.artwork"),
                "start fresh scan" to listOf("manual.scanning", "manual.library_recovery"),
                "remap buttons" to listOf("manual.controller"),
                "bigger text" to listOf("manual.appearance"), "quit game" to listOf("manual.leaving"),
                "exit game" to listOf("manual.leaving", "manual.emulator_capabilities"),
                "return to launcher" to listOf("manual.leaving"))
            for ((query, answer) in expected) assertEquals("'$query' only finds help", answer, ids(search, query))
            instrumentation.waitForIdleSync()
            assertEquals("no activity was started", 0, monitor.hits)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    // 09
    @Test fun nothingWidensBeyondAWholePhrase() {
        for (query in listOf("talk speak", "speak talk", "dual", "dpad", "remap", "help me")) {
            assertEquals("'$query' finds nothing", emptyList<String>(), ids(search, query))
        }
        // Since the Manual's Theming help of October 30 (d0517c3a) "colour" is a whole word of its text: only that literal answer, no
        // phrase's topic added (baseline 1100).
        assertEquals("colour is Theming's literal answer only", listOf("manual.appearance"), ids(search, "colour"))
        // Since baselines 259 and 284 these three are whole words of appended topics: each is only that literal
        // answer, with no phrase's topic added.
        assertEquals("talk talk is talk's literal answer only, not voice", listOf("manual.library_search"),
            ids(search, "talk talk"))
        assertEquals("manual manual is manual's literal answer only, not home", listOf("manual.game_media"),
            ids(search, "manual manual"))
        assertEquals("pad d is its literal answer only, not controller", listOf("manual.library_browse",
            "manual.voice_input"), ids(search, "pad d"))
        assertEquals("colors is a literal word of appearance", listOf("manual.appearance"), ids(search, "colors"))
        // Baseline 553: Library search no longer names a Help button (owner 397), so only the welcome holds help.
        assertEquals("help help is help's literal answer only", listOf("manual.home"), ids(search, "help help"))
        assertEquals("sign out sign is sign out's literal answer", signing, ids(search, "sign out sign"))
        assertEquals("keep OR undo stays literal", listOf("manual.keep", "manual.library_choices"),
            ids(search, "keep OR undo"))
        // Decision 2 (October 13): no cut-off at sixteen; the first sixteen keep their reading order and more follow.
        val or = ids(search, "or")
        // Theming's help has said "or" since October 30 (d0517c3a), so it is among the first sixteen in reading order
        // (baseline 1100).
        assertEquals("or stays the literal word, in reading order", listOf("manual.keep", "manual.unavailable",
            "manual.home", "manual.leaving", "manual.folders", "manual.scanning", "manual.controller", "manual.voice",
            "manual.scraper", "manual.appearance", "manual.artwork", "manual.library_browse", "manual.library_search",
            "manual.library_filters", "manual.library_choices", "manual.game_launch"),
            or.take(16))
        assertTrue("every topic with the word, not only sixteen: $or", or.size > 16 && or.size == or.distinct().size)
    }
}
