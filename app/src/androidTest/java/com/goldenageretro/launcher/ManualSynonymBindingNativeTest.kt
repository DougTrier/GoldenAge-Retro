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
import com.goldenageretro.launcher.ManualSynonymNativeFixture.assertBinding
import com.goldenageretro.launcher.ManualSynonymNativeFixture.bundled
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Each of the fifteen bundled English topics' reviewed phrases on Android (baseline 177; INV-09/48/50/52/130): the
 * phrases are exactly the reviewed ones, in order, and each answers its literal topics first and then the phrase's
 * own topic, in reading order, each once. The answers were worked out by the host reference model over the bundled
 * text (`analysis/review177.py`), never by running this search; cases are in the Manual's reading order.
 *
 * Since baselines 259 and 284 the catalog appends twenty topics, each with its own reviewed phrases. Baseline 533
 * re-derived every answer over all thirty-five topics with a host reference model of the reviewed literal and
 * whole-phrase policy, calibrated by reproducing every earlier fifteen-topic answer and cross-checked against this
 * search on the host JVM. Cases 01–15 keep the original fifteen topics and their phrases exactly, with answers that
 * now include the appended topics whose text holds the words; cases 16–35 append the twenty topics' phrases in the
 * same form.
 *
 * Baseline 553 rewrote the Library search, narrowing, count and Select help for the owner 397/399 Library (no search
 * scope buttons, no Showing line or Show all). Six answers moved with that text and were re-derived the same way,
 * still exact: help (the removed Help button), all platforms, letters, hidden games, empty library, choose folder.
 */
@RunWith(AndroidJUnit4::class)
class ManualSynonymBindingNativeTest {
    private val search = bundled()

    // 01
    @Test fun theHomePhrasesFindTheirAnswers() = assertBinding(search, "manual.home",
        listOf("help", "manual", "guide", "getting started"),
        listOf(
            listOf("manual.home"),
            listOf("manual.game_media", "manual.home"),
            listOf("manual.home"),
            listOf("manual.home")
        ))

    // 02
    @Test fun theLeavingPhrasesFindTheirAnswers() = assertBinding(search, "manual.leaving",
        listOf("quit game", "exit game", "return to launcher", "emulator menu"),
        listOf(
            listOf("manual.leaving"),
            listOf("manual.leaving", "manual.emulator_capabilities"),
            listOf("manual.leaving"),
            listOf("manual.leaving", "manual.game_launch", "manual.emulator_capabilities")
        ))

    // 03
    @Test fun theArrangePhrasesFindTheirAnswers() = assertBinding(search, "manual.arrange",
        listOf("second screen", "dual screen", "top screen", "bottom screen", "screen numbers"),
        listOf(
            listOf("manual.arrange"),
            listOf("manual.arrange"),
            listOf("manual.library_browse", "manual.library_search", "manual.apps", "manual.arrange"),
            listOf("manual.library_browse", "manual.arrange"),
            listOf("manual.arrange")
        ))

    // 04
    @Test fun theKeepPhrasesFindTheirAnswers() = assertBinding(search, "manual.keep",
        listOf("layout preview", "undo layout", "preview timeout", "keep layout"),
        listOf(
            listOf("manual.keep", "manual.not_remembered"),
            listOf("manual.keep"),
            listOf("manual.keep"),
            listOf("manual.keep", "manual.not_remembered", "manual.unavailable")
        ))

    // 05
    @Test fun theRememberingPhrasesFindTheirAnswers() = assertBinding(search, "manual.remembering",
        listOf("saving layout", "pending layout", "is it saved"),
        listOf(
            listOf("manual.remembering"),
            listOf("manual.remembering"),
            listOf("manual.remembering", "manual.unconfirmed", "manual.unavailable", "manual.library_choices",
                "manual.game_launch", "manual.game_media", "manual.library_recovery",
                "manual.app_sources", "manual.emulator_capabilities")
        ))

    // 06
    @Test fun theNotRememberedPhrasesFindTheirAnswers() = assertBinding(search, "manual.not_remembered",
        listOf("layout not saved", "failed save", "try again layout"),
        listOf(
            listOf("manual.unavailable", "manual.not_remembered"),
            listOf("manual.bbs_start", "manual.not_remembered"),
            listOf("manual.not_remembered")
        ))

