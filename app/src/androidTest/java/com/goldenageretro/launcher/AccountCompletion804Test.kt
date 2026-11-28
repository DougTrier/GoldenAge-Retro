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
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.keys.AccountEntryDraft
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic transient entries only, controlled completion ordering, no provider or credential operation. */
@RunWith(AndroidJUnit4::class)
class AccountCompletion804Test {
    private fun require804() {
        assertEquals("com.goldenageretro.launcher.proof",
            InstrumentationRegistry.getInstrumentation().targetContext.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("account804-mode"))
    }

    private fun draft804(): AccountEntryDraft {
        require804()
        return AccountEntryDraft().apply { user = "name804"; secret = "draftA804" }
    }

    @Test fun aCurrentAcceptanceClearsOnlyItsTransientSecret() {
        val entry804 = draft804()
        assertTrue(entry804.acceptedEntry(entry804.captureEntry()))
        assertEquals("", entry804.secret)
        assertEquals("name804", entry804.user)
    }

    @Test fun bNewSecretSurvivesAnOlderAcceptance() {
        val entry804 = draft804(); val ticket804 = entry804.captureEntry()
        entry804.secret = "draftB804"
        assertFalse(entry804.acceptedEntry(ticket804))
        assertEquals("draftB804", entry804.secret)
    }

    @Test fun cNewNameRetainsTheUnfinishedEntryAfterOldAcceptance() {
        val entry804 = draft804(); val ticket804 = entry804.captureEntry()
        entry804.user = "other804"
        assertFalse(entry804.acceptedEntry(ticket804))
        assertEquals("other804", entry804.user)
        assertEquals("draftA804", entry804.secret)
    }

    @Test fun dReturningToTheOriginalTextStillRetiresCleanup() {
        val entry804 = draft804(); val ticket804 = entry804.captureEntry()
        entry804.secret = "draftB804"; entry804.secret = "draftA804"
        assertFalse(entry804.acceptedEntry(ticket804))
        assertEquals("draftA804", entry804.secret)
    }

    @Test fun eCurrentForgettingClearsBothFields() {
        val entry804 = draft804()
        assertTrue(entry804.forgottenEntry(entry804.captureEntry()))
        assertEquals("", entry804.user); assertEquals("", entry804.secret)
    }

    @Test fun fLateForgettingPreservesAnIntentionalClearAndNewEntry() {
        val entry804 = draft804(); val ticket804 = entry804.captureEntry()
        entry804.user = ""; entry804.secret = "draftB804"
        assertFalse(entry804.forgottenEntry(ticket804))
        assertEquals("", entry804.user); assertEquals("draftB804", entry804.secret)
    }

    @Test fun gForeignAndConsumedTicketsCannotClearAnotherEntry() {
        val entry804 = draft804(); val other804 = draft804()
        assertFalse(entry804.acceptedEntry(other804.captureEntry()))
        val ticket804 = entry804.captureEntry(); assertTrue(entry804.acceptedEntry(ticket804))
        assertFalse(entry804.acceptedEntry(ticket804))
    }

    @Test fun hControlledDelayedAcceptanceKeepsTheNewEntry() = runBlocking {
        val entry804 = draft804(); val ticket804 = entry804.captureEntry()
        val complete804 = CompletableDeferred<Unit>()
        val pending804 = launch { complete804.await(); assertFalse(entry804.acceptedEntry(ticket804)) }
        entry804.secret = "draftB804"; complete804.complete(Unit); pending804.join()
        assertEquals("draftB804", entry804.secret)
    }

    @Test fun iInitialNameAndStartupAdmissionKeepTheirExistingRules() {
        require804(); val entry804 = AccountEntryDraft()
        entry804.restoreName("saved804"); assertTrue(entry804.canCheckStored(true))
        entry804.secret = "draftA804"; assertFalse(entry804.canCheckStored(true))
        entry804.secret = ""; entry804.user = ""; entry804.restoreName("saved804")
        assertEquals("", entry804.user); assertFalse(entry804.canCheckStored(true))
    }

    @Test fun jIndependentCompletionsRemainUsableWithoutAnEdit() {
        val entry804 = draft804()
        val accepted804 = entry804.captureEntry(); val forgotten804 = entry804.captureEntry()
        assertTrue(entry804.acceptedEntry(accepted804))
        assertTrue(entry804.forgottenEntry(forgotten804))
        assertEquals("", entry804.user); assertEquals("", entry804.secret)
    }
}
