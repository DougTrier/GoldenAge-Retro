/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.transfer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.capture.StreamDestinations
import com.goldenageretro.launcher.capture.StreamEdit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-799: something kept from the computer's page is announced, so a page already showing that account reads it again
 * at once; a refused send announces nothing. Doug, 2026-11-04: RetroAchievements showed active only after "I had to
 * back out and go back in for it to refresh". The key is a made-up test value; the device's own destinations are put
 * back afterwards.
 */
@RunWith(AndroidJUnit4::class)
class AccountArrivals1123Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = StreamDestinations(context)
    private lateinit var before: List<com.goldenageretro.launcher.capture.StreamDestination>

    @Before fun remember() { before = store.read() }

    @After fun putBack() = runBlocking {
        // What the test added goes, key and entry together (INV-855); what was there before is never touched.
        store.read().filter { d -> before.none { it.id == d.id } }
            .forEach { assertTrue(store.remove(it) == StreamEdit.SAVED) }
        assertTrue(store.read().map { it.id }.containsAll(before.map { it.id }))
    }

    @Test fun whatIsKeptIsAnnouncedAndARefusalIsNot1123() = runBlocking {
        val start = AccountArrivals.revision.value
        TransferAccounts(context).add("nowhere", "someone", "abcdef")
        assertEquals("a refused account announces nothing", start, AccountArrivals.revision.value)
        TransferStreamKeys(context).add("Twitch", "", "live_test_1123_aaaa")
        assertEquals("a kept key is announced", start + 1, AccountArrivals.revision.value)
    }
}
