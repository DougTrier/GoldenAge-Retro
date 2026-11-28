/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline 545 finding, INV-210: owner397 removed the active-filter line that named a JUMP letter in force, and 397's
 * continuation requires every return from the letters to the search to retire the letter, not only hide the row. The
 * magnifier does (LibraryFilterBoundary397Test); this case takes the other return a controller has, Back (B), from the
 * same successful seek. LibraryBrowser's letters BackHandler clears only the row, so this case is expected to fail on
 * the source it was written against, naming the letter left invisibly in force, until that return retires it too.
 * The shipped MainActivity tree; the device's own library, or Root's generated fixture with its `owned_fixture`
 * authority on the owned API 37 emulator. Nothing scans, writes a game or launches.
 */
@RunWith(AndroidJUnit4::class)
class LibraryLettersBack545Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val chrome = LibraryChromeHarness(ui)
    private val page = LibraryFilter397Harness(ui, chrome)
    private var releaseLibrary: (() -> Unit)? = null

    @After fun restore() {
        try { page.release() } finally { releaseLibrary?.invoke() }
    }

    @Test fun controllerBackFromTheLettersRetiresTheLetterToo() {
        page.keepAwake()
        page.ready()
        val fixture = LibraryFilter397Fixture(ui, chrome, FIXTURE_AUTHORITY)
        releaseLibrary = fixture::release
        fixture.prepare()
        page.ready()
        val stored = chrome.storeState()
        val original = page.identity()
        val letter = page.letterWithGames()
        chrome.keyboardMode()
        page.seekByDpad(letter)
        chrome.key(KeyEvent.KEYCODE_BACK)
        chrome.expect("Back from the letters shows the search row") { !chrome.lettersShown() && page.text().isEmpty() }
        page.assertNoLetterInForce("after Back from the letters with $letter chosen")
        assertEquals("letter navigation changes no durable game/favorite/hidden counts", stored, chrome.storeState())
        assertEquals("no replacement activity or task", original, page.identity())
        assertTrue("no external foreground activation", page.windowFocused() && chrome.resumed())
    }

    private companion object {
        /** Root's exact `-e owned_fixture` value for this class (baseline 545). */
        const val FIXTURE_AUTHORITY = "baseline545-api37"
    }
}