    // 07
    @Test fun theUnconfirmedPhrasesFindTheirAnswers() = assertBinding(search, "manual.unconfirmed",
        listOf("unknown save", "check saved layout", "unconfirmed layout"),
        listOf(
            listOf("manual.unconfirmed"),
            listOf("manual.unconfirmed"),
            listOf("manual.unconfirmed")
        ))

    // 08
    @Test fun theUnavailablePhrasesFindTheirAnswers() = assertBinding(search, "manual.unavailable",
        listOf("missing screen", "storage unavailable", "lost second screen", "screen disconnected"),
        listOf(
            listOf("manual.apps", "manual.emulator_capabilities", "manual.voice_input", "manual.unavailable"),
            listOf("manual.library_recovery", "manual.bbs_content", "manual.unavailable"),
            listOf("manual.unavailable"),
            listOf("manual.voice_input", "manual.unavailable")
        ))

    // 09
    @Test fun theFoldersPhrasesFindTheirAnswers() = assertBinding(search, "manual.folders",
        listOf("import games", "add games", "where are my games", "sd card", "game directory"),
        listOf(
            listOf("manual.emulator_capabilities", "manual.folders"),
            listOf("manual.folders", "manual.library_choices", "manual.library_recovery",
                "manual.emulator_capabilities", "manual.favorite_jobs"),
            listOf("manual.folders"),
            listOf("manual.folders", "manual.library_recovery"),
            listOf("manual.bbs_start", "manual.folders")
        ))

    // 10
    @Test fun theScanningPhrasesFindTheirAnswers() = assertBinding(search, "manual.scanning",
        listOf("scanning stuck", "scan progress", "incomplete scan", "find games", "start fresh scan"),
        listOf(
            listOf("manual.scanning"),
            listOf("manual.scanning"),
            listOf("manual.scanning"),
            listOf("manual.game_genres", "manual.voice_input", "manual.scanning"),
            listOf("manual.scanning", "manual.library_recovery")
        ))

    // 11
    @Test fun theControllerPhrasesFindTheirAnswers() = assertBinding(search, "manual.controller",
        listOf("gamepad", "d pad", "remap buttons", "nintendo buttons", "xbox buttons", "which button"),
        listOf(
            listOf("manual.controller"),
            listOf("manual.library_browse", "manual.voice_input", "manual.controller"),
            listOf("manual.controller"),
            listOf("manual.emulator_capabilities", "manual.controller"),
            listOf("manual.controller"),
            listOf("manual.controller")
        ))

    // 12
    @Test fun theVoicePhrasesFindTheirAnswers() = assertBinding(search, "manual.voice",
        listOf("talk", "speak", "microphone", "hold y", "speech privacy"),
        listOf(
            listOf("manual.library_search", "manual.voice"),
            listOf("manual.voice"),
            listOf("manual.voice", "manual.bbs_call", "manual.voice_input"),
            listOf("manual.voice", "manual.library_search", "manual.voice_input"),
            listOf("manual.voice_input", "manual.voice")
        ))

    // 13
    @Test fun theScraperPhrasesFindTheirAnswers() = assertBinding(search, "manual.scraper",
        listOf("login", "account", "sign in", "sign out", "protected login", "scrape limit"),
        listOf(
            listOf("manual.protected_account", "manual.scraper"),
            listOf("manual.home", "manual.scraper", "manual.game_media", "manual.protected_account"),
            listOf("manual.scraper", "manual.game_media", "manual.protected_account"),
            listOf("manual.scraper", "manual.protected_account"),
            listOf("manual.protected_account", "manual.scraper"),
            listOf("manual.game_media", "manual.scraper")
        ))

    // 14
    @Test fun theAppearancePhrasesFindTheirAnswers() = assertBinding(search, "manual.appearance",
        listOf("theme", "colours", "skin", "bigger text", "wallpaper"),
        listOf(
            listOf("manual.appearance"),
            listOf("manual.appearance"),
            listOf("manual.appearance"),
            listOf("manual.appearance"),
            listOf("manual.appearance")
        ))

