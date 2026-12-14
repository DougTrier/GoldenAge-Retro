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
 * The Manual's reviewed English text (baseline 167), written out independently of the app's resources so a wording
 * change in the app fails a test instead of passing with it. The app ships only this one language.
 */
internal object ManualHelpText {
    const val HOME_TITLE = "Make yourself at home"
    const val HOME =
        "This help is stored on your device. No account or internet connection is " +
        "needed.\n\nLibrary is where you add your game folders and scan them. Settings holds " +
        "screen arrangement, voice search and the files that need your review."
    const val LEAVING_TITLE = "Leaving a game"
    const val LEAVING =
        "Each emulator has its own way to quit a game. Most open a menu when you press Back or " +
        "the menu button, with a choice such as Exit or Quit. You can also press Home at any " +
        "time. Then open Goldenage Retro and you are right where you left off. If Goldenage " +
        "Retro is your Home screen, pressing Home brings you straight back. To play a game with " +
        "a different emulator, open its details and choose Play with, or hold its card or press " +
        "Select on it and choose Play with from Options."
    const val ARRANGE_TITLE = "Arrange your screens"
    const val ARRANGE =
        "Open Settings › Device and controls › Arrange your screens. Identify shows a large " +
        "number on each screen, so " +
        "you can choose where each screen sits and what it shows. The numbers alone remember " +
        "nothing."
    const val KEEP_TITLE = "Keep or Undo"
    const val KEEP =
        "A new layout is a preview for 15 seconds. Choose Keep this layout to keep it. Undo, or " +
        "letting the time run out, brings your previous layout back."
    const val REMEMBERING_TITLE = "Remembering your choice…"
    const val REMEMBERING =
        "Your previous layout stays in use while the app remembers your choice. Only Your choice " +
        "is remembered means it is saved."
    const val NOT_REMEMBERED_TITLE = "Your choice wasn’t remembered."
    const val NOT_REMEMBERED =
        "Your previous layout is still in use. Try again reads your saved layout afresh; then " +
        "identify your screens, choose, and press Keep for the new preview. The choice that " +
        "failed is never sent again for you."
    const val UNCONFIRMED_TITLE = "We couldn’t confirm your choice."
    const val UNCONFIRMED =
        "The result is unknown, and your previous layout stays in use. Check again only reads " +
        "your saved layout; it never sends the choice again. If it still can’t be read, leave it " +
        "and come back later."
    const val UNAVAILABLE_TITLE = "When storage or a screen isn’t available"
    const val UNAVAILABLE =
        "A saved layout that can’t be read is not an empty one, and nothing is reset because of " +
        "it. Wait, or come back later; there is no need to clear your library. If screen 2 isn’t " +
        "available, keep using one screen; your saved layout is kept for when both are back."
    const val ARTWORK_TITLE = "Artwork from the platform menu"
    const val ARTWORK =
        "In Library, hold a platform or press Select on it. The menu counts the games without " +
        "art and estimates how many requests they need. If ScreenScraper is set up, choose " +
        "ScreenScraper for all titles to review the choices. Choose Get to start. Free box art for all titles " +
        "starts a separate download immediately for games missing covers. Hide platform only changes the list; " +
        "your game files are left alone. " +
        "Cancel closes the menu."

    /** Every heading, in reading order: the two kept topics first, then the screen and artwork help. */
    val HEADINGS = listOf(HOME_TITLE, LEAVING_TITLE, ARRANGE_TITLE, KEEP_TITLE, REMEMBERING_TITLE, NOT_REMEMBERED_TITLE,
        UNCONFIRMED_TITLE, UNAVAILABLE_TITLE, ARTWORK_TITLE)
}
