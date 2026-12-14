/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

/**
 * The six setup topics' reviewed English text (baseline 174), written out independently of the app's resources so a
 * wording change in the app fails a test instead of passing with it. The app ships only this one language.
 */
internal object ManualSetupText {
    const val FOLDERS_TITLE = "Adding your game folders"
    const val FOLDERS =
        "In Library, choose a drive or Choose another folder. To add folders later, open Settings " +
        "› Library and files › Game folders and choose Add folder. In Android’s folder picker, " +
        "select the folder that holds your games, such as the one on your SD card. Nothing is " +
        "copied, moved or changed. If you cancel or Android refuses access, that folder is " +
        "skipped. If you already approved the first drive, Choose second folder resumes setup. " +
        "Remove folder deletes no files. Its games leave your library until you add the folder " +
        "again."
    const val SCANNING_TITLE = "Scanning and picking up again"
    // Baseline 1122 added testing a system before keeping it to the last sentence (cdd10d60).
    const val SCANNING =
        "On first launch, choose a drive in Library and approve its game folder. To scan both, " +
        "select Scan both drives and approve one folder on each drive. Scanning starts " +
        "automatically after the last approval. If you add folders in Settings › Library and files " +
        "› Game folders, choose Scan games there. Stop scan keeps everything checked so far, and " +
        "Continue picks up from there; Start fresh checks everything again. Your library only " +
        "changes when a scan finishes, so a stopped or failed scan leaves it as it was. If the " +
        "last scan didn’t finish, Continue picks up where it left off. Files that need you to " +
        "choose a system wait in Settings › Library and files › Needs review. Pick a system under " +
        "a game, test that it starts, then keep it. Other system… has the full list. If a game is " +
        "under the wrong system, open it and choose Change system."
    const val CONTROLLER_TITLE = "Teaching Goldenage your controller"
    const val CONTROLLER =
        "When you press X or Y on a new controller, GoldenAge may ask “Which button is Y?” Press the button " +
        "marked Y. GoldenAge swaps X and Y if needed and tries to remember your answer for that controller. " +
        "If it cannot save the answer, it asks again next time. Choose Not now to use Android’s button names " +
        "for this session. GoldenAge will ask again next time.\n\n" +
        "This question teaches GoldenAge how to use your controller. To set up buttons in an emulator, close the " +
        "emulator and open Set up my device. For each supported emulator, choose the folder shown and review the " +
        "controller and layout. Apply controls changes the emulator’s settings. Save extra profile leaves the " +
        "current controls in place. Reopen the emulator and test the buttons in a game."
    const val VOICE_TITLE = "Voice search and your privacy"
    const val VOICE =
        "Hold Y and say a game or a system, then let go to search. Voice only listens while " +
        "you hold Y, and Goldenage doesn’t record or keep what you say. If your device’s " +
        "speech service needs the internet, Goldenage asks first: that service may send what " +
        "you say to its provider. Not now keeps voice off. Choose a result, or hold Y and say " +
        "its number, “yes”, “more”, “cancel” or new words. Voice needs your games scanned and " +
        "the microphone allowed; Settings › Device and controls › Voice search turns it on or off."
    const val SCRAPER_TITLE = "Signing in to ScreenScraper"
    const val SCRAPER =
        "When ScreenScraper is available in your copy of Goldenage, open Settings › " +
        "Online services › ScreenScraper, enter your ScreenScraper user name and password, and choose Sign in; " +
        "when it isn’t, that page says so. Check account shows your account’s limits, and Sign " +
        "out asks for the login to be removed from this device. If ScreenScraper doesn’t " +
        "accept the login, check the user name and password and sign in again. If the " +
        "protected login can’t be read or updated, your library is safe: try again, or sign " +
        "out and enter the account again. After sign-in, look for ScreenScraper in a game’s Settings or the " +
        "Library platform menu. Choose the media and details you want, then choose Get. Free box art from " +
        "Libretro is available without an account."
    const val APPEARANCE_TITLE = "How Goldenage looks"
    const val APPEARANCE =
        "Goldenage’s main pages use its built-in Goldenage theme: its colors, spacing and " +
        "type, over the arcade backdrop. Open Settings › Theming and panels › Theming to change " +
        "each element, such as buttons, cards, " +
        "tabs and panels, one at a time or all together with Match all: slide its colour, roundness, height and " +
        "width, or rename its words. Colors, sizes, fonts and background pictures are there too. Each change is " +
        "kept as soon as you make it. Undo goes back one change; Reset shows the theme’s " +
        "own value again. Text follows " +
        "Android’s own font size setting, so you can make it larger there."

    /** The six setup headings in reading order, inserted just before the artwork topic. */
    val SETUP_HEADINGS = listOf(FOLDERS_TITLE, SCANNING_TITLE, CONTROLLER_TITLE, VOICE_TITLE, SCRAPER_TITLE,
        APPEARANCE_TITLE)

    /** Every Manual heading in reading order: the 167 topics, the six setup topics, and artwork last. */
    val ALL_HEADINGS = ManualHelpText.HEADINGS.dropLast(1) + SETUP_HEADINGS + ManualHelpText.ARTWORK_TITLE
}
