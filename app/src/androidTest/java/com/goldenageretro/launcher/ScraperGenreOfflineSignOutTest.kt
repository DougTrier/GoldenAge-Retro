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
import com.goldenageretro.launcher.ScraperGenreSignOutFixture.RawSource
import com.goldenageretro.launcher.ScraperLoginFixture.Companion.ok
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScraperGenreImport
import com.goldenageretro.launcher.scrape.ScraperGenreOutcome
import com.goldenageretro.launcher.scrape.ScraperGenreScope
import com.goldenageretro.launcher.scrape.ScraperGenreSkip
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.persistence.LibraryGenreStatus
import com.goldenageretro.persistence.SourceGameGenres
import com.goldenageretro.persistence.SourceGenreWrite
import com.goldenageretro.security.CredentialFailure
import com.goldenageretro.security.CredentialResult
import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline465 (INV-01/09/19/21/47/89/90/109/152/157/159/161/162/166/175/177/329/332/367): the provider-failure and
 * in-flight combinations of local ScreenScraper sign-out that 452 did not cover, over the same owned store and vault
 * ([ScraperGenreSignOutFixture]). A provider "failure" is the real structured [ScraperLogin.request] callback throwing
 * a distinct synthetic IOException — transport failure as the callback sees it, never Android radio state, HTTP or a
 * real network. Synthetic login strings only. Expected counts are literals from the numeric seed (2884 → racing,
 * 2913 → golf). "Reopened" consumers are new consumers on the same context in this process, not process loss or backup
 * restoration (456 owns those). Nothing here enables anything by itself beyond the fixture's explicit opt-in.
 */
@RunWith(AndroidJUnit4::class)
class ScraperGenreOfflineSignOutTest {
    private val none = RawSource(0, 0)

    /** One fresh owned fixture; its fail-safe cleanup always runs, a test failure stays primary. */
    private fun fixture(action: suspend (ScraperGenreSignOutFixture) -> Unit) = runBlocking {
        val owned = ScraperGenreSignOutFixture()
        var primary: Throwable? = null
        try { action(owned) } catch (failure: Throwable) { primary = failure; throw failure } finally {
            try { owned.finish() } catch (cleanup: Throwable) { primary?.addSuppressed(cleanup) ?: throw cleanup }
        }
    }

    private fun ScraperGenreSignOutFixture.id(index: Int) = games[index].gameId.toString()

    /** Everything the positive setup established and must be compared against afterwards. */
    private class Positive(val signedIn: ScraperLogin.Observed, val importer: ScraperGenreImport,
        val late: ScrapeLookup.Found, val users: List<List<String>>,
        val views: List<Triple<LibraryGenreStatus, List<String>?, Long>>)

    /**
     * Real authenticated positive state before any removal: synthetic login saved and observed, explicit source
     * opt-in, two real imports (game 0: racing+golf, game 1: racing → 2 rows / 3 members), a third offer prepared
     * (frozen scope) but not imported, and the user's own acknowledged choices on games 0 (override) and 2.
     */
    private suspend fun ScraperGenreSignOutFixture.positive(): Positive {
        ok(login.save(observe(), USER, PASSWORD))
        val signedIn = observe()
        assertTrue(signedIn.signedIn)
        assertEquals(USER, signedIn.user)
        assertTrue("explicit opt-in commits", enableThroughControl() is SourceGenreWrite.Durable)
        assertTrue(genres.source.state().authorized)
        val importer = productionImporter()
        imported(importer, 0, listOf(2884, 2913))
        imported(importer, 1, listOf(2884))
        val late = offer(importer, 1, listOf(2913))
        assertTrue("the late offer's scope was frozen before revocation", late.genreScope is ScraperGenreScope.Frozen)
        val override = choose(0, listOf("puzzle"))
        val chosen = choose(2, listOf("kart-racing"))
        assertEquals("real positive raw rows and members before any removal", RawSource(2, 3), rawSource())
        assertEquals(setOf("racing", "golf"), genres.observed(0)?.genreIds?.toSet())
        val views = (0..2).map { view(it) }
        assertEquals(Triple(LibraryGenreStatus.KEPT, listOf("puzzle"), override), views[0])
        assertEquals(Triple(LibraryGenreStatus.KEPT, listOf("kart-racing"), chosen), views[2])
        return Positive(signedIn, importer, late, (0..2).map { rawUser(it) }, views)
    }

