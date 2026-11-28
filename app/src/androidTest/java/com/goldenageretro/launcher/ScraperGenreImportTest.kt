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
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.scrape.BatchScrape
import com.goldenageretro.launcher.scrape.ScrapeChoice
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScrapeOutcome
import com.goldenageretro.launcher.scrape.ScraperGenreOutcome
import com.goldenageretro.launcher.scrape.ScraperGenreScope
import com.goldenageretro.launcher.scrape.ScraperGenreSkip
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.persistence.ProviderReferenceClear
import com.goldenageretro.persistence.SourceGameGenres
import com.goldenageretro.persistence.SourceGenreWrite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Baseline435 scraper genre handoff over the accepted434 facade, on a disposable synthetic published store
 * (INV-47/48/89–96/152/157/159/166/332). Media is never downloaded here (no kinds are chosen); details are written to
 * the fixture's own folder so media/details independence is observable. No network, vault key or personal namespace.
 */
@RunWith(AndroidJUnit4::class)
class ScraperGenreImportTest {
    private val fixture = ScraperGenreImportFixture()

    @After fun close() = fixture.close()

    private val none = emptySet<MediaKind>()

    private fun id(index: Int) = fixture.games[index].gameId.toString()

    /** The offer exactly as the preview-aware lookup builds it: scope frozen first, from the preview itself. */
    private suspend fun offer(index: Int, genreIds: List<Int>?, malformed: Boolean = false): ScrapeLookup.Found {
        val scope = fixture.importer().prepare(fixture.games[index].gameId, fixture.games[index].identityLinkRevision)
        return ScrapeLookup.Found(fixture.answer(genreIds, malformed), scope)
    }

    private suspend fun fetched(index: Int, offer: ScrapeLookup.Found, details: Boolean = true): ScrapeOutcome.Saved {
        val outcome = fixture.scraper().fetch(id(index), offer, none, details)
        assertTrue("Media/details outcome stands on its own: $outcome", outcome is ScrapeOutcome.Saved)
        return outcome as ScrapeOutcome.Saved
    }

    @Test fun preparedOfferImportsMappedGenresUnderThePreviewsOwnIdentity() = runBlocking {
        fixture.enable()
        val offer = offer(0, listOf(2884))
        val frozen = offer.genreScope as ScraperGenreScope.Frozen
        assertEquals(fixture.games[0].gameId, frozen.scope.gameId)
        assertEquals(fixture.games[0].identityLinkRevision, frozen.scope.identityLinkRevision)
        val saved = fetched(0, offer)
        assertTrue("Only the facade's acknowledgment is Durable: ${saved.genres}", saved.genres is ScraperGenreOutcome.Durable)
        val stored = checkNotNull(fixture.observed(0))
        assertEquals(setOf("racing"), stored.genreIds.toSet())
        assertEquals(id(0), stored.gameId)
        assertEquals(5_000L, stored.atMillis)
        assertTrue(fixture.details(0).isFile)
        assertNull("No other game acquires the observation", fixture.observed(1))
    }

    @Test fun aCompleteEmptyAnswerIsStoredAsARealEmptyObservation() = runBlocking {
        fixture.enable()
        assertTrue(fetched(0, offer(0, emptyList())).genres is ScraperGenreOutcome.Durable)
        assertEquals(emptySet<String>(), checkNotNull(fixture.observed(0)).genreIds.toSet())
    }

    @Test fun theDefaultDisabledSourceStaysOffAndMediaIsStillSaved() = runBlocking {
        assertFalse(fixture.source.state().enabled)
        val offer = offer(0, listOf(2884))
        assertEquals(ScraperGenreScope.None(ScraperGenreSkip.DISABLED), offer.genreScope)
        val saved = fetched(0, offer)
        assertEquals(ScraperGenreOutcome.NotAttempted(ScraperGenreSkip.DISABLED), saved.genres)
        assertTrue("Details are saved although optional genres are off", saved.details && fixture.details(0).isFile)
        assertFalse("No lookup or fetch enables the source", fixture.source.state().enabled)
        assertNull(fixture.observed(0))
    }

    @Test fun detailsOptOutWritesNoGenres() = runBlocking {
        fixture.enable()
        val saved = fetched(0, offer(0, listOf(2884)), details = false)
        assertEquals(ScraperGenreOutcome.NotAttempted(ScraperGenreSkip.DETAILS_NOT_CHOSEN), saved.genres)
        assertFalse(fixture.details(0).exists())
        assertNull(fixture.observed(0))
    }

