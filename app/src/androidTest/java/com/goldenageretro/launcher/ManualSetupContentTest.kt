/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.ManualSetupText.APPEARANCE
import com.goldenageretro.launcher.ManualSetupText.APPEARANCE_TITLE
import com.goldenageretro.launcher.ManualSetupText.CONTROLLER
import com.goldenageretro.launcher.ManualSetupText.CONTROLLER_TITLE
import com.goldenageretro.launcher.ManualSetupText.FOLDERS
import com.goldenageretro.launcher.ManualSetupText.FOLDERS_TITLE
import com.goldenageretro.launcher.ManualSetupText.SCANNING
import com.goldenageretro.launcher.ManualSetupText.SCANNING_TITLE
import com.goldenageretro.launcher.ManualSetupText.SCRAPER
import com.goldenageretro.launcher.ManualSetupText.SCRAPER_TITLE
import com.goldenageretro.launcher.ManualSetupText.VOICE
import com.goldenageretro.launcher.ManualSetupText.VOICE_TITLE
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What the six setup topics say, read on the actual shell's compact Manual pane (baseline 174;
 * INV-01/02/06/08/09/10/19/40/49/50/89–92/96/129/130/152/179): each topic checked three ways, by its own key sentence
 * first and then word for word against the reviewed copy, reached on screen and laid out whole. They cover the real
 * routes (Settings › Game folders, Scan games, Needs review, Voice search, ScreenScraper), the honest boundaries
 * (nothing copied or deleted, nothing scanned or fetched by itself, nothing recorded, a refused login, an unreadable
 * login, only the built-in theme) and nothing the app cannot do. Profile P360.
 */
