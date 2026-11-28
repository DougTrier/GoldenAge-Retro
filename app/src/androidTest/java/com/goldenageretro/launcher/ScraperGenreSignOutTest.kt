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
import com.goldenageretro.launcher.scrape.ScraperGenreOutcome
import com.goldenageretro.launcher.scrape.ScraperGenreScope
import com.goldenageretro.launcher.scrape.ScraperGenreSkip
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.persistence.LibraryGenreStatus
import com.goldenageretro.persistence.SourceGameGenres
import com.goldenageretro.persistence.SourceGenreWrite
import com.goldenageretro.security.CredentialFailure
import com.goldenageretro.security.CredentialResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline452 Task2 (INV-47/89–96/152/157/159/332): the real [com.goldenageretro.launcher.scrape.ScraperLogin]
 * sign-out reaches the SAME ordinary store the importer and source control use, deleting raw source rows and members
 * while keeping the desired preference and the user's own genres. Synthetic login strings only; every provider request
 * callback is local and counted, so nothing reaches the network. "Reopened" means new consumers on the same context in
 * this process, never OS process loss; cold-process, backup and fetched-media removal stay Root's later scoped evidence.
 * Expected counts are literals from the numeric seed (2884→racing, 2913→golf), not production output.
 */
@RunWith(AndroidJUnit4::class)
class ScraperGenreSignOutTest {
    private val none = RawSource(0, 0)

    /**
     * Runs [action] on a fresh owned fixture and always attempts its fail-safe cleanup. A test failure stays the
     * primary failure, with any fixture-cleanup failure attached as suppressed; a cleanup failure alone still fails.
     */
    private fun fixture(action: suspend (ScraperGenreSignOutFixture) -> Unit) = runBlocking {
        val owned = ScraperGenreSignOutFixture()
        var primary: Throwable? = null
        try { action(owned) } catch (failure: Throwable) { primary = failure; throw failure } finally {
            try { owned.finish() } catch (cleanup: Throwable) { primary?.addSuppressed(cleanup) ?: throw cleanup }
        }
    }

    private fun ScraperGenreSignOutFixture.id(index: Int) = games[index].gameId.toString()

    /** No request callback runs and every new consumer is refused after a retained sign-out. */
    private suspend fun ScraperGenreSignOutFixture.assertNoRequests() {
        var calls = 0
        assertEquals(ScraperResult.CredentialsUnavailable,
            reopenedLogin().request { calls++; ScraperResult.Ok("unexpected") })
        assertEquals(ScraperResult.CredentialsUnavailable, login.request { calls++; ScraperResult.Ok("unexpected") })
        assertEquals(0, calls)
        assertFalse(observe().signedIn)
        assertEquals(ScraperGenreScope.None(ScraperGenreSkip.DISABLED),
            productionImporter().prepare(games[0].gameId, games[0].identityLinkRevision))
    }

    @Test fun authenticatedSignOutDeletesRawRowsOnTheSameStoreAndKeepsUserChoices() = fixture { owned ->
        assertEquals(ScraperGenreSignOutFixture.PROVIDER_TEXT, SourceGameGenres.PROVIDER.toString())
        ok(owned.login.save(owned.observe(), "synthetic-user", "synthetic-password"))
        val signedIn = owned.observe()
        assertTrue(signedIn.signedIn)
        assertEquals("synthetic-user", signedIn.user)
        val authority = owned.genres.store.authority
        assertEquals("login owner's store", authority, owned.loginStore(signedIn).authority)
        assertEquals("login snapshot", authority, owned.snapshotAuthority(signedIn))
        assertEquals("shared-name view", authority, owned.sharedView().authority)
        val reference = owned.genres.store.read(SourceGameGenres.PROVIDER).record?.reference
        assertNotNull("the login's committed reference is visible to the import store", reference)
        assertEquals(reference, owned.loginStore(signedIn).read(SourceGameGenres.PROVIDER).record?.reference)
        assertTrue(owned.enableThroughControl() is SourceGenreWrite.Durable)
        assertTrue(owned.genres.source.state().authorized)
        val importer = owned.productionImporter()
        owned.imported(importer, 0, listOf(2884, 2913))
        owned.imported(importer, 1, listOf(2884))
        val late = owned.offer(importer, 1, listOf(2913))
        val override = owned.choose(0, listOf("puzzle"))
        val chosen = owned.choose(2, listOf("kart-racing"))
        assertEquals("positive known raw counts", RawSource(2, 3), owned.rawSource())
        assertEquals(setOf("racing", "golf"), owned.genres.observed(0)?.genreIds?.toSet())
        val users = (0..2).map { owned.rawUser(it) }
        val views = (0..2).map { owned.view(it) }
        assertEquals(Triple(LibraryGenreStatus.KEPT, listOf("puzzle"), override), views[0])
        assertEquals(Triple(LibraryGenreStatus.KEPT, listOf("kart-racing"), chosen), views[2])
        val before = owned.genres.source.state()

        ok(owned.login.forget(signedIn))

        assertEquals("zero rows AND members on the same store", none, owned.rawSource())
        val after = owned.genres.source.state()
        assertTrue("desired preference kept", after.enabled)
        assertFalse(after.authorized)
        assertTrue(after.sourceEpoch > before.sourceEpoch)
        assertNull(owned.genres.store.read(SourceGameGenres.PROVIDER).record?.reference)
        assertEquals("user rows byte-for-byte", users, (0..2).map { owned.rawUser(it) })
        assertEquals("user choices", views, (0..2).map { owned.view(it) })
        assertEquals(ScraperGenreOutcome.Refused(SourceGenreWrite.Reason.SOURCE_CHANGED),
            importer.import(late, owned.id(1), true))
        assertEquals("a refused late import writes nothing", none, owned.rawSource())
        owned.assertNoRequests()
        assertEquals(none, owned.rawSource())
    }