    /**
     * The real structured callback runs once with the saved synthetic login and throws a distinct IOException. The
     * precise failure must be observed: either that exact exception reaches the caller, or the production boundary
     * reports it as [ScraperResult.CredentialsUnavailable] (ProviderCredentials.use maps an IOException inside its
     * guarded secret use to OutcomeUnknown, which ScraperLogin.request returns as unavailable). Never a success.
     */
    private suspend fun ScraperGenreSignOutFixture.failedProviderRequest(): String {
        var calls = 0
        var seen: String? = null
        val thrown = IOException("synthetic provider transport failure (baseline465)")
        val outcome = runCatching { login.request<String> { saved -> calls++; seen = saved?.user; throw thrown } }
        assertEquals("the structured callback actually ran once", 1, calls)
        assertEquals("with the saved synthetic login", USER, seen)
        val failure = outcome.exceptionOrNull()
        val observed = if (failure != null) {
            assertSame("the exact synthetic failure reached the caller", thrown, failure)
            "thrown"
        } else {
            assertEquals("the failure is reported, never success", ScraperResult.CredentialsUnavailable, outcome.getOrNull())
            "unavailable"
        }
        android.util.Log.i("Genre465", "provider_failure=$observed")
        return observed
    }

    /** Committed sign-out effects that must hold whatever preceded it. */
    private suspend fun ScraperGenreSignOutFixture.assertSignedOut(positive: Positive) {
        assertEquals("zero raw rows AND members on the same store", none, rawSource())
        assertFalse("sign-out is committed", observe().signedIn)
        assertTrue("retained sign-out history, not first use", observe().snapshot.revision > 0L)
        val state = genres.source.state()
        assertFalse("source authorization is gone", state.authorized)
        assertTrue("the user's explicit preference is kept", state.enabled)
        assertNull("no provider reference", genres.store.read(SourceGameGenres.PROVIDER).record?.reference)
        assertEquals("user rows byte-for-byte", positive.users, (0..2).map { rawUser(it) })
        assertEquals("user choices and durable revisions", positive.views, (0..2).map { view(it) })
    }

    /** The offer frozen before revocation is refused by [importer] and writes nothing. */
    private suspend fun ScraperGenreSignOutFixture.assertLateOfferRefused(importer: ScraperGenreImport,
        late: ScrapeLookup.Found) {
        assertEquals(ScraperGenreOutcome.Refused(SourceGenreWrite.Reason.SOURCE_CHANGED), importer.import(late, id(1), true))
        assertEquals("a refused late offer writes nothing", none, rawSource())
    }

    /**
     * Baseline468: the only accepted non-Success forget result is the vault's documented fence — Failure(Busy) after
     * VaultProviderForget.resume cancelled the generation's leases while one is still registered. Anything else fails.
     */
    private fun assertBusy(what: String, result: CredentialResult<Unit>, events: List<String>) {
        val reason = (result as? CredentialResult.Failure)?.reason
        if (reason != CredentialFailure.Busy) throw AssertionError("$what returned ${result.javaClass.simpleName}" +
            "($reason); only Success or the documented Busy fence are accepted; phases=${phases(events)}")
    }