    @Test fun absentRejectedAndUnmappedAnswersStayDistinctAndKeepTheKnownSet() = runBlocking {
        fixture.enable()
        assertTrue(fetched(0, offer(0, listOf(2884))).genres is ScraperGenreOutcome.Durable)
        val before = fixture.observed(0)
        for ((answer, reason) in listOf(
            offer(0, null) to SourceGenreWrite.Reason.ABSENT,
            offer(0, null, malformed = true) to SourceGenreWrite.Reason.INVALID,
            offer(0, listOf(Int.MAX_VALUE)) to SourceGenreWrite.Reason.UNMAPPED,
        )) {
            assertEquals(ScraperGenreOutcome.Refused(reason), fetched(0, answer).genres)
            assertEquals(before, fixture.observed(0))
        }
    }

    @Test fun aWrongGameOrStaleIdentityNeverImports() = runBlocking {
        fixture.enable()
        val forFirst = offer(0, listOf(2884))
        assertEquals(ScraperGenreOutcome.NotAttempted(ScraperGenreSkip.WRONG_GAME), fetched(1, forFirst).genres)
        assertNull(fixture.observed(0))
        assertNull(fixture.observed(1))
        val relinked = fixture.importer().prepare(fixture.games[0].gameId, fixture.games[0].identityLinkRevision + 1)
        assertEquals(ScraperGenreScope.None(ScraperGenreSkip.NOT_CURRENT), relinked)
        fixture.unpublish(0)
        assertEquals(ScraperGenreOutcome.Refused(SourceGenreWrite.Reason.NOT_PUBLISHED), fetched(0, forFirst).genres)
        assertNull(fixture.observed(0))
    }

    @Test fun turningTheSourceOffAfterLookupRefusesTheFrozenOffer() = runBlocking {
        fixture.enable()
        val late = offer(0, listOf(2884))
        assertTrue(fixture.preference(false) is SourceGenreWrite.Durable)
        assertTrue(fetched(0, late).genres is ScraperGenreOutcome.Refused)
        assertNull(fixture.observed(0))
        fixture.enable()
        assertEquals("Re-enabling never revives the old offer",
            ScraperGenreOutcome.Refused(SourceGenreWrite.Reason.SOURCE_CHANGED), fetched(0, late).genres)
        assertNull(fixture.observed(0))
    }

    @Test fun signOutReferenceRevocationAfterLookupRefusesTheFrozenOffer() = runBlocking {
        val reference = fixture.syntheticReference()
        fixture.configure(reference)
        fixture.enable()
        val late = offer(0, listOf(2884))
        assertEquals(ProviderReferenceClear.Cleared,
            fixture.store.clearCredentialReference(SourceGameGenres.PROVIDER, reference))
        assertEquals(ScraperGenreOutcome.Refused(SourceGenreWrite.Reason.SOURCE_CHANGED), fetched(0, late).genres)
        assertNull(fixture.observed(0))
        assertTrue("Desired preference is independent of the credential", fixture.source.state().enabled)
        assertEquals(ScraperGenreScope.None(ScraperGenreSkip.DISABLED), offer(0, listOf(2884)).genreScope)
    }

    @Test fun aProviderChangeAfterLookupRefusesTheFrozenOffer() = runBlocking {
        val reference = fixture.syntheticReference()
        fixture.configure(reference)
        fixture.enable()
        val late = offer(0, listOf(2913))
        fixture.configure(reference, label = "Synthetic relabel")
        assertEquals(ScraperGenreOutcome.Refused(SourceGenreWrite.Reason.PROVIDER_CHANGED), fetched(0, late).genres)
        assertNull(fixture.observed(0))
    }

    @Test fun aCompetingObservationKeepsTheFirstAndRefusesTheStaleOffer() = runBlocking {
        fixture.enable()
        val first = offer(0, listOf(2884))
        val second = offer(0, listOf(2913))
        assertTrue(fetched(0, first).genres is ScraperGenreOutcome.Durable)
        assertEquals(ScraperGenreOutcome.Refused(SourceGenreWrite.Reason.CONFLICT), fetched(0, second).genres)
        assertEquals(setOf("racing"), fixture.observed(0)?.genreIds?.toSet())
    }

    @Test fun anExactHistoricalRetryAfterOffDoesNotResurrectGenres() = runBlocking {
        fixture.enable()
        val importer = fixture.importer()
        val (command, skipped) = importer.command(offer(0, listOf(2884)), id(0), true)
        assertNull(skipped)
        val accepted = importer.import(checkNotNull(command))
        assertTrue(accepted is ScraperGenreOutcome.Durable)
        assertTrue(fixture.preference(false) is SourceGenreWrite.Durable)
        assertEquals("Same command answers from its retained receipt", accepted, importer.import(command))
        assertNull(fixture.observed(0))
        assertEquals(ScraperGenreScope.None(ScraperGenreSkip.DISABLED), offer(0, listOf(2884)).genreScope)
    }

