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
import com.goldenageretro.launcher.ScraperLoginFixture.Companion.ok
import com.goldenageretro.launcher.scrape.ScraperGenreOutcome
import com.goldenageretro.launcher.scrape.ScraperGenreScope
import com.goldenageretro.launcher.scrape.ScraperGenreSkip
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.persistence.SourceGameGenres
import com.goldenageretro.persistence.SourceGenreWrite
import com.goldenageretro.security.CredentialFailure
import com.goldenageretro.security.CredentialResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline475, INV-159/332: import a genuinely prepared offer while a real credential lease holds Forget at Busy.
 * A temporary import outcome is recorded, not defined as a completed sign-out. After drain/public recovery every
 * source row is gone, exact user choices survive and old offers cannot write. Only the existing disposable fixture,
 * synthetic credentials and public facades are used; no provider, user vault or real process-loss claim.
 */
@RunWith(AndroidJUnit4::class)
class ScraperGenreFenceRecoveryTest {
    @Test fun aLateImportDuringTheForgetFenceCannotSurviveCommittedRecovery() = runBlocking {
        val owned = ScraperGenreSignOutFixture()
        var primary: Throwable? = null
        try {
            exercise(owned)
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            try { owned.finish() } catch (cleanup: Throwable) { primary?.addSuppressed(cleanup) ?: throw cleanup }
        }
    }

    private suspend fun exercise(owned: ScraperGenreSignOutFixture) {
        ok(owned.login.save(owned.observe(), "synthetic-475-user", "synthetic-475-password"))
        val current = owned.observe()
        assertTrue(current.signedIn)
        assertTrue(owned.enableThroughControl() is SourceGenreWrite.Durable)
        val importer = owned.productionImporter()
        owned.imported(importer, 0, listOf(2884, 2913))
        owned.imported(importer, 1, listOf(2884))
        val late = owned.offer(importer, 1, listOf(2913))
        assertTrue(late.genreScope is ScraperGenreScope.Frozen)
        owned.choose(0, listOf("puzzle"))
        owned.choose(2, listOf("kart-racing"))
        val users = (0..2).map { owned.rawUser(it) }
        val views = (0..2).map { owned.view(it) }
        assertEquals(ScraperGenreSignOutFixture.RawSource(2, 3), owned.rawSource())

        val entered = CompletableDeferred<Unit>()
        val cleaning = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        supervisorScope {
            val request = async(Dispatchers.IO) {
                owned.login.request<String> {
                    entered.complete(Unit)
                    try { awaitCancellation() } finally {
                        withContext(NonCancellable) {
                            cleaning.complete(Unit)
                            release.await()
                        }
                    }
                }
            }
            var failure: Throwable? = null
            try {
                withTimeout(BOUND) { entered.await() }
                val forgot = withTimeout(BOUND) { owned.login.forget(current) }
                assertEquals("Forget is fenced, not complete", CredentialFailure.Busy,
                    (forgot as? CredentialResult.Failure)?.reason)
                withTimeout(BOUND) { cleaning.await() }
                assertFalse("cancelled cleanup still holds its lease", request.isCompleted)
                assertEquals(CredentialFailure.Busy,
                    (withTimeout(BOUND) { owned.login.observe() } as? CredentialResult.Failure)?.reason)

                // The ordinary source reference may still exist until recovery. Record the actual import result
                // rather than invent a rule that every intermediate source write must already be refused.
                val during = withTimeout(BOUND) { importer.import(late, owned.games[1].gameId.toString(), true) }
                assertTrue("a structurally available owned store returns an explicit import decision: $during",
                    during is ScraperGenreOutcome.Durable || during is ScraperGenreOutcome.Refused)
                android.util.Log.i(LOG, "held=true mid_import=${during.javaClass.simpleName}")
                assertFalse("import did not drain the credential lease", request.isCompleted)
                var calls = 0
                assertEquals(ScraperResult.CredentialsUnavailable,
                    owned.login.request { calls++; ScraperResult.Ok("unexpected") })
                assertEquals("no callback while fenced", 0, calls)

                release.complete(Unit)
                withTimeout(BOUND) { request.join() }
                assertTrue("structured request actually completed", request.isCompleted)
                assertTrue("no answer survived cancellation",
                    runCatching { request.await() }.exceptionOrNull() is CancellationException)
                val recovered = withTimeout(BOUND) { owned.login.observe() }
                assertTrue("public recovery genuinely succeeds: $recovered", recovered is CredentialResult.Success)
                val state = (recovered as CredentialResult.Success).value
                assertFalse(state.signedIn)
                assertFalse("no pending Forget remains", state.snapshot.pending)
                assertNull(state.problem)
                assertTrue("sign-out history retained", state.snapshot.revision > 0L)
                assertEquals("recovery removed even the mid-fence import",
                    ScraperGenreSignOutFixture.RawSource(0, 0), owned.rawSource())
                assertFalse(owned.genres.source.state().authorized)
                assertTrue("explicit user preference retained", owned.genres.source.state().enabled)
                assertNull(owned.genres.store.read(SourceGameGenres.PROVIDER).record?.reference)
                assertEquals("user rows exact", users, (0..2).map { owned.rawUser(it) })
                assertEquals("choices and durable revisions exact", views, (0..2).map { owned.view(it) })

                val reopened = owned.reopenedLogin()
                assertEquals(ScraperResult.CredentialsUnavailable,
                    reopened.request { calls++; ScraperResult.Ok("anonymous") })
                assertEquals("no callback after recovery", 0, calls)
                for (reader in listOf(importer, owned.productionImporter())) {
                    assertEquals(ScraperGenreScope.None(ScraperGenreSkip.DISABLED),
                        reader.prepare(owned.games[1].gameId, owned.games[1].identityLinkRevision))
                    assertEquals("the pre-revocation offer cannot write after recovery",
                        ScraperGenreOutcome.Refused(SourceGenreWrite.Reason.SOURCE_CHANGED),
                        reader.import(late, owned.games[1].gameId.toString(), true))
                }
                assertEquals(ScraperGenreSignOutFixture.RawSource(0, 0), owned.rawSource())
                assertEquals(users, (0..2).map { owned.rawUser(it) })
                android.util.Log.i(LOG, "drained=true recovery=committed raw=0 callbacks=0 stale=refused")
            } catch (caught: Throwable) {
                failure = caught
                throw caught
            } finally {
                try {
                    withContext(NonCancellable) {
                        release.complete(Unit)
                        if (request.isActive) request.cancel()
                        withTimeout(BOUND) { request.join() }
                    }
                } catch (cleanup: Throwable) { failure?.addSuppressed(cleanup) ?: throw cleanup }
            }
        }
    }

    private companion object {
        const val BOUND = 20_000L
        const val LOG = "Genre475"
    }
}
