/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.art

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.keys.RaResult
import com.goldenageretro.security.http.BoundedHttps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-32.03's IGDB source (baseline 1087), on a disposable emulator against the real Twitch token service: an entry
 * must be a client ID and secret before anything is sent; Twitch itself refuses a well-formed pair that is not one, sent
 * as a form body through the shared client's POST, and Goldenage reads that as a wrong key; covers only from IGDB's own
 * image host (INV-706, INV-707).
 */
@RunWith(AndroidJUnit4::class)
class Igdb1087Test {
    private val client = "abcdefghij0123456789klmnop"
    private val secret = "0123456789abcdefghij0123456789"

    @Test fun anEntryMustBeAClientIdAndSecret() {
        assertTrue(IgdbArt.validEntry(client, secret))
        assertFalse(IgdbArt.validEntry("", secret))
        assertFalse(IgdbArt.validEntry(client, "short"))
        assertFalse(IgdbArt.validEntry("HAS SPACE abcdefghij0123", secret))
    }

    @Test fun coversComeOnlyFromIgdbsOwnImageHost() {
        assertTrue(IgdbArt.pictureAllowed("https://images.igdb.com/igdb/image/upload/t_cover_big/co1abc.jpg"))
        assertFalse(IgdbArt.pictureAllowed("https://images.igdb.com.example.com/a.jpg"))
        assertFalse(IgdbArt.pictureAllowed("http://images.igdb.com/a.jpg"))
    }

    @Test fun twitchItselfRefusesAPairThatIsNotOne() {
        IgdbArt.forgetKey()
        assertEquals(RaResult.WrongKey, IgdbArt.check(BoundedHttps(), client, secret))
    }
}