    @Test fun cancellationPropagatesAndWritesNothing() = runBlocking {
        fixture.enable()
        val importer = fixture.importer()
        val command = checkNotNull(importer.command(offer(0, listOf(2884)), id(0), true).first)
        val failure = runCatching {
            coroutineScope {
                cancel()
                importer.import(command)
            }
        }.exceptionOrNull()
        assertTrue("Cancellation is not swallowed: $failure", failure is CancellationException)
        assertNull(fixture.observed(0))
        assertNull(fixture.source.receipt(command.request))
    }

    @Test fun aStorageFailureIsUnavailableAndTheExactRetryThenCommits() = runBlocking {
        fixture.enable()
        val importer = fixture.importer()
        val command = checkNotNull(importer.command(offer(0, listOf(2884)), id(0), true).first)
        fixture.failSourceWrites(true)
        val failed = try { importer.import(command) } finally { fixture.failSourceWrites(false) }
        assertEquals(ScraperGenreOutcome.Unavailable, failed)
        assertNull(fixture.observed(0))
        assertNull(fixture.source.receipt(command.request))
        assertTrue(importer.import(command) is ScraperGenreOutcome.Durable)
        assertEquals(setOf("racing"), fixture.observed(0)?.genreIds?.toSet())
    }

    @Test fun aStorageFailureLeavesTheMediaOutcomeIndependent() = runBlocking {
        fixture.enable()
        val offer = offer(0, listOf(2884))
        fixture.failSourceWrites(true)
        val saved = try { fetched(0, offer) } finally { fixture.failSourceWrites(false) }
        assertEquals(ScraperGenreOutcome.Unavailable, saved.genres)
        assertTrue("Details were kept although genres were not", saved.details && fixture.details(0).isFile)
        assertNull(fixture.observed(0))
    }

    @Test fun unreadableSourceMetadataIsDistinctFromDisabledAndEmpty() = runBlocking {
        fixture.enable()
        assertTrue(fetched(0, offer(0, emptyList())).genres is ScraperGenreOutcome.Durable)
        val frozen = offer(0, listOf(2884))
        fixture.corruptObservation()
        assertEquals(ScraperGenreScope.None(ScraperGenreSkip.UNREADABLE), offer(0, listOf(2884)).genreScope)
        assertEquals(ScraperGenreOutcome.Refused(SourceGenreWrite.Reason.UNREADABLE), fetched(0, frozen).genres)
    }

    @Test fun refusedMediaDetailsDoNotEraseAnAcknowledgedGenreImport972() = runBlocking {
        fixture.enable()
        assertTrue(fixture.details(0).mkdirs())
        val saved = fetched(0, offer(0, listOf(2884)))
        assertFalse(saved.details)
        assertEquals(1, saved.failures)
        assertFalse(saved.successful)
        assertTrue(saved.genres is ScraperGenreOutcome.Durable)
        assertEquals(setOf("racing"), fixture.observed(0)?.genreIds?.toSet())
        assertTrue(fixture.details(0).isDirectory)
    }

    @Test fun theLegacyStringRouteNeverImportsGenres() = runBlocking {
        fixture.enable()
        val answer = fixture.answer(listOf(2884))
        val legacy = fixture.scraper().fetch(id(0), answer, none, true)
        assertEquals(ScrapeOutcome.Saved(0, true), legacy)
        assertEquals(ScraperGenreOutcome.NotAttempted(ScraperGenreSkip.LEGACY_ROUTE), (legacy as ScrapeOutcome.Saved).genres)
        val unscoped = fetched(0, ScrapeLookup.Found(answer))
        assertEquals(ScraperGenreOutcome.NotAttempted(ScraperGenreSkip.LEGACY_ROUTE), unscoped.genres)
        assertNull(fixture.observed(0))
    }