    // 15
    @Test fun theArtworkPhrasesFindTheirAnswers() = assertBinding(search, "manual.artwork",
        listOf("missing covers", "box art", "cover images", "download art", "art sources"),
        listOf(
            listOf("manual.artwork"),
            listOf("manual.scraper", "manual.game_media", "manual.artwork"),
            listOf("manual.artwork"),
            listOf("manual.artwork"),
            listOf("manual.game_media", "manual.artwork")
        ))

    // 16
    @Test fun theLibraryBrowsePhrasesFindTheirAnswers() = assertBinding(search, "manual.library_browse",
        listOf("browse games", "platform list", "game cards", "all platforms", "change platform", "game details"),
        listOf(
            listOf("manual.game_media", "manual.library_browse"),
            // Game media's text says "the list under the game's title" and names every platform, so it is found too.
            listOf("manual.artwork", "manual.library_browse", "manual.library_search", "manual.library_filters",
                "manual.library_choices", "manual.game_launch", "manual.game_media"),
            listOf("manual.library_browse", "manual.library_search", "manual.library_recovery", "manual.folder_access"),
            // Game media's text names all platforms (its sidebar row), so it is found too.
            listOf("manual.library_browse", "manual.library_search", "manual.library_filters",
                "manual.library_choices", "manual.game_media"),
            listOf("manual.library_filters", "manual.library_choices", "manual.game_launch",
                "manual.emulator_capabilities", "manual.library_browse"),
            listOf("manual.leaving", "manual.scraper", "manual.library_browse", "manual.library_choices",
                "manual.game_launch", "manual.game_genres", "manual.game_media",
                "manual.emulator_capabilities", "manual.protected_account")
        ))

    // 17
    @Test fun theLibrarySearchPhrasesFindTheirAnswers() = assertBinding(search, "manual.library_search",
        listOf("search games", "find a game", "letters", "sort a to z", "restore ranking", "search scope",
            "go to page"),
        listOf(
            listOf("manual.voice", "manual.library_search", "manual.library_filters", "manual.game_launch",
                "manual.game_genres", "manual.library_recovery", "manual.voice_input"),
            listOf("manual.game_genres", "manual.voice_input", "manual.library_search"),
            listOf("manual.library_browse", "manual.library_search", "manual.library_filters"),
            listOf("manual.library_search"),
            listOf("manual.library_search"),
            listOf("manual.library_search"),
            listOf("manual.library_search")
        ))

    // 18
    @Test fun theLibraryFiltersPhrasesFindTheirAnswers() = assertBinding(search, "manual.library_filters",
        listOf("show all", "filter", "clear filter", "reset view", "filters reset", "why did my list change"),
        listOf(
            // Library search's text (baseline 612) says it can show all matches, so it is found too.
            listOf("manual.library_search", "manual.library_filters", "manual.library_choices", "manual.game_media",
                "manual.apps", "manual.android_home"),
            listOf("manual.library_filters"),
            listOf("manual.library_filters"),
            listOf("manual.library_filters"),
            listOf("manual.library_filters"),
            listOf("manual.library_filters")
        ))

    // 19
    @Test fun theLibraryChoicesPhrasesFindTheirAnswers() = assertBinding(search, "manual.library_choices",
        listOf("favorite", "remove favorite", "hide game", "hidden games", "show game again", "unhide",
            "hide platform"),
        listOf(
            listOf("manual.library_browse", "manual.library_filters", "manual.library_choices", "manual.favorite_jobs"),
            listOf("manual.library_choices"),
            listOf("manual.artwork", "manual.library_filters", "manual.library_choices"),
            listOf("manual.library_choices", "manual.library_browse", "manual.library_search",
                "manual.library_filters"),
            listOf("manual.library_filters", "manual.library_choices", "manual.library_recovery"),
            listOf("manual.library_choices"),
            listOf("manual.artwork", "manual.library_filters", "manual.library_choices")
        ))

