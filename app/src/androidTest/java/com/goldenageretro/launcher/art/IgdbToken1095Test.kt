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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-717 (baseline 1095): IGDB's Twitch token in memory answers only for the exact client ID and secret it was granted
 * for, and goes when the person forgets the key. Keyed by client ID alone, a wrong secret passed the key check.
 */
@RunWith(AndroidJUnit4::class)
class IgdbToken1095Test {
    private val client = "abcdefghij0123456789"
    private val secret = "zyxwvutsrq9876543210"

    @After fun forget() = IgdbArt.forgetKey()

    @Test fun theTokenAnswersOnlyForItsOwnSecretWhileItLasts() {
        IgdbArt.keep(client, secret, "granted", until = 1_000L)
        assertEquals("granted", IgdbArt.cached(client, secret, now = 0L))
        assertNull("a wrong secret with the same client ID", IgdbArt.cached(client, "wrongwrongwrong123456", now = 0L))
        assertNull("another client ID", IgdbArt.cached("otherclient012345678", secret, now = 0L))
        assertNull("after it ends", IgdbArt.cached(client, secret, now = 1_000L))
    }

    @Test fun forgettingTheKeyDropsItsToken() {
        IgdbArt.keep(client, secret, "granted", until = Long.MAX_VALUE)
        IgdbArt.forgetKey()
        assertNull(IgdbArt.cached(client, secret, now = 0L))
    }
}