    @Test fun batchHandoffCarriesEachPreviewsOwnScopeToItsOwnFetch() = runBlocking {
        fixture.enable()
        val importer = fixture.importer()
        val scraper = fixture.scraper(importer)
        val choice = ScrapeChoice.Choice(none, true)
        val answers = mapOf(fixture.games[0].gameId to listOf(2884), fixture.games[1].gameId to listOf(2913))
        val looked = mutableListOf<java.util.UUID>()
        var requests = 0
        for (index in 0..1) {
            val outcome = BatchScrape.scrapeGame(fixture.games[index], choice,
                { preview ->
                    looked += preview.gameId
                    ScrapeLookup.Found(fixture.answer(answers.getValue(preview.gameId)),
                        importer.prepare(preview.gameId, preview.identityLinkRevision))
                },
                { forId, found -> scraper.fetch(forId, found, choice.kinds, choice.details) }) { requests += it }
            assertTrue(outcome is ScrapeOutcome.Saved && outcome.genres is ScraperGenreOutcome.Durable)
        }
        assertEquals(listOf(fixture.games[0].gameId, fixture.games[1].gameId), looked)
        assertEquals("One lookup each, no media kinds chosen", 2, requests)
        assertEquals(setOf("racing"), fixture.observed(0)?.genreIds?.toSet())
        assertEquals(setOf("golf"), fixture.observed(1)?.genreIds?.toSet())
        assertNull(fixture.observed(2))
        val stopped = BatchScrape.scrapeGame(fixture.games[2], choice, { ScrapeLookup.Stopped(ScrapeOutcome.NoSystem) },
            { _, _ -> error("A stopped lookup is never fetched") }) { requests += it }
        assertEquals(ScrapeOutcome.NoSystem, stopped)
        assertEquals(2, requests)
        assertNull(fixture.observed(2))
    }

    // Root C1: the lost committed reply, the preview lookup's own ordering and the cancellation/unavailable boundary.

    @Test fun aLostCommittedReplyIsAcknowledgedFromThatExactCommandsReceipt() = runBlocking {
        fixture.enable()
        var writes = 0
        var committed: SourceGenreWrite? = null
        var afterCommit: com.goldenageretro.persistence.SourceGenreState? = null
        val importer = fixture.importer(write = { request ->
            writes++
            committed = set(request)
            afterCommit = state()
            throw IllegalStateException("synthetic lost reply after commit")
        })
        val command = checkNotNull(importer.command(offer(0, listOf(2884)), id(0), true).first)
        val outcome = importer.import(command)
        val acknowledged = committed
        assertTrue("The real facade write committed: $acknowledged", acknowledged is SourceGenreWrite.Durable)
        val revision = (acknowledged as SourceGenreWrite.Durable).revision
        assertEquals(ScraperGenreOutcome.Durable(revision), outcome)
        assertEquals("One write; inspection never writes again", 1, writes)
        assertEquals("No further mutation after the lost reply", afterCommit, fixture.source.state())
        assertEquals(acknowledged, fixture.source.receipt(command.request))
        assertEquals(setOf("racing"), fixture.observed(0)?.genreIds?.toSet())
    }

    @Test fun aLostReplyInspectedAfterSourceOffAcknowledgesHistoryWithoutResurrection() = runBlocking {
        fixture.enable()
        var writes = 0
        var committed: SourceGenreWrite? = null
        val importer = fixture.importer(write = { request ->
            writes++
            committed = set(request)
            assertTrue(fixture.preference(false) is SourceGenreWrite.Durable)
            throw IllegalStateException("synthetic lost reply after commit")
        })
        val command = checkNotNull(importer.command(offer(0, listOf(2884)), id(0), true).first)
        val outcome = importer.import(command)
        val acknowledged = committed
        assertTrue(acknowledged is SourceGenreWrite.Durable)
        assertEquals(ScraperGenreOutcome.Durable((acknowledged as SourceGenreWrite.Durable).revision), outcome)
        assertEquals(1, writes)
        assertNull("History is acknowledged; source data is not resurrected", fixture.observed(0))
        assertEquals(ScraperGenreScope.None(ScraperGenreSkip.DISABLED), offer(0, listOf(2884)).genreScope)
    }

    @Test fun aClosedStoreMakesPreparationUnavailableNotDisabledOrUnreadable() = runBlocking {
        val importer = fixture.importer()
        val game = fixture.games[0]
        assertEquals(ScraperGenreScope.None(ScraperGenreSkip.DISABLED), importer.prepare(game.gameId, game.identityLinkRevision))
        fixture.enable()
        assertTrue(importer.prepare(game.gameId, game.identityLinkRevision) is ScraperGenreScope.Frozen)
        fixture.closeStore()
        assertEquals(ScraperGenreScope.None(ScraperGenreSkip.UNAVAILABLE),
            importer.prepare(game.gameId, game.identityLinkRevision))
    }

