/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.ScraperLoginFixture.Companion.ok
import com.goldenageretro.launcher.scrape.LoginPayload
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.launcher.scrape.ScraperResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** INV-159: actual retained sign-out is not permission to fetch anonymously (baseline433). */
class ScraperSignOutRequestTest {
    private suspend fun fixture(action: suspend (ScraperLoginFixture) -> Unit) {
        val owned = ScraperLoginFixture()
        try { action(owned) } finally { owned.finish() }
    }

    @Test fun neverConfiguredAnonymousRequestLeavesTheLoginUnconfigured() = runBlocking {
        fixture { owned ->
            assertEquals(0L, owned.observe().snapshot.revision)
            var calls = 0
            assertEquals(ScraperResult.Ok("first-use"), owned.login.request { login ->
                calls++
                assertNull(login)
                ScraperResult.Ok("first-use")
            })
            assertEquals(1, calls)
            assertEquals(0L, owned.observe().snapshot.revision)
        }
    }

    @Test fun absentSignOutBlocksRequestsFromANewConsumer() = runBlocking {
        fixture { owned ->
            ok(owned.login.forget(owned.observe()))
            assertTrue(owned.observe().snapshot.revision > 0L)
            val reopened = ScraperLogin(owned.context, owned.alias)
            var calls = 0
            val result = reopened.request { calls++; ScraperResult.Ok("unexpected") }
            assertEquals(ScraperResult.CredentialsUnavailable, result)
            assertEquals(0, calls)
            assertFalse(owned.observe().signedIn)
        }
    }

    @Test fun authenticatedSignOutBlocksRequestsUntilDeliberateNewSignIn() = runBlocking {
        fixture { owned ->
            ok(owned.login.save(owned.observe(), "before", "synthetic-before"))
            val signedIn = owned.observe()
            assertTrue(signedIn.signedIn)
            ok(owned.login.forget(signedIn))
            var calls = 0
            assertEquals(ScraperResult.CredentialsUnavailable,
                owned.login.request { calls++; ScraperResult.Ok("unexpected") })
            assertEquals(0, calls)
            assertEquals(ScraperResult.CredentialsUnavailable, owned.login.account())
            val signedOut = owned.observe()
            assertFalse(signedOut.signedIn)
            ok(owned.login.save(signedOut, "after", "synthetic-after"))
            assertEquals(ScraperResult.Ok("new-login"), owned.login.request { login ->
                calls++
                assertNotNull(login)
                assertEquals("after", login!!.user)
                assertEquals("synthetic-after", login.password)
                ScraperResult.Ok("new-login")
            })
            assertEquals(1, calls)
            assertTrue(owned.observe().signedIn)
        }
    }

    @Test fun legacyKeyFailureCleanupDoesNotGrantAnonymousRequests() = runBlocking {
        fixture { owned ->
            owned.legacy(checkNotNull(LoginPayload.encode("legacy", "synthetic-legacy")))
            owned.keys().deleteEntry(owned.alias)
            val failed = owned.observe()
            assertNotNull(failed.problem)
            var calls = 0
            assertEquals(ScraperResult.CredentialsUnavailable,
                owned.login.request { calls++; ScraperResult.Ok("unexpected") })
            assertEquals(0, calls)
            ok(owned.login.forget(failed))
            assertFalse(owned.file.exists())
            val signedOut = owned.observe()
            assertNull(signedOut.problem)
            assertTrue(signedOut.snapshot.revision > 0L)
            assertEquals(ScraperResult.CredentialsUnavailable,
                owned.login.request { calls++; ScraperResult.Ok("unexpected") })
            assertEquals(0, calls)
        }
    }
}