@RunWith(AndroidJUnit4::class)
class ManualSetupContentTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var manual: ManualHelpHarness

    @Before fun openTheCompactManual() {
        manual = ManualHelpHarness(ui)
        manual.show()
        manual.assertCompact()
        manual.openManual()
    }

    // 01
    @Test fun foldersAreAddedFromSettingsOrAnEmptyLibrary() = manual.assertTopic(FOLDERS_TITLE, FOLDERS,
        "it names the Game folders route" to "open Settings › Library and files › Game folders and choose Add folder.",
        "it names the empty Library route" to "In Library, choose a drive or Choose another folder.",
        "it resumes after one approval" to "Choose second folder resumes setup.")

    // 02
    @Test fun addingAFolderCopiesNothingAndARefusalAddsNothing() = manual.assertTopic(FOLDERS_TITLE, FOLDERS,
        "nothing is copied, moved or changed" to "Nothing is copied, moved or changed.",
        "a cancel or refusal skips this folder" to
            "If you cancel or Android refuses access, that folder is skipped.")

    // 03
    @Test fun removingAFolderDeletesNoFiles() = manual.assertTopic(FOLDERS_TITLE, FOLDERS,
        "Remove folder deletes no files" to
            "Remove folder deletes no files. Its games leave your library until you add the folder again.")

    // 04
    @Test fun aScanOnlyStartsWhenChosen() = manual.assertTopic(SCANNING_TITLE, SCANNING,
        "both drives need approval" to "select Scan both drives and approve one folder on each drive.",
        "the last approval starts a scan" to "Scanning starts automatically after the last approval.",
        "the manual route still needs a scan" to
            "If you add folders in Settings › Library and files › Game folders, choose Scan games there.")

    // 05
    @Test fun aStoppedScanKeepsItsWorkAndContinues() = manual.assertTopic(SCANNING_TITLE, SCANNING,
        "Stop scan keeps what was checked" to
            "Stop scan keeps everything checked so far, and Continue picks up from there;",
        "Start fresh checks everything" to "Start fresh checks everything again.",
        "an unfinished scan is continued" to "If the last scan didn’t finish, Continue picks up where it left off.")

    // 06
    @Test fun theLibraryOnlyChangesWhenAScanFinishes() = manual.assertTopic(SCANNING_TITLE, SCANNING,
        "a stopped or failed scan leaves the library" to
            "Your library only changes when a scan finishes, so a stopped or failed scan leaves it as it was.",
        "it names Needs review" to ("Files that need you to choose a system wait in Settings › " +
            "Library and files › Needs review. Pick a " +
            "system under a game, test that it starts, then keep it. Other system… has the full list."))

    // 07
    @Test fun aNewControllerIsAskedWhichButtonIsY() = manual.assertTopic(CONTROLLER_TITLE, CONTROLLER,
        "a new controller's X or Y can trigger the question" to
            "When you press X or Y on a new controller, GoldenAge may ask “Which button is Y?”")

    // 08
    @Test fun theAnswerIsRememberedForThatController() = manual.assertTopic(CONTROLLER_TITLE, CONTROLLER,
        "the marked button determines the swap and the answer belongs to this controller" to
            "Press the button marked Y. GoldenAge swaps X and Y if needed and tries to remember your answer " +
                "for that controller.",
        "a failed save asks again next time" to "If it cannot save the answer, it asks again next time.",
        "applying an emulator profile and saving an extra profile have different effects" to
            "Apply controls changes the emulator’s settings. Save extra profile leaves the current controls in place.")

    // 09
    @Test fun notNowAsksAgainNextTime() = manual.assertTopic(CONTROLLER_TITLE, CONTROLLER,
        "Not now keeps Android's names for one session and asks again" to
            "Choose Not now to use Android’s button names for this session. GoldenAge will ask again next time.")

    // 10
    @Test fun voiceOnlyListensWhileYIsHeld() = manual.assertTopic(VOICE_TITLE, VOICE,
        "it only listens while Y is held and Goldenage keeps nothing" to
            "Voice only listens while you hold Y, and Goldenage doesn’t record or keep what you say.")

    // 11
    @Test fun anOnlineSpeechServiceIsAskedFirst() = manual.assertTopic(VOICE_TITLE, VOICE,
        "an online speech service is asked first and may send speech to its provider" to
            "If your device’s speech service needs the internet, Goldenage asks first: that service may send what " +
                "you say to its provider.",
        "Not now keeps voice off" to "Not now keeps voice off.")

    // 12
    @Test fun aResultIsChosenByHandOrByVoice() = manual.assertTopic(VOICE_TITLE, VOICE,
        "a result is chosen by hand or by voice" to
            "Choose a result, or hold Y and say its number, “yes”, “more”, “cancel” or new words.",
        "it needs a scanned library and the microphone" to
            "Voice needs your games scanned and the microphone allowed; Settings › Device and " +
            "controls › Voice search turns it on or off.")

    // 13
    @Test fun screenScraperIsSignedIntoFromSettings() = manual.assertTopic(SCRAPER_TITLE, SCRAPER,
        "it names the sign-in route where ScreenScraper is available" to
            "When ScreenScraper is available in your copy of Goldenage, open Settings › Online " +
            "services › ScreenScraper, enter your " +
                "ScreenScraper user name and password, and choose Sign in;",
        "it says the page tells when ScreenScraper is not available" to "when it isn’t, that page says so.",
        "Sign out is a request to remove the login" to
            "Sign out asks for the login to be removed from this device.")

    // 14
    @Test fun aRefusedOrUnreadableLoginIsRecoverable() = manual.assertTopic(SCRAPER_TITLE, SCRAPER,
        "a refused login is checked and signed in again" to
            "If ScreenScraper doesn’t accept the login, check the user name and password and sign in again.",
        "an unreadable login leaves the library safe" to
            "If the protected login can’t be read or updated, your library is safe: try again, or sign out and " +
                "enter the account again.")

    // 15
    @Test fun artIsOnlyFetchedWhenChosen() = manual.assertTopic(SCRAPER_TITLE, SCRAPER,
        "both the game and platform routes are named" to
            "After sign-in, look for ScreenScraper in a game’s Settings or the Library platform menu.",
        "the user chooses the media and details before requesting them" to
            "Choose the media and details you want, then choose Get.",
        "the free box art option requires no account" to
            "Free box art from Libretro is available without an account.")

    // 16
    @Test fun everyScreenUsesTheBuiltInTheme() = manual.assertTopic(APPEARANCE_TITLE, APPEARANCE,
        "the main pages use the built-in theme" to
            "Goldenage’s main pages use its built-in Goldenage theme: its colors, spacing and type, over the arcade " +
                "backdrop.")

    // 17
    @Test fun settingsOffersTheLiveAppearanceEditor() = manual.assertTopic(APPEARANCE_TITLE, APPEARANCE,
        "the live Theming editor is reachable" to
            "Open Settings › Theming and panels › Theming to change each element, such as " +
            "buttons, cards, tabs and panels, one at a time " +
                "or all together with Match all: slide its colour, roundness, height and width, or rename its words.",
        "the older look settings are still named" to "Colors, sizes, fonts and background pictures are there too.",
        "ordinary changes are kept at once" to "Each change is kept as soon as you make it.",
        "Undo and Reset keep their meaning" to "Undo goes back one change; Reset shows the theme’s own value again.")

    // 18
    @Test fun textFollowsAndroidsFontSize() = manual.assertTopic(APPEARANCE_TITLE, APPEARANCE,
        "text size follows Android" to "Text follows Android’s own font size setting, so you can make it larger there.")
}