    @Test fun aCancellationAlongsideAWriteFailureIsNotSwallowed() = runBlocking {
        fixture.enable()
        val importer = fixture.importer(write = {
            currentCoroutineContext().cancel()
            throw IllegalStateException("synthetic failure alongside cancellation")
        })
        val command = checkNotNull(importer.command(offer(0, listOf(2884)), id(0), true).first)
        val failure = runCatching { coroutineScope { importer.import(command) } }.exceptionOrNull()
        assertTrue("Neither Unavailable nor receipt inspection: $failure", failure is CancellationException)
        assertNull(fixture.source.receipt(command.request))
        assertNull(fixture.observed(0))
    }

    @Test fun previewLookupFreezesTheScopeBeforeTheRequestStage() = runBlocking {
        fixture.enable()
        var stages = 0
        val scraper = fixture.scraper(stage = { forId, _ ->
            stages++
            assertEquals(id(0), forId)
            assertTrue(fixture.preference(false) is SourceGenreWrite.Durable)
            ScrapeLookup.Found(fixture.answer(listOf(2884)))
        })
        val found = scraper.lookup(fixture.games[0])
        assertEquals(1, stages)
        assertTrue("Prepared before the request, not after: $found",
            found is ScrapeLookup.Found && found.genreScope is ScraperGenreScope.Frozen)
        val offered = found as ScrapeLookup.Found
        val frozen = (offered.genreScope as ScraperGenreScope.Frozen).scope
        assertEquals(fixture.games[0].gameId, frozen.gameId)
        assertEquals(fixture.games[0].identityLinkRevision, frozen.identityLinkRevision)
        assertTrue(fetched(0, offered).genres is ScraperGenreOutcome.Refused)
        assertNull(fixture.observed(0))
    }

    @Test fun previewLookupKeepsItsOwnScopeOverAFabricatedProviderIdentity() = runBlocking {
        fixture.enable()
        val foreign = offer(1, listOf(2913))
        val scraper = fixture.scraper(stage = { _, _ -> ScrapeLookup.Found(fixture.answer(listOf(2884)), foreign.genreScope) })
        val found = scraper.lookup(fixture.games[0]) as ScrapeLookup.Found
        assertEquals(fixture.games[0].gameId, (found.genreScope as ScraperGenreScope.Frozen).scope.gameId)
        assertEquals("990001", found.game.id)
        assertEquals("Provider Title Unrelated", found.game.title)
        assertTrue(fetched(0, found).genres is ScraperGenreOutcome.Durable)
        assertEquals(setOf("racing"), fixture.observed(0)?.genreIds?.toSet())
        assertNull(fixture.observed(1))
    }

    @Test fun previewLookupDoesNotScopeASourceEnabledAfterPreparation() = runBlocking {
        val scraper = fixture.scraper(stage = { _, _ ->
            fixture.enable()
            ScrapeLookup.Found(fixture.answer(listOf(2884)))
        })
        val found = scraper.lookup(fixture.games[0]) as ScrapeLookup.Found
        assertEquals("Never prepared again after the answer",
            ScraperGenreScope.None(ScraperGenreSkip.DISABLED), found.genreScope)
        assertEquals(ScraperGenreOutcome.NotAttempted(ScraperGenreSkip.DISABLED), fetched(0, found).genres)
        assertNull(fixture.observed(0))
    }

    @Test fun aStoppedPreviewLookupCarriesNoOfferAndWritesNothing() = runBlocking {
        fixture.enable()
        val stopped = ScrapeLookup.Stopped(ScrapeOutcome.Failed(ScraperResult.NotFound))
        val scraper = fixture.scraper(stage = { _, _ -> stopped })
        assertEquals(stopped, scraper.lookup(fixture.games[0]))
        assertNull(fixture.observed(0))
    }

    @Test fun aCancelledPreviewLookupNeverReachesOrOutlivesTheRequestStage() = runBlocking {
        fixture.enable()
        var stages = 0
        val before = fixture.scraper(stage = { _, _ -> stages++; ScrapeLookup.Found(fixture.answer(listOf(2884))) })
        val early = runCatching { coroutineScope { cancel(); before.lookup(fixture.games[0]) } }.exceptionOrNull()
        assertTrue("Cancelled before the request: $early", early is CancellationException)
        assertEquals(0, stages)
        val during = fixture.scraper(stage = { _, _ ->
            stages++
            currentCoroutineContext().cancel()
            currentCoroutineContext().ensureActive()
            ScrapeLookup.Found(fixture.answer(listOf(2884)))
        })
        val late = runCatching { coroutineScope { during.lookup(fixture.games[0]) } }.exceptionOrNull()
        assertTrue("Cancelled during the request: $late", late is CancellationException)
        assertEquals(1, stages)
        assertNull(fixture.observed(0))
    }
}
