/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.keys.RaResult
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-32.03's SteamGridDB source (baseline 1086), on a disposable emulator against the real SteamGridDB: a key must look
 * like one before it is sent; SteamGridDB itself refuses a well-formed key that is not one, and Goldenage says so and
 * keeps nothing; a picture is fetched only from SteamGridDB's own image hosts over HTTPS (INV-706).
 */
@RunWith(AndroidJUnit4::class)
class KeyedArt1086Test {
    @get:Rule val ui = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    /** Well formed, and not a real key: SteamGridDB's own answer to it is tested, never a stand-in. */
    private val notAKey = "0123456789abcdef0123456789abcdef"

    @Test fun aKeyMustLookLikeOneBeforeItIsSent() {
        assertTrue(SteamGridArt.validKey(notAKey))
        for (bad in listOf("", "short", "has space 0123456789abcdef", "0123456789abcdef0123456789abcdef!")) {
            assertFalse("refused: [$bad]", SteamGridArt.validKey(bad))
        }
    }

    /** Forced red for INV-706: a picture from anywhere but SteamGridDB's own hosts must never be fetched. */
    @Test fun aPictureComesOnlyFromSteamGridDbsOwnHosts() {
        assertTrue(SteamGridArt.pictureAllowed("https://cdn2.steamgriddb.com/grid/abc123.png"))
        for (url in listOf("http://cdn2.steamgriddb.com/grid/a.png", "https://example.com/grid/a.png",
            "https://cdn2.steamgriddb.com.example.com/a.png", "https://cdn2.steamgriddb.com:8443/a.png", "not a url")) {
            assertFalse("refused: $url", SteamGridArt.pictureAllowed(url))
        }
    }

    @Test fun steamGridDbItselfRefusesAKeyThatIsNotOne() {
        assertEquals(RaResult.WrongKey, SteamGridArt.check(BoundedHttps(), notAKey))
    }

    @Test fun theGamesDbTakesOnlyItsOwnKeysAndPicturesAndRefusesAKeyThatIsNotOne() {
        val notItsKey = "0123456789abcdef".repeat(4)
        assertTrue(TheGamesDbArt.validEntry("", notItsKey))
        assertFalse(TheGamesDbArt.validEntry("", "short"))
        assertTrue(TheGamesDbArt.pictureAllowed("https://cdn.thegamesdb.net/images/original/boxart/front/1-1.jpg"))
        assertFalse(TheGamesDbArt.pictureAllowed("https://cdn.thegamesdb.net.example.com/a.jpg"))
        assertFalse(TheGamesDbArt.pictureAllowed("http://cdn.thegamesdb.net/a.jpg"))
        assertEquals(RaResult.WrongKey, TheGamesDbArt.check(BoundedHttps(), "", notItsKey))
    }

    @Test fun theKeyDialogSaysWhatCameOfEachEntryAndKeepsNothingRefused() {
        var closed: Boolean? = null
        ui.setContent { KeyedArtKeyDialog(ThemeResolver.bundled().resolve(emptyMap()).theme, SteamGridArt) { closed = it } }
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(context.getString(R.string.keyed1086_no_key))).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextInput("short")
        ui.onNodeWithText(context.getString(R.string.keyed1086_keep)).performClick()
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(context.getString(R.string.keyed1086_bad_entry, "SteamGridDB"))).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextInput(notAKey.drop(5))
        ui.onNodeWithText(context.getString(R.string.keyed1086_keep)).performClick()
        ui.waitUntil(20_000) { ui.onAllNodes(hasText(context.getString(R.string.keyed1086_wrong, "SteamGridDB"))).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(context.getString(R.string.keyed1086_close)).performClick()
        ui.waitUntil(5_000) { closed != null }
        assertEquals("nothing kept", false, closed)
    }
}
