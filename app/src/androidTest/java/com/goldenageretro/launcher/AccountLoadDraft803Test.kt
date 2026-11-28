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
import com.goldenageretro.launcher.keys.AccountNameDraft
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Controlled initial-read ordering for synthetic public names only; no credential or provider operation. */
@RunWith(AndroidJUnit4::class)
class AccountLoadDraft803Test {
    private fun draft803(): AccountNameDraft {
        assertEquals("com.goldenageretro.launcher.proof",
            InstrumentationRegistry.getInstrumentation().targetContext.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("account803-mode"))
        return AccountNameDraft()
    }

    @Test fun aAnUntouchedPageReceivesItsInitialStoredName() {
        val name803 = draft803()
        name803.restoreIfUntouched("saved803")
        assertEquals("saved803", name803.value)
    }

    @Test fun bATypedNameWinsOverALateInitialRead() {
        val name803 = draft803()
        name803.edit("typed803")
        name803.restoreIfUntouched("saved803")
        assertEquals("typed803", name803.value)
    }

    @Test fun cAnExplicitClearWinsOverALateInitialRead() {
        val name803 = draft803()
        name803.restoreIfUntouched("saved803")
        name803.edit("")
        name803.restoreIfUntouched("saved803")
        assertEquals("", name803.value)
    }

    @Test fun dAnEditReturningToTheOriginalValueStillRetiresTheRead() {
        val name803 = draft803()
        name803.edit("typed803")
        name803.edit("")
        name803.restoreIfUntouched("saved803")
        assertEquals("", name803.value)
    }

    @Test fun eAControlledDelayedCompletionPreservesThePublicSteamId() = runBlocking {
        val name803 = draft803()
        val started803 = CompletableDeferred<Unit>()
        val completed803 = CompletableDeferred<String>()
        val read803 = launch {
            started803.complete(Unit)
            name803.restoreIfUntouched(completed803.await())
        }
        started803.await()
        name803.edit("76561198000000003")
        completed803.complete("")
        read803.join()
        assertEquals("76561198000000003", name803.value)
    }

    @Test fun fRepeatedLateReadsCannotDiscardAnEditedName() {
        val name803 = draft803()
        name803.edit("typed803")
        name803.restoreIfUntouched("saved803")
        name803.restoreIfUntouched("")
        assertEquals("typed803", name803.value)
    }

    @Test fun gAnUntouchedPageCanReceiveAnotherStoredName() {
        val name803 = draft803()
        name803.restoreIfUntouched("saved803")
        name803.restoreIfUntouched("replacement803")
        assertEquals("replacement803", name803.value)
    }

    @Test fun hEditingOnePageNeverSuppressesAnotherPagesInitialRead() {
        val first803 = draft803()
        val second803 = draft803()
        first803.edit("typed803")
        second803.restoreIfUntouched("saved803")
        assertEquals("typed803", first803.value)
        assertEquals("saved803", second803.value)
    }

    @Test fun iUntouchedStoredCredentialsKeepAutomaticChecksAvailable() {
        val name803 = draft803()
        name803.restoreIfUntouched("saved803")
        assertTrue(name803.canCheckStored(true, false))
    }

    @Test fun jAnUnsubmittedKeyCannotStartAnAutomaticCheck() {
        val name803 = draft803()
        name803.restoreIfUntouched("saved803")
        assertFalse(name803.canCheckStored(true, true))
    }

    @Test fun kEditingTheNameDefersAutomaticChecksUntilExplicitAction() {
        val name803 = draft803()
        name803.restoreIfUntouched("saved803")
        name803.edit("typed803")
        assertFalse(name803.canCheckStored(true, false))
        name803.edit("saved803")
        assertFalse(name803.canCheckStored(true, false))
        name803.edit("")
        assertFalse(name803.canCheckStored(true, false))
    }

    @Test fun lSignedOutPagesCannotCheckAutomatically() {
        assertFalse(draft803().canCheckStored(false, false))
    }
}