    // 20
    @Test fun theGameLaunchPhrasesFindTheirAnswers() = assertBinding(search, "manual.game_launch",
        listOf("play game", "play with", "choose emulator", "game wont start", "emulator not installed",
            "back from game"),
        listOf(
            listOf("manual.leaving", "manual.library_browse", "manual.library_filters", "manual.game_launch",
                "manual.emulator_capabilities"),
            listOf("manual.leaving", "manual.library_browse", "manual.library_filters", "manual.game_launch",
                "manual.emulator_capabilities"),
            listOf("manual.emulator_capabilities", "manual.leaving", "manual.controller", "manual.game_launch"),
            listOf("manual.game_launch"),
            listOf("manual.game_launch", "manual.emulator_capabilities"),
            listOf("manual.leaving", "manual.library_choices", "manual.library_recovery", "manual.bbs_start",
                "manual.cover_style", "manual.emulator_capabilities", "manual.game_launch")
        ))

    // 21
    @Test fun theGameGenresPhrasesFindTheirAnswers() = assertBinding(search, "manual.game_genres",
        listOf("genres", "edit genres", "use metadata", "no genre", "genre not saved", "check saved choice"),
        listOf(
            // Game media's text names Genres from ScreenScraper, so it is found too.
            listOf("manual.game_genres", "manual.game_media"),
            listOf("manual.game_genres"),
            listOf("manual.game_genres"),
            // Game media's text holds "no" and genre, so it is found too.
            listOf("manual.game_genres", "manual.game_media"),
            listOf("manual.game_genres"),
            listOf("manual.unconfirmed", "manual.library_choices", "manual.game_genres",
                "manual.emulator_capabilities")
        ))

    // 22
    @Test fun theGameMediaPhrasesFindTheirAnswers() = assertBinding(search, "manual.game_media",
        listOf("screenscraper", "scrape game", "scrape all titles", "game manual", "my own artwork", "fan art",
            "media choices"),
        listOf(
            listOf("manual.scraper", "manual.game_media", "manual.protected_account"),
            listOf("manual.artwork", "manual.game_media"),
            listOf("manual.artwork", "manual.game_media"),
            listOf("manual.game_media"),
            listOf("manual.game_media"),
            listOf("manual.game_media"),
            listOf("manual.game_media")
        ))

    // 23
    @Test fun theLibraryRecoveryPhrasesFindTheirAnswers() = assertBinding(search, "manual.library_recovery",
        listOf("library unavailable", "game not on device", "folder unavailable", "library paused", "scan stopped",
            "empty library", "nothing matches"),
        listOf(
            // Game launch's text says "its folder is unavailable" and names an emulator's own library, so it is found.
            listOf("manual.game_launch", "manual.library_recovery", "manual.cover_style", "manual.voice_input"),
            // Controller setup now also contains every word of "game not on device".
            listOf("manual.controller", "manual.voice", "manual.library_search", "manual.library_choices",
                "manual.game_launch", "manual.library_recovery", "manual.bbs_start",
                "manual.emulator_capabilities"),
            listOf("manual.game_launch", "manual.library_recovery", "manual.bbs_content"),
            listOf("manual.library_choices", "manual.library_recovery"),
            listOf("manual.scanning", "manual.library_recovery"),
            listOf("manual.unavailable", "manual.folders", "manual.library_filters", "manual.library_recovery"),
            listOf("manual.library_search", "manual.library_recovery")
        ))

    // 24
    @Test fun theAppsPhrasesFindTheirAnswers() = assertBinding(search, "manual.apps",
        listOf("installed apps", "android apps", "app actions", "app info", "uninstall app", "missing app",
            "refresh apps", "work profile apps"),
        listOf(
            listOf("manual.apps", "manual.app_sources", "manual.android_home", "manual.emulator_capabilities"),
            listOf("manual.apps", "manual.app_sources", "manual.android_home", "manual.emulator_capabilities"),
            listOf("manual.apps", "manual.android_home"),
            listOf("manual.apps"),
            listOf("manual.apps"),
            listOf("manual.library_choices", "manual.apps", "manual.app_sources", "manual.emulator_capabilities"),
            listOf("manual.apps", "manual.emulator_capabilities"),
            listOf("manual.apps")
        ))

    // 25
    @Test fun theAppSourcesPhrasesFindTheirAnswers() = assertBinding(search, "manual.app_sources",
        listOf("obtainium", "app sources", "install new apps", "github apps", "update apps", "app source address",
            "untrusted obtainium", "sideload apps"),
        listOf(
            listOf("manual.app_sources"),
            listOf("manual.app_sources"),
            listOf("manual.app_sources"),
            listOf("manual.app_sources"),
            listOf("manual.app_sources"),
            listOf("manual.app_sources"),
            listOf("manual.app_sources"),
            listOf("manual.app_sources")
        ))