    /**
     * After a Busy fence (intermediate only): the actual owned request is explicitly joined within [BOUND] and must
     * then be COMPLETED — a cancelled coroutine can be inactive yet still running NonCancellable cleanup that holds its
     * lease, so only completion means its structured lease was released. Its outcome must be cancellation, never an
     * answer — "drained". Only then the actual public [ScraperLogin.observe] on the same context, bounded by the same
     * [BOUND], must reconcile the durable Forget intent into a genuine Success that is signed out, problem-free, not
     * pending and retained (revision > 0) — "recovery-committed"; then every committed sign-out oracle holds. Busy
     * alone, rows alone, a timeout or a failed observation never count as completion.
     */
    private suspend fun ScraperGenreSignOutFixture.awaitFenceDrainAndRecover(request: Deferred<*>,
        events: MutableList<String>, positive: Positive) {
        val joined = runCatching { withTimeout(BOUND) { request.join() } }
        if (joined.isFailure || !request.isCompleted) throw AssertionError(
            "the fenced request did not complete within the bound (cleanup still holds its lease); " +
                "phases=${phases(events)}", joined.exceptionOrNull())
        // Completed: await returns at once, with the completion's own outcome.
        val ended = runCatching { request.await() }
        assertTrue("the fenced request ended by cancellation, never an answer: " +
            "${ended.getOrNull()?.javaClass?.simpleName}", ended.exceptionOrNull() is CancellationException)
        events += "drained"
        val recovered = withTimeout(BOUND) { login.observe() }
        assertTrue("public recovery observation succeeds after drain: ${recovered.javaClass.simpleName}",
            recovered is CredentialResult.Success)
        val state = (recovered as CredentialResult.Success).value
        assertFalse("recovery committed the sign-out", state.signedIn)
        assertNull("recovery left no problem", state.problem)
        assertFalse("no pending intent remains", state.snapshot.pending)
        assertTrue("retained sign-out history", state.snapshot.revision > 0L)
        events += "recovery-committed"
        assertSignedOut(positive)
    }

    /**
     * A consistent copy of a synchronized phase list: callbacks may still be adding phases, so iteration happens only
     * on this snapshot, taken while holding the list's own lock.
     */
    private fun snapshot(events: List<String>): List<String> = synchronized(events) { events.toList() }

    /** Bounded nonsecret phase labels only (no user names, secrets or game material) for runtime logs. */
    private fun phases(events: List<String>): List<String> = snapshot(events).take(32).map { it.substringBefore(':') +
        (if (it.contains(':')) ":" + it.substringAfter(':').take(24).filter { c -> c.isLetterOrDigit() } else "") }

    /**
     * Task1: a provider request fails, and local sign-out still succeeds on its own. The failure itself changes
     * nothing; sign-out then removes raw rows AND members, ends source authorization and keeps the user's exact rows,
     * choices and revisions; the offer prepared before revocation is refused.
     */
    @Test fun aFailedProviderRequestThenLocalSignOutRemovesSourceRowsAndKeepsUserChoices() = fixture { owned ->
        val positive = owned.positive()
        val observed = owned.failedProviderRequest()
        assertTrue("$observed failure: still signed in", owned.observe().signedIn)
        assertEquals("the failure itself removed nothing", RawSource(2, 3), owned.rawSource())
        assertTrue(owned.genres.source.state().authorized)
        assertEquals(positive.users, (0..2).map { owned.rawUser(it) })

        ok(owned.login.forget(owned.observe()))

        owned.assertSignedOut(positive)
        owned.assertLateOfferRefused(positive.importer, positive.late)
        owned.assertSignedOut(positive)
    }

