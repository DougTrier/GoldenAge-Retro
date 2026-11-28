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
import org.junit.Test
import org.junit.runner.RunWith

/** Nonsecret observed/requested names only; no credential store, provider call or claimed full-page proof. */
@RunWith(AndroidJUnit4::class)
class AccountIdentity805Test {
    private fun entry805(): AccountEntryDraft {
        assertEquals("com.goldenageretro.launcher.proof",
            InstrumentationRegistry.getInstrumentation().targetContext.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("account805-mode"))
        return AccountEntryDraft().apply { user = "draft805" }
    }

    @Test fun aStoredCaptionDoesNotClaimTheEditedAccount() {
        val entry805 = entry805()
        assertEquals("observed805", entry805.storedName("observed805"))
        entry805.user = "other805"
        assertEquals("observed805", entry805.storedName("observed805"))
    }

    @Test fun bClearingTheDraftDoesNotEraseTheSignedInCaption() {
        val entry805 = entry805(); entry805.user = ""
        assertEquals("observed805", entry805.storedName("observed805"))
    }

    @Test fun cMissingObservationCannotBorrowTheDraftIdentity() {
        val entry805 = entry805()
        assertEquals("", entry805.storedName(null))
    }

    @Test fun dTypedRequestCapturesTheTrimmedSubmittedName() {
        val entry805 = entry805(); entry805.user = "  submitted805  "
        assertEquals("submitted805", entry805.requestedName("observed805", false))
    }

    @Test fun eStoredRequestUsesItsObservationInsteadOfReplacementInput() {
        val entry805 = entry805()
        assertEquals("observed805", entry805.requestedName("observed805", true))
    }

    @Test fun fDelayedStoredResultRetainsItsCapturedAccount() = runBlocking {
        val entry805 = entry805()
        val requested805 = entry805.requestedName("observed805", true)
        val gate805 = CompletableDeferred<Unit>()
        val result805 = launch { gate805.await(); assertEquals("observed805", requested805) }
        entry805.user = "later805"; gate805.complete(Unit); result805.join()
        assertEquals("later805", entry805.user)
    }

    @Test fun gDelayedTypedResultRetainsItsSubmittedAccount() = runBlocking {
        val entry805 = entry805(); entry805.user = "  submitted805  "
        val requested805 = entry805.requestedName("observed805", false)
        val gate805 = CompletableDeferred<Unit>()
        val result805 = launch { gate805.await(); assertEquals("submitted805", requested805) }
        entry805.user = ""; gate805.complete(Unit); result805.join()
        assertEquals("", entry805.user)
    }
}