    // 26
    @Test fun theAndroidHomePhrasesFindTheirAnswers() = assertBinding(search, "manual.android_home",
        listOf("android home", "default launcher", "other launcher", "exit goldenage", "switch home screen",
            "change default launcher", "home app settings", "leave launcher"),
        listOf(
            listOf("manual.android_home"),
            listOf("manual.android_home", "manual.cover_style"),
            listOf("manual.android_home", "manual.emulator_capabilities"),
            listOf("manual.leaving", "manual.emulator_capabilities", "manual.android_home"),
            listOf("manual.android_home"),
            listOf("manual.android_home"),
            listOf("manual.android_home"),
            listOf("manual.android_home")
        ))

    // 27
    @Test fun theBbsStartPhrasesFindTheirAnswers() = assertBinding(search, "manual.bbs_start",
        listOf("private bbs", "turn on bbs", "bbs number", "let friend in", "bbs caller", "bbs off", "sysop",
            "trusted devices"),
        listOf(
            listOf("manual.bbs_start", "manual.bbs_call", "manual.bbs_content", "manual.folder_access"),
            listOf("manual.bbs_start", "manual.bbs_content"),
            listOf("manual.bbs_start", "manual.bbs_call"),
            // Baseline 663: the getting-started topic explains letting a caller in, from the page and the notification.
            listOf("manual.bbs_start", "manual.bbs_call"),
            listOf("manual.bbs_content", "manual.bbs_start"),
            listOf("manual.bbs_start", "manual.bbs_call", "manual.bbs_content"),
            listOf("manual.bbs_call", "manual.bbs_content", "manual.bbs_start"),
            listOf("manual.bbs_start")
        ))

    // 28
    @Test fun theBbsCallPhrasesFindTheirAnswers() = assertBinding(search, "manual.bbs_call",
        listOf("call a friend", "dial bbs", "connect to bbs", "bbs call waiting", "leave voice message", "bbs busy",
            "bbs not found", "call status"),
        listOf(
            listOf("manual.bbs_start", "manual.bbs_call", "manual.bbs_content"),
            listOf("manual.bbs_call"),
            listOf("manual.bbs_start", "manual.bbs_call", "manual.bbs_content"),
            listOf("manual.bbs_call"),
            listOf("manual.bbs_call", "manual.bbs_content"),
            listOf("manual.bbs_call"),
            listOf("manual.bbs_call"),
            listOf("manual.bbs_call")
        ))

    // 29
    @Test fun theBbsContentPhrasesFindTheirAnswers() = assertBinding(search, "manual.bbs_content",
        listOf("bbs chat", "message boards", "shared files", "download bbs files", "voice mail greeting",
            "private board", "bbs folder", "send file to bbs"),
        listOf(
            listOf("manual.bbs_content"),
            listOf("manual.bbs_content"),
            listOf("manual.bbs_content", "manual.emulator_capabilities"),
            listOf("manual.bbs_content"),
            listOf("manual.bbs_call", "manual.bbs_content"),
            listOf("manual.bbs_start", "manual.bbs_content"),
            listOf("manual.bbs_content", "manual.folder_access"),
            listOf("manual.bbs_content")
        ))

    // 30
    @Test fun theCoverStylePhrasesFindTheirAnswers() = assertBinding(search, "manual.cover_style",
        listOf("cover style", "3d box", "cartridge art", "game covers", "flat cover", "box art style", "disc art",
            "change cover art"),
        listOf(
            listOf("manual.cover_style"),
            listOf("manual.cover_style"),
            listOf("manual.game_media", "manual.cover_style"),
            // Library browsing's own text says "games" and "their covers" since the views and overlays (baselines 1075,
            // 1077): a literal answer beside the phrase's (baseline 1100).
            listOf("manual.library_browse", "manual.cover_style"),
            listOf("manual.cover_style"),
            listOf("manual.cover_style"),
            listOf("manual.game_media", "manual.cover_style"),
            listOf("manual.cover_style")
        ))