    /**
     * Task2: sign-out while an owned structured request is inside its callback. Barriers make the order observable:
     * callback entered → sign-out started → forget returns. Forget has two accepted results (baseline468):
     * an immediate Success (committed; the original 465 checks — the late answer only after it, or the callback
     * cancelled), or the vault's Busy fence, which is intermediate only: the durable Forget intent is recorded and the
     * callback cancelled, but sign-out is not complete until the owned request has completed (drained) and a bounded
     * public observation recovers and commits it; the late answer is never released before that. Any other result
     * fails by name. Then the offer prepared before revocation is refused by the actual importers. Bounded waits only;
     * no sleep or timestamp. If forget does not return while the callback is parked, the test releases it and fails
     * with the named missing seam instead of claiming the ordering.
     */
    @Test fun signOutDuringAnInFlightRequestRevokesTheLateOffer() = fixture { owned ->
        val positive = owned.positive()
        val events = Collections.synchronizedList(mutableListOf<String>())
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        supervisorScope {
            val current = owned.observe()
            assertTrue(current.signedIn)
            val request = async(Dispatchers.IO) {
                try {
                    owned.login.request<String> { saved ->
                        events += "callback-entered:${saved?.user == USER}"
                        entered.complete(Unit)
                        try {
                            release.await()
                            events += "callback-released"
                            ScraperResult.Ok(LATE_ANSWER)
                        } catch (cancelled: CancellationException) {
                            events += "callback-cancelled"
                            throw cancelled
                        }
                    }.also { events += "request-returned:$it" }
                } catch (cancelled: CancellationException) {
                    events += "request-cancelled"
                    throw cancelled
                }
            }
            var signOut: Deferred<CredentialResult<Unit>>? = null
            var primary: Throwable? = null
            try {
                withTimeout(BOUND) { entered.await() }
                assertEquals("the owned request is inside its callback", listOf("callback-entered:true"), snapshot(events))
                assertEquals("rows still positive while the request is in flight", RawSource(2, 3), owned.rawSource())
                events += "forget-started"
                val forgetting = async(Dispatchers.IO) { owned.login.forget(current) }
                signOut = forgetting
                val forgot = try { withTimeout(BOUND) { forgetting.await() } } catch (_: TimeoutCancellationException) { null }
                if (forgot == null) {
                    release.complete(Unit)
                    val late = runCatching { withTimeout(BOUND) { forgetting.await() } }
                    throw AssertionError("MISSING_SEAM: local sign-out did not complete while the structured request " +
                        "was parked inside its callback; the public seam cannot show sign-out committing before the " +
                        "late answer without a production hook. events=$events, sign-out after release=$late")
                }
                if (forgot is CredentialResult.Success) {
                    // Immediate completion: the original 465 checks, unchanged.
                    events += "forget-returned:${forgot.javaClass.simpleName}"
                    ok(forgot)
                    owned.assertSignedOut(positive)
                    release.complete(Unit)
                    val ended = runCatching { withTimeout(BOUND) { request.await() } }
                    val endFailure = ended.exceptionOrNull()
                    assertFalse("the request ended within the bound: $events", endFailure is TimeoutCancellationException)
                    assertTrue("only documented cancellation may end the request: $events",
                        endFailure == null || endFailure is CancellationException)
                    val order = snapshot(events)
                    fun at(prefix: String) = order.indexOfFirst { it.startsWith(prefix) }
                    assertTrue("entered before sign-out started: $order", at("callback-entered") < at("forget-started"))
                    assertTrue("sign-out returned after it started: $order", at("forget-started") < at("forget-returned"))
                    val released = at("callback-released")
                    if (released >= 0) {
                        assertTrue("the late answer came only after sign-out committed: $order", at("forget-returned") < released)
                        assertEquals(ScraperResult.Ok(LATE_ANSWER), ended.getOrNull())
                    } else {
                        assertTrue("otherwise the vault cancelled the callback while draining it: $order",
                            at("callback-cancelled") >= 0)
                        assertNotEquals("a cancelled callback never yields the late answer",
                            ScraperResult.Ok(LATE_ANSWER), ended.getOrNull())
                    }
                    android.util.Log.i(LOG, "in_flight=immediate order=${phases(order)}")
                } else {
                    // Baseline468: the vault's documented fence. Busy is intermediate only, never completion; the late
                    // answer is never released before recovery has actually committed the sign-out.
                    assertBusy("in-flight forget", forgot, events)
                    events += "fence-returned:Busy"
                    owned.awaitFenceDrainAndRecover(request, events, positive)
                    val order = snapshot(events)
                    fun at(prefix: String) = order.indexOfFirst { it.startsWith(prefix) }
                    assertTrue("entered < forget-started < fence < drained < recovery: $order",
                        at("callback-entered") < at("forget-started") && at("forget-started") < at("fence-returned") &&
                            at("fence-returned") < at("drained") && at("drained") < at("recovery-committed"))
                    assertTrue("the callback was cancelled by the fence: $order", at("callback-cancelled") >= 0)
                    assertTrue("no late answer was ever released: $order", at("callback-released") < 0)
                    android.util.Log.i(LOG, "in_flight=fenced order=${phases(order)}")
                }
            } catch (failure: Throwable) {
                primary = failure
                throw failure
            } finally {
                // Every owned child ends before fixture cleanup; a failed join is visible (baseline467).
                try {
                    withContext(NonCancellable) {
                        release.complete(Unit)
                        if (request.isActive) request.cancel()
                        signOut?.let { if (it.isActive) it.cancel() }
                        withTimeout(BOUND) { request.join(); signOut?.join() }
                    }
                } catch (cleanup: Throwable) {
                    primary?.addSuppressed(cleanup) ?: throw cleanup
                }
            }
        }
        owned.assertLateOfferRefused(positive.importer, positive.late)
        owned.assertLateOfferRefused(owned.productionImporter(), positive.late)
        owned.assertSignedOut(positive)
    }

