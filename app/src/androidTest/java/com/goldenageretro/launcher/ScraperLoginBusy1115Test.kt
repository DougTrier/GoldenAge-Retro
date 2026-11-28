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
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.security.CredentialFailure
import com.goldenageretro.security.CredentialResult
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * INV-780: a request made while every secret use the vault allows is taken waits for one to end instead of failing as
 * a changed sign-in; a sign-in that really changed still refuses at once. Found on the Thor, 2026-11-04: a fast genre
 * run stopped twice with "The ScreenScraper sign-in changed or could not be read", the same login working again.
 * A real saved login in the test's own vault (a synthetic name and password); no service is asked.
 */
@RunWith(AndroidJUnit4::class)
class ScraperLoginBusy1115Test {
    private val fixture = ScraperGenreImportFixture()

    @After fun cleanup() = fixture.close()

    private suspend fun signedIn(login: ScraperLogin): ScraperLogin.Observed {
        val first = (login.observe() as CredentialResult.Success).value
        assertTrue(login.save(first, "goldenage-test-user", "synthetic-test-password") is CredentialResult.Success)
        return (login.observe() as CredentialResult.Success).value
    }

    @Test fun aBusyVaultIsWaitedOutNotReportedAsAChangedSignIn1115() = runBlocking {
        val login = ScraperLogin(fixture.context)
        val observed = signedIn(login)
        val release = CompletableDeferred<Unit>()
        val holding = AtomicInteger()
        val holders = mutableListOf<Deferred<CredentialResult<Unit>>>()
        var refused = false
        // Take secret uses one at a time until the vault itself says it is busy: its real capacity, not a guess.
        for (attempt in 1..16) {
            val before = holding.get()
            val holder = async(Dispatchers.IO) { login.use(observed) { holding.incrementAndGet(); release.await() } }
            withTimeout(10_000) { while (holding.get() == before && !holder.isCompleted) delay(10) }
            if (holder.isCompleted) {
                val answer = holder.await()
                assertTrue("refused as busy: $answer", answer is CredentialResult.Failure &&
                    answer.reason == CredentialFailure.Busy)
                refused = true
                break
            }
            holders += holder
        }
        assertTrue("the vault refused a use once full", refused)
        val waiting = async(Dispatchers.IO) { login.request(observed) { ScraperResult.Ok("asked") } }
        delay(300)
        assertFalse("a busy vault is waited out, not reported", waiting.isCompleted)
        release.complete(Unit)
        assertEquals(ScraperResult.Ok("asked"), withTimeout(15_000) { waiting.await() })
        holders.awaitAll().forEach { assertTrue(it is CredentialResult.Success) }
    }

    @Test fun aChangedSignInStillStopsAtOnce1115() = runBlocking {
        val login = ScraperLogin(fixture.context)
        val before = signedIn(login)
        val current = (login.observe() as CredentialResult.Success).value
        assertTrue(login.save(current, "goldenage-test-user", "another-synthetic-password") is CredentialResult.Success)
        val started = System.nanoTime()
        assertEquals(ScraperResult.CredentialsUnavailable, login.request(before) { ScraperResult.Ok("asked") })
        assertTrue("not waited out", System.nanoTime() - started < 2_000_000_000L)
    }
}