    @Test fun absentRetainedSignOutRemovesGuestRowsAndPreventsGuestImports() = fixture { owned ->
        val fresh = owned.observe()
        assertEquals(0L, fresh.snapshot.revision)
        assertFalse(fresh.signedIn)
        assertTrue("first-use opt-in", owned.enableThroughControl() is SourceGenreWrite.Durable)
        val importer = owned.productionImporter()
        owned.imported(importer, 0, listOf(2884))
        val late = owned.offer(importer, 1, listOf(2884))
        val chosen = owned.choose(2, listOf("kart-racing"))
        assertEquals("positive known guest raw counts", RawSource(1, 1), owned.rawSource())
        val user = owned.rawUser(2)
        val view = owned.view(2)
        assertEquals(Triple(LibraryGenreStatus.KEPT, listOf("kart-racing"), chosen), view)

        ok(owned.login.forget(fresh))

        assertTrue("sign-out is retained history", owned.observe().snapshot.revision > 0L)
        assertEquals(none, owned.rawSource())
        val state = owned.genres.source.state()
        assertTrue(state.enabled)
        assertTrue(state.everConfigured)
        assertFalse(state.canEnable)
        assertFalse(state.authorized)
        assertEquals(SourceGenreWrite.Refused(SourceGenreWrite.Reason.UNAUTHORIZED), owned.enableThroughControl())
        assertEquals(ScraperGenreOutcome.Refused(SourceGenreWrite.Reason.SOURCE_CHANGED),
            importer.import(late, owned.id(1), true))
        owned.assertNoRequests()
        assertEquals(none, owned.rawSource())
        assertEquals(user, owned.rawUser(2))
        assertEquals(view, owned.view(2))
    }

    @Test fun aStaleObservationCannotSignOutTheReplacementLogin() = fixture { owned ->
        ok(owned.login.save(owned.observe(), "synthetic-first", "synthetic-first-password"))
        val first = owned.observe()
        assertTrue(first.signedIn)
        assertTrue(owned.enableThroughControl() is SourceGenreWrite.Durable)
        owned.imported(owned.productionImporter(), 0, listOf(2884))
        assertEquals(RawSource(1, 1), owned.rawSource())
        ok(owned.login.save(first, "synthetic-second", "synthetic-second-password"))
        assertEquals("a replacement reference revokes the earlier rows", none, owned.rawSource())
        assertEquals("synthetic-second", owned.observe().user)
        assertTrue(owned.genres.source.state().authorized)
        val importer = owned.productionImporter()
        owned.imported(importer, 0, listOf(2884, 2913))
        owned.imported(importer, 1, listOf(2913))
        val chosen = owned.choose(2, listOf("puzzle"))
        assertEquals(RawSource(2, 3), owned.rawSource())
        val user = owned.rawUser(2)

        val stale = owned.login.forget(first)

        assertTrue("stale sign-out is refused: $stale", stale is CredentialResult.Failure)
        // Characterization inferred from ProviderCredentials.requireUnchanged, not approved contract wording; the
        // refusal and the replacement's surviving rows below are the independent claims.
        assertEquals(CredentialFailure.Conflict, (stale as CredentialResult.Failure).reason)
        assertEquals("the replacement login's rows survive", RawSource(2, 3), owned.rawSource())
        val current = owned.observe()
        assertTrue(current.signedIn)
        var seen: String? = null
        assertEquals(ScraperResult.Ok("current"), owned.login.request { seen = it?.user; ScraperResult.Ok("current") })
        assertEquals("synthetic-second", seen)
        ok(owned.login.forget(current))
        assertEquals(none, owned.rawSource())
        assertEquals(user, owned.rawUser(2))
        assertEquals(Triple(LibraryGenreStatus.KEPT, listOf("puzzle"), chosen), owned.view(2))
        owned.assertNoRequests()
    }
}