    /**
     * Baseline468 Task2: deterministic held lease cleanup. The owned request's callback enters, then on cancellation
     * moves into a NonCancellable cleanup barrier that keeps its structured lease until the test releases it. Actual
     * forget must return the Busy fence; while cleanup is held the public observation reports Busy (never a completed
     * sign-out) and a newly attempted request through a reopened consumer runs its callback zero times. Release →
     * bounded drain → the same public recovery observation commits the sign-out; then raw rows are zero, users exact,
     * the original and reopened importers refuse the stale offer, the reopened importer is DISABLED and no consumer
     * refetches anonymously. No private owner, receipt, hook, sleep or clock.
     */
    @Test fun heldLeaseCleanupFencesSignOutUntilDrainedAndRecovered() = fixture { owned ->
        val positive = owned.positive()
        val events = Collections.synchronizedList(mutableListOf<String>())
        val entered = CompletableDeferred<Unit>()
        val cleaning = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        supervisorScope {
            val current = owned.observe()
            assertTrue(current.signedIn)
            val request = async(Dispatchers.IO) {
                try {
                    owned.login.request<String> { _ ->
                        events += "callback-entered"
                        entered.complete(Unit)
                        try { awaitCancellation() } finally {
                            withContext(NonCancellable) {
                                events += "cleanup-held"
                                cleaning.complete(Unit)
                                release.await()
                                events += "cleanup-released"
                            }
                        }
                    }.also { events += "request-returned:${it.javaClass.simpleName}" }
                } catch (cancelled: CancellationException) {
                    events += "request-cancelled"
                    throw cancelled
                }
            }
            var primary: Throwable? = null
            try {
                withTimeout(BOUND) { entered.await() }
                assertEquals("rows still positive while the request is in flight", RawSource(2, 3), owned.rawSource())
                events += "forget-started"
                val forgot = withTimeout(BOUND) { owned.login.forget(current) }
                assertBusy("held-cleanup forget", forgot, events)
                events += "fence-returned:Busy"
                withTimeout(BOUND) { cleaning.await() }
                // Cancelled already, so possibly no longer "active", but NOT completed: its NonCancellable cleanup is
                // still running and still holds the structured lease. Cancellation is not drain.
                assertFalse("the request is still held in its cleanup (not completed)", request.isCompleted)

                val during = owned.login.observe()
                assertEquals("while the lease is held the observation reports the fence, never completion",
                    CredentialFailure.Busy, (during as? CredentialResult.Failure)?.reason)
                events += "observe-during-fence:Busy"
                var calls = 0
                val reopened = owned.reopenedLogin()
                assertEquals(ScraperResult.CredentialsUnavailable, reopened.request { calls++; ScraperResult.Ok("refetch") })
                assertEquals("revoked authority: no callback runs while fenced", 0, calls)
                events += "request-refused-during-fence"

                events += "cleanup-release-sent"
                release.complete(Unit)
                owned.awaitFenceDrainAndRecover(request, events, positive)

                val order = snapshot(events)
                fun at(prefix: String) = order.indexOfFirst { it.startsWith(prefix) }
                assertTrue("callback entered before sign-out: $order", at("callback-entered") < at("forget-started"))
                assertTrue("cancellation reached the callback's cleanup: $order", at("cleanup-held") >= 0)
                assertTrue("fence → observe Busy → refused request → release → cleanup ends → drained → recovery: $order",
                    at("fence-returned") < at("observe-during-fence") &&
                        at("observe-during-fence") < at("request-refused-during-fence") &&
                        at("request-refused-during-fence") < at("cleanup-release-sent") &&
                        at("cleanup-release-sent") < at("cleanup-released") &&
                        at("cleanup-released") < at("drained") && at("drained") < at("recovery-committed"))
                assertTrue("the request never returned an answer: $order", at("request-returned") < 0)
                android.util.Log.i(LOG, "held_cleanup order=${phases(order)}")
            } catch (failure: Throwable) {
                primary = failure
                throw failure
            } finally {
                // Every owned child ends before fixture cleanup; a failed join is visible (baseline467).
                try {
                    withContext(NonCancellable) {
                        release.complete(Unit)
                        if (request.isActive) request.cancel()
                        withTimeout(BOUND) { request.join() }
                    }
                } catch (cleanup: Throwable) {
                    primary?.addSuppressed(cleanup) ?: throw cleanup
                }
            }
        }
        owned.assertLateOfferRefused(positive.importer, positive.late)
        owned.assertLateOfferRefused(owned.productionImporter(), positive.late)
        var calls = 0
        assertEquals(ScraperResult.CredentialsUnavailable, owned.reopenedLogin().request { calls++; ScraperResult.Ok("x") })
        assertEquals(ScraperResult.CredentialsUnavailable, owned.login.request { calls++; ScraperResult.Ok("x") })
        assertEquals("no anonymous refetch after recovery", 0, calls)
        val importer = owned.productionImporter()
        for (index in 0..2) {
            assertEquals("game $index", ScraperGenreScope.None(ScraperGenreSkip.DISABLED),
                importer.prepare(owned.games[index].gameId, owned.games[index].identityLinkRevision))
        }
        owned.assertSignedOut(positive)
    }