    // 31
    @Test fun theEmulatorCapabilitiesPhrasesFindTheirAnswers() = assertBinding(search, "manual.emulator_capabilities",
        listOf("emulator choice", "play with", "retroarch cores", "missing core", "verify cores",
            "recommended emulator", "installed emulators", "core access"),
        listOf(
            listOf("manual.leaving", "manual.game_launch", "manual.emulator_capabilities"),
            listOf("manual.leaving", "manual.library_browse", "manual.library_filters", "manual.game_launch",
                "manual.emulator_capabilities"),
            listOf("manual.emulator_capabilities"),
            listOf("manual.emulator_capabilities"),
            listOf("manual.emulator_capabilities"),
            listOf("manual.emulator_capabilities"),
            listOf("manual.game_launch", "manual.emulator_capabilities"),
            listOf("manual.emulator_capabilities")
        ))

    // 32
    @Test fun theFolderAccessPhrasesFindTheirAnswers() = assertBinding(search, "manual.folder_access",
        listOf("game folders", "folder browser", "sd card games", "system picker", "rom directory", "storage access",
            "choose folder", "add rom folder"),
        listOf(
            listOf("manual.folders", "manual.folder_access", "manual.home", "manual.scanning", "manual.library_filters",
                "manual.game_media", "manual.library_recovery"),
            listOf("manual.folder_access"),
            listOf("manual.folders", "manual.library_recovery", "manual.folder_access"),
            listOf("manual.emulator_capabilities", "manual.folder_access"),
            listOf("manual.folder_access"),
            listOf("manual.bbs_start", "manual.bbs_content", "manual.emulator_capabilities", "manual.folder_access"),
            listOf("manual.folders", "manual.scanning", "manual.controller", "manual.library_browse",
                "manual.library_filters", "manual.game_launch", "manual.library_recovery",
                "manual.bbs_content", "manual.emulator_capabilities", "manual.folder_access"),
            listOf("manual.folder_access")
        ))

    // 33
    @Test fun theFavoriteJobsPhrasesFindTheirAnswers() = assertBinding(search, "manual.favorite_jobs",
        listOf("favorite games", "add all favorites", "favorite progress", "undo favorites", "resume favorites",
            "cancel favorite job", "bulk favorites", "add selected favorites"),
        listOf(
            listOf("manual.library_browse", "manual.library_filters", "manual.library_choices", "manual.favorite_jobs"),
            listOf("manual.library_choices", "manual.favorite_jobs"),
            listOf("manual.favorite_jobs"),
            listOf("manual.library_choices", "manual.favorite_jobs"),
            listOf("manual.library_choices", "manual.favorite_jobs"),
            listOf("manual.library_choices", "manual.favorite_jobs"),
            listOf("manual.favorite_jobs"),
            listOf("manual.library_choices", "manual.favorite_jobs")
        ))

    // 34
    @Test fun theVoiceInputPhrasesFindTheirAnswers() = assertBinding(search, "manual.voice_input",
        listOf("voice search", "microphone permission", "speech recognizer", "voice privacy", "talk button",
            "voice not working", "offline voice", "hold to talk"),
        listOf(
            listOf("manual.voice", "manual.voice_input", "manual.home", "manual.library_search",
                "manual.game_launch", "manual.game_genres"),
            listOf("manual.bbs_call", "manual.voice_input"),
            listOf("manual.voice_input"),
            listOf("manual.voice", "manual.voice_input"),
            listOf("manual.library_search", "manual.voice_input"),
            listOf("manual.voice_input"),
            listOf("manual.voice_input"),
            listOf("manual.library_search", "manual.voice_input")
        ))

    // 35
    @Test fun theProtectedAccountPhrasesFindTheirAnswers() = assertBinding(search, "manual.protected_account",
        listOf("screenscraper login", "sign out", "account password", "scraper account", "optional account", "sign in",
            "account retry", "protected account"),
        listOf(
            listOf("manual.scraper", "manual.protected_account"),
            listOf("manual.scraper", "manual.protected_account"),
            listOf("manual.scraper", "manual.protected_account"),
            listOf("manual.protected_account"),
            listOf("manual.protected_account"),
            listOf("manual.scraper", "manual.game_media", "manual.protected_account"),
            listOf("manual.protected_account"),
            listOf("manual.scraper", "manual.protected_account")
        ))
}
