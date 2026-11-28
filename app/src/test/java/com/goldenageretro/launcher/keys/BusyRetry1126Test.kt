/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.keys

import com.goldenageretro.security.CredentialFailure
import com.goldenageretro.security.CredentialResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-803: the protected store refuses a second caller with Busy, which changes nothing; a kept account is read again
 * a bounded number of times instead of reporting "could not be read" (two Settings tiles read together on the Thor).
 */
class BusyRetry1126Test {
    @Test fun aBusyStoreIsReadAgainUntilItAnswers1126() = runBlocking {
        var calls = 0
        val result = BusyRetry.run(10, 1) {
            calls++
            if (calls < 3) CredentialResult.Failure(CredentialFailure.Busy) else CredentialResult.Success("read")
        }
        assertTrue(result is CredentialResult.Success)
        assertEquals(3, calls)
    }

    @Test fun retriesAreBoundedAndOnlyForBusy1126() = runBlocking {
        var calls = 0
        val busy = BusyRetry.run<String>(10, 1) { calls++; CredentialResult.Failure(CredentialFailure.Busy) }
        assertEquals(CredentialFailure.Busy, (busy as CredentialResult.Failure).reason)
        assertEquals(10, calls)
        calls = 0
        val other = BusyRetry.run<String>(10, 1) { calls++; CredentialResult.Failure(CredentialFailure.ReauthenticationRequired) }
        assertEquals(CredentialFailure.ReauthenticationRequired, (other as CredentialResult.Failure).reason)
        assertEquals("any other failure is reported at once", 1, calls)
    }
}
