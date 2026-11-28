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
import com.goldenageretro.launcher.ScraperLoginFixture
import com.goldenageretro.launcher.ScraperLoginFixture.Companion.ok
import com.goldenageretro.launcher.art.SteamGridArt
import com.goldenageretro.launcher.keys.RaResult
import com.goldenageretro.launcher.keys.RaSummary
import com.goldenageretro.launcher.keys.UserKeyLogin
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.security.CredentialResult
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * IMP-32.21, INV-795: an account sent from the computer that is not a proper entry is refused before anything is asked
 * of a service, and nothing is kept; the answer never carries what was sent. No real or invented credential is sent to
 * any service here. Doug, 2026-11-04: "it is a lot quicker and easier to copy and paste".
 */
@RunWith(AndroidJUnit4::class)
class TransferAccounts1121Test {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val accounts = TransferAccounts(context)

    private suspend fun signedIn(): List<Boolean?> = listOf(
        (UserKeyLogin.retroAchievements(context).observe() as? CredentialResult.Success)?.value?.signedIn,
        (ScraperLogin(context).observe() as? CredentialResult.Success)?.value?.signedIn,
        (SteamGridArt.login(context).observe() as? CredentialResult.Success)?.value?.signedIn)

    @Test fun anythingThatIsNotAProperEntryIsRefusedAndNothingIsKept1121() = runBlocking {
        val before = signedIn()
        val refusals = listOf(
            Triple("retroachievements", "someone", ""),                 // no key
            Triple("retroachievements", "", "abcdef0123456789"),        // no username
            Triple("retroachievements", "someone", "two words"),        // a key has no spaces
            Triple("screenscraper", "", "secret"),                      // no username
            Triple("retroachievements", "someone", "k".repeat(513)),    // longer than any key
            Triple("retroachievements", "some\u0007one", "abcdef"),     // a control character
            Triple("nowhere", "someone", "abcdef"),                     // not an account Goldenage keeps
        )
        for ((account, user, secret) in refusals) {
            val outcome = accounts.add(account, user, secret)
            assertEquals("$account/$user", true, outcome is TransferAccounts.Outcome.Refused)
        }
        assertEquals(TransferAccounts.Outcome.Refused(TransferAccounts.ACCOUNT), accounts.add("nowhere", "a", "b"))
        assertEquals("nothing was kept", before, signedIn())
    }

    private fun answer(response: Response): String =
        java.io.ByteArrayOutputStream().also { response.write(it) }.toString(Charsets.UTF_8.name())

    @Test fun theAnswerNeverCarriesWhatWasSent1121() {
        val secret = "never-shown-1121"
        val text = answer(accounts.receive(JSONObject().put("account", "retroachievements").put("user", "").put("secret", secret)))
        assertFalse(text, secret in text)
        assertEquals(true, text.startsWith("HTTP/1.1 422"))
        assertEquals(true, answer(accounts.receive(null)).contains("\"refused\":\"request\""))
    }
    /** A delayed desktop check must retain the observation made before contacting its service. */
    @Test fun delayedValidationCannotReplaceANewerAccount1121() = runBlocking {
        isolatedAccount { fixture, login ->
            var expectedFingerprint: String? = null
            val outcome = delayedValidation(fixture) {
                ok(login.save(ok(login.observe()), "newer-user-1121", "synthetic-newer-key-1121"))
                expectedFingerprint = ok(login.observe()).snapshot.observationFingerprint
            }
            val after = ok(login.observe())
            assertEquals("Delayed validation must preserve the newer account", "newer-user-1121", after.user)
            assertEquals("The newer credential remains exact",
                "synthetic-newer-key-1121", ok(login.use(after) { it.key }))
            assertEquals("No stale write or replacement receipt",
                expectedFingerprint, after.snapshot.observationFingerprint)
            assertTrue("The stale desktop submission is refused", outcome is TransferAccounts.Outcome.Refused)
        }
    }

    @Test fun delayedValidationCannotRestoreASignedOutAccount1121() = runBlocking {
        isolatedAccount { fixture, login ->
            var expectedFingerprint: String? = null
            val outcome = delayedValidation(fixture) {
                ok(login.forget(ok(login.observe())))
                expectedFingerprint = ok(login.observe()).snapshot.observationFingerprint
            }
            val after = ok(login.observe())
            assertFalse("Delayed validation must not restore a signed-out account", after.signedIn)
            assertNull("Sign-out remains readable rather than unavailable", after.problem)
            assertEquals("No stale write or replacement receipt",
                expectedFingerprint, after.snapshot.observationFingerprint)
            assertTrue("The stale desktop submission is refused", outcome is TransferAccounts.Outcome.Refused)
        }
    }

    @Test fun acceptedValidationWithUnchangedAccountIsKept1121() = runBlocking {
        isolatedAccount { fixture, login ->
            val outcome = delayedValidation(fixture) { }
            assertEquals("The unchanged submission is kept",
                TransferAccounts.Outcome.Kept("RetroAchievements"), outcome)
            val after = ok(login.observe())
            assertTrue(after.signedIn)
            assertEquals("desktop-user-1121", after.user)
            assertEquals("synthetic-desktop-key-1121", ok(login.use(after) { it.key }))
        }
    }

    private suspend fun isolatedAccount(action: suspend (ScraperLoginFixture, UserKeyLogin) -> Unit) {
        val fixture = ScraperLoginFixture()
        try {
            fixture.observe() // Records the shared vault owner for the existing fixture's close/owned-key cleanup.
            val login = UserKeyLogin.retroAchievements(fixture.context)
            ok(login.save(ok(login.observe()), "before-user-1121", "synthetic-before-key-1121"))
            action(fixture, login)
        } finally {
            withContext(NonCancellable) { fixture.finish() }
        }
    }

    private suspend fun delayedValidation(fixture: ScraperLoginFixture,
        duringValidation: suspend () -> Unit): TransferAccounts.Outcome = coroutineScope {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val scopedAccounts = TransferAccounts(fixture.context) { _, user, key ->
            assertEquals("desktop-user-1121", user)
            assertEquals("synthetic-desktop-key-1121", key)
            entered.countDown()
            check(release.await(10, TimeUnit.SECONDS)) { "Synthetic validator release timed out" }
            RaResult.Ok(RaSummary(null, emptyList()))
        }
        val pending = async(Dispatchers.IO) {
            scopedAccounts.add("retroachievements", "desktop-user-1121", "synthetic-desktop-key-1121")
        }
        try {
            assertTrue("The synthetic validator was reached", withContext(Dispatchers.IO) {
                entered.await(10, TimeUnit.SECONDS)
            })
            duringValidation()
            release.countDown()
            withTimeout(15_000) { pending.await() }
        } finally {
            release.countDown()
            withContext(NonCancellable) { pending.cancelAndJoin() }
        }
    }

}