    /**
     * Task3: after a failed provider request and real local sign-out, genuine reopened consumers on the same context
     * never treat the retained sign-out as anonymous first use: request callbacks run zero times and report
     * CredentialsUnavailable, the reopened importer's prepare is truthfully DISABLED, the offer prepared before
     * revocation stays refused, and raw rows/members and every user value stay exact.
     */
    @Test fun reopenedConsumersAfterAFailedRequestAndSignOutNeverFetchOrImportAnonymously() = fixture { owned ->
        val positive = owned.positive()
        owned.failedProviderRequest()
        ok(owned.login.forget(owned.observe()))
        owned.assertSignedOut(positive)

        val reopened = owned.reopenedLogin()
        var calls = 0
        assertEquals(ScraperResult.CredentialsUnavailable, reopened.request { calls++; ScraperResult.Ok("anonymous") })
        assertEquals(ScraperResult.CredentialsUnavailable, owned.login.request { calls++; ScraperResult.Ok("anonymous") })
        assertEquals("no request callback ran: no anonymous refetch", 0, calls)
        val state = (reopened.observe() as CredentialResult.Success).value
        assertFalse(state.signedIn)
        assertTrue("retained history, never revision 0 first use", state.snapshot.revision > 0L)

        val importer = owned.productionImporter()
        for (index in 0..2) {
            assertEquals("game $index", ScraperGenreScope.None(ScraperGenreSkip.DISABLED),
                importer.prepare(owned.games[index].gameId, owned.games[index].identityLinkRevision))
        }
        owned.assertLateOfferRefused(importer, positive.late)
        owned.assertLateOfferRefused(positive.importer, positive.late)
        owned.assertSignedOut(positive)
    }

    private companion object {
        const val USER = "synthetic-465-user"
        const val PASSWORD = "synthetic-465-password"
        const val LATE_ANSWER = "late answer after sign-out"
        const val BOUND = 20_000L
        const val LOG = "Genre465"
    }
}
