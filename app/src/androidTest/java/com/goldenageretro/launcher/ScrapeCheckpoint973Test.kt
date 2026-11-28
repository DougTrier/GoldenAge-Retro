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
import com.goldenageretro.launcher.art.FreeArtStop
import com.goldenageretro.launcher.art.FreeBoxArt
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.security.http.BoundedHttps
import com.goldenageretro.security.http.Channel
import com.goldenageretro.security.http.Connector
import com.goldenageretro.security.http.HostResolver
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import com.goldenageretro.launcher.art.FreeArtBatch
import com.goldenageretro.launcher.art.FreeArtOutcome
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.scrape.ArtSource
import com.goldenageretro.launcher.scrape.BatchScrape
import com.goldenageretro.launcher.scrape.BatchScrapeInput
import com.goldenageretro.launcher.scrape.BatchState
import com.goldenageretro.launcher.scrape.CapturedScrapeInput
import com.goldenageretro.launcher.scrape.ListScrapeInput
import com.goldenageretro.launcher.scrape.OneGameScrape
import com.goldenageretro.launcher.scrape.ScrapeAdmission
import com.goldenageretro.launcher.scrape.ScrapeCheckpoint
import com.goldenageretro.launcher.scrape.ScrapeChoice
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScrapeRequestBudget
import com.goldenageretro.launcher.scrape.ScrapeRunChoices
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ScrapeRunDisposition
import com.goldenageretro.persistence.ScrapeRunOptions
import com.goldenageretro.persistence.ScrapeRunProvider
import com.goldenageretro.persistence.ScrapeRunRead
import com.goldenageretro.persistence.ScrapeRunState
import com.goldenageretro.security.CredentialResult
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real app workers/admitted SQL/media; only service I/O is synthetic. No actual account or process-death claim. */
@RunWith(AndroidJUnit4::class)
class ScrapeCheckpoint973Test {
    private var fixture = ScraperGenreImportFixture()
    private val oldScreen = BatchScrape.scraperFactory
    private val oldAccount = BatchScrape.accountRead
    private val oldFree = FreeArtBatch.fetchGame
    private val oldFreeFailure = FreeArtBatch.failureObserved
    private val oldScreenArt = BatchScrape.artFactory
    private val oldFreeArt = FreeArtBatch.artFactory
    private val free = ScrapeRunChoices.free()

    @Before fun bindOwnedArt() {
        BatchScrape.accountRead = { _, _ -> ScraperResult.Ok(null) }
        BatchScrape.artFactory = { GameArt(it) }
        FreeArtBatch.artFactory = { GameArt(it) }
    }

    @After fun cleanup() = runBlocking {
        BatchScrape.stop(); FreeArtBatch.stop()
        withTimeout(30_000) { BatchScrape.awaitStopped(); FreeArtBatch.awaitStopped() }
        BatchScrape.scraperFactory = oldScreen; FreeArtBatch.fetchGame = oldFree
        BatchScrape.accountRead = oldAccount
        FreeArtBatch.failureObserved = oldFreeFailure
        BatchScrape.artFactory = oldScreenArt; FreeArtBatch.artFactory = oldFreeArt
        fixture.close()
    }

    private suspend fun input(captured: Boolean): BatchScrapeInput {
        val list = ListScrapeInput(fixture.games)
        if (!captured) return list
        val snapshot = checkNotNull(list.seal(fixture.context, ScrapeRunProvider.FREE_ART))
        return CapturedScrapeInput(LibraryShelf.open(fixture.context).bulkCapture(), snapshot)
    }

    private suspend fun claim(checkpoint: ScrapeCheckpoint): BatchScrapeInput.Item = checkNotNull(checkpoint.next {
        ScrapeAdmission.Run(checkNotNull(ScrapeRequestBudget(0, null).acquire(2)))
    })

    private suspend fun usableLogin(): ScraperLogin {
        val login = ScraperLogin(fixture.context)
        val read = login.observe()
        val problem = (read as? CredentialResult.Failure)?.reason ?:
            (read as? CredentialResult.Success)?.value?.problem
        assertTrue("Owned vault precondition failed: $problem", read is CredentialResult.Success && problem == null)
        return login
    }

    @Test fun failingArtworkEndpointDoesNotClassify158GamesAsUnmatched() = runBlocking {
        fixture.close()
        fixture = ScraperGenreImportFixture(gameCount = 158)
        val calls = AtomicInteger()
        val socket = Connector { _, target, _, _ ->
            assertEquals("raw.githubusercontent.com", target.host)
            calls.incrementAndGet()
            object : Channel {
                override val input = ByteArrayInputStream(
                    "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray(Charsets.US_ASCII))
                override val output = ByteArrayOutputStream()
                override fun readTimeout(millis: Int) = Unit
                override fun close() {
                    val request = output.toString(Charsets.US_ASCII.name()).lineSequence().first()
                    assertEquals("GET /libretro-thumbnails/Nintendo_-_Super_Nintendo_Entertainment_System/master/" +
                        "Named_Boxarts/F-Zero%20%28USA%29.png HTTP/1.1", request)
                }
            }
        }
        val https = BoundedHttps(
            resolver = HostResolver { listOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))) },
            connector = socket,
        )
        FreeArtBatch.fetchGame = { context, game, _, run, requested ->
            FreeBoxArt.fetch(context, game.gameId.toString(), "nes", game.title, https, run, requested)
        }
        assertTrue(FreeArtBatch.start(fixture.context, fixture.games, "158-game endpoint regression"))
        withTimeout(30_000) { FreeArtBatch.awaitStopped() }
        val ended = checkNotNull(FreeArtBatch.progress.value)
        assertEquals(158, ended.total)
        assertEquals(0, ended.notFound)
        assertEquals(0, ended.added)
        assertEquals(1, ended.failed)
        assertEquals(1, ended.checked)
        assertEquals(0L, ended.requests)
        assertEquals(1, calls.get())
        assertEquals(FreeArtStop.EndpointUnavailable, ended.stoppedBy)
    }

    @Test fun sealedListReopensOnlyRemainingOriginals973() = runBlocking {
        val copied = fixture.games.take(2).toMutableList()
        val original = copied.map { it.gameId }.toSet()
        val source = ListScrapeInput(copied); copied.clear()
        val checkpoint = checkNotNull(ScrapeCheckpoint.start(fixture.context, source, free))
        val first = claim(checkpoint)
        val game = checkNotNull(first.game)
        val kept = ScrapedMedia(fixture.context).saveAcknowledged(game.gameId.toString(), fixture.answer(null),
            mapOf(MediaKind.BOX to byteArrayOf(1)), false)
        assertEquals(1, kept.files)
        checkpoint.finish(first, ScrapeRunDisposition.SAVED, 0); first.allowance?.close()
        val record = checkpoint.record
        checkpoint.close()
        val identity = fixture.reopenIdentity(); fixture.closeStore()
        fixture = ScraperGenreImportFixture(reopen = identity)
        val reopened = LibraryScrapeRuns.open(fixture.context).inspect(record.plan.identity.jobId)
            as ScrapeRunRead.Recorded
        assertEquals(1L, reopened.record.counts.saved)
        assertEquals(free, reopened.record.plan.options)
        val resumed = checkNotNull(ScrapeCheckpoint.resume(fixture.context, record.plan.identity.jobId, free))
        try {
            val next = claim(resumed)
            assertTrue(checkNotNull(next.game).gameId != game.gameId)
            assertEquals(original, setOf(game.gameId, checkNotNull(next.game).gameId))
            resumed.finish(next, ScrapeRunDisposition.SKIPPED, 0); next.allowance?.close()
            assertEquals(ScrapeRunState.COMPLETE, resumed.record.state)
        } finally { resumed.close() }
    }

    @Test fun capturedInputRetainsOriginalSnapshotAndMissingTarget973() = runBlocking {
        val sealed = input(true) as CapturedScrapeInput
        val original = checkNotNull(sealed.seal(fixture.context, ScrapeRunProvider.FREE_ART))
        val checkpoint = checkNotNull(ScrapeCheckpoint.start(fixture.context, sealed, free))
        try {
            assertEquals(original.operationId, checkpoint.record.plan.identity.captureId)
            val missing = fixture.games.minBy { it.gameId.toString() }
            fixture.unpublish(fixture.games.indexOf(missing))
            val next = checkNotNull(checkpoint.next { candidate -> assertNull(candidate); ScrapeAdmission.Skip })
            assertNull(next.game)
            assertEquals(missing.gameId, checkNotNull(next.checkpoint).pending.gameId)
            checkpoint.finish(next, ScrapeRunDisposition.SKIPPED, 0)
            assertEquals(1L, checkpoint.record.counts.skipped)
        } finally { checkpoint.close() }
    }

    @Test fun pendingAndAlreadyLiveJobsNeverGrantResume973() = runBlocking {
        val checkpoint = checkNotNull(ScrapeCheckpoint.start(fixture.context, input(false), free))
        val id = checkpoint.record.plan.identity.jobId
        assertNull("one process must not obtain another live job owner",
            ScrapeCheckpoint.resume(fixture.context, id, free))
        val pending = claim(checkpoint); pending.allowance?.close(); checkpoint.close()
        assertNull("an interrupted intent must not grant execution", ScrapeCheckpoint.resume(fixture.context, id, free))
        val inspected = LibraryScrapeRuns.open(fixture.context).inspect(id) as ScrapeRunRead.Recorded
        assertEquals(0L, inspected.record.counts.processed)
        assertEquals(1, inspected.record.pending.size)
    }

    @Test fun cancelPreservesOutcomesAndStopsNewClaims973() = runBlocking {
        val checkpoint = checkNotNull(ScrapeCheckpoint.start(fixture.context, input(false), free))
        try {
            val first = claim(checkpoint)
            checkpoint.finish(first, ScrapeRunDisposition.FAILED, 0); first.allowance?.close()
            assertTrue(checkpoint.cancel())
            assertEquals(1L, checkpoint.record.counts.failed)
            assertEquals(ScrapeRunState.CANCELLED, checkpoint.record.state)
            assertNull(checkpoint.next { error("Cancel must stop before preflight") })
            assertNull(ScrapeCheckpoint.resume(fixture.context, checkpoint.record.plan.identity.jobId, free))
        } finally { checkpoint.close() }
    }

    @Test fun immutableOptionsRejectEqualRevisionOtherCredential973() = runBlocking {
        val options = ScrapeRunOptions(ScrapeRunProvider.SCREEN_SCRAPER, 0, true, 7, "ab".repeat(32))
        val checkpoint = checkNotNull(ScrapeCheckpoint.start(fixture.context, input(false), options))
        val id = checkpoint.record.plan.identity.jobId; checkpoint.close()
        assertNull(ScrapeCheckpoint.resume(fixture.context, id, options.copy(credentialBinding = "cd".repeat(32))))
        assertNull(ScrapeCheckpoint.resume(fixture.context, id, options.copy(roles = 2)))
        val same = checkNotNull(ScrapeCheckpoint.resume(fixture.context, id, options))
        assertEquals(options, same.record.plan.options); same.close()
    }

    @Test fun sourceRelinkCannotBecomeTheClaimedOriginal973() = runBlocking {
        val checkpoint = checkNotNull(ScrapeCheckpoint.start(fixture.context, input(false), free))
        try {
            val first = fixture.games.minBy { it.gameId.toString() }
            fixture.database().use { db ->
                db.prepare("UPDATE game_identity SET linkRevision=2 WHERE gameId=?").use { statement ->
                    statement.bindText(1, first.gameId.toString()); statement.step()
                }
            }
            val next = checkNotNull(checkpoint.next { preview -> assertNull(preview); ScrapeAdmission.Skip })
            assertNull(next.game)
            assertEquals(first.gameId, checkNotNull(next.checkpoint).pending.gameId)
            checkpoint.finish(next, ScrapeRunDisposition.SKIPPED, 0)
        } finally { checkpoint.close() }
    }

    @Test fun screenWorkerBothInputsPauseResumeWithoutRepeating973() = runBlocking {
        for (captured in listOf(false, true)) {
            val calls = mutableListOf<UUID>()
            BatchScrape.scraperFactory = { context, login, observed, requested ->
                OneGameScrape(context, login, fixture.importer(), lookupStage = { id, _ ->
                    calls += UUID.fromString(id)
                    if (calls.size == 1) BatchScrape.stop()
                    ScrapeLookup.Found(fixture.answer(null))
                }, expected = observed, requestStarted = requested)
            }
            val login = usableLogin()
            assertTrue(BatchScrape.start(fixture.context, "Owned973", input(captured),
                ScrapeChoice.Choice(emptySet(), true), login))
            withTimeout(30_000) { BatchScrape.awaitStopped() }
            val paused = checkNotNull(BatchScrape.progress.value)
            assertEquals(BatchState.STOPPED, paused.state)
            assertEquals(1, paused.done)
            val id = checkNotNull(paused.jobId)
            assertTrue(ScrapeChoice(fixture.context).save(ScrapeChoice.Choice(setOf(MediaKind.BOX), false)))
            assertTrue(BatchScrape.resume(fixture.context, id, "Owned973", login))
            withTimeout(30_000) { BatchScrape.awaitStopped() }
            val done = checkNotNull(BatchScrape.progress.value)
            assertEquals(BatchState.FINISHED, done.state)
            assertEquals(3, done.saved)
            assertEquals(fixture.games.map { it.gameId }.toSet(), calls.toSet())
            assertEquals(3, calls.size)
            fixture.games.indices.forEach { assertTrue(fixture.details(it).isFile) }
            if (!captured) { fixture.close(); fixture = ScraperGenreImportFixture() }
        }
    }

    @Test fun freeWorkerBothInputsPauseResumeWithoutRepeating973() = runBlocking {
        for (captured in listOf(false, true)) {
            val media = ScrapedMedia(fixture.context)
            val targetId = fixture.games.first().gameId.toString()
            val nonCovers = mapOf(MediaKind.SCREENSHOT to byteArrayOf(2), MediaKind.LOGO to byteArrayOf(3))
            assertEquals(2, media.save(targetId, fixture.answer(null), nonCovers, details = false))
            val calls = mutableListOf<UUID>()
            var failure: Throwable? = null
            FreeArtBatch.failureObserved = { failure = it }
            FreeArtBatch.fetchGame = { context, game, _, _, requested ->
                requested(); calls += game.gameId
                if (calls.size == 1) FreeArtBatch.stop()
                val kept = ScrapedMedia(context).saveAcknowledged(game.gameId.toString(), fixture.answer(null),
                    mapOf(MediaKind.BOX to byteArrayOf(1)), details = false,
                    source = ArtSource.LIBRETRO, onlyMissing = true)
                FreeArtOutcome.Saved(kept.files, kept.failures)
            }
            assertTrue(FreeArtBatch.start(fixture.context, input(captured)))
            withTimeout(30_000) { FreeArtBatch.awaitStopped() }
            val paused = checkNotNull(FreeArtBatch.progress.value)
            failure?.let { throw AssertionError("Owned free-art worker failed before provider callback", it) }
            assertFalse("Free worker interrupted after ${calls.size} callbacks: $failure", paused.interrupted)
            assertEquals(1, paused.checked)
            assertTrue(FreeArtBatch.resume(fixture.context, checkNotNull(paused.jobId)))
            withTimeout(30_000) { FreeArtBatch.awaitStopped() }
            val done = checkNotNull(FreeArtBatch.progress.value)
            assertFalse(done.interrupted)
            assertEquals(3, done.added)
            assertEquals(3L, done.requests)
            assertEquals(fixture.games.map { it.gameId }.toSet(), calls.toSet())
            assertEquals(3, calls.size)
            val pictures = checkNotNull(media.read(targetId)).kinds
            assertTrue(MediaKind.BOX in pictures)
            assertEquals(ArtSource.LIBRETRO, media.sources(targetId, MediaKind.BOX).first)
            for ((kind, expected) in nonCovers) {
                val file = File(checkNotNull(pictures[kind]?.path))
                assertArrayEquals(expected, file.readBytes())
                assertEquals(ArtSource.SCREENSCRAPER, media.sources(targetId, kind).first)
            }
            if (!captured) { fixture.close(); fixture = ScraperGenreImportFixture() }
        }
    }

    @Test fun freeWorkerOverlapsDistinctProvidersAndKeepsExistingArt() = runBlocking {
        fixture.close()
        fixture = ScraperGenreImportFixture(mixedArtPlatforms = true)
        val games = fixture.games
        val platforms = com.goldenageretro.persistence.LibrarySearchInput.platforms(fixture.context)
        assertTrue("Mixed platform fixture was refused: $platforms", platforms is com.goldenageretro.persistence.LibraryPlatformRead.Ready)
        var failure: Throwable? = null
        FreeArtBatch.failureObserved = { failure = it }
        val consoleStarted = CompletableDeferred<Unit>()
        val steamStarted = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val media = ScrapedMedia(fixture.context)
        val existing = com.goldenageretro.launcher.scrape.ArtSource.SCREENSCRAPER
        val id = games[1].gameId.toString()
        FreeArtBatch.fetchGame = { _, game, _, _, request ->
            request()
            calls.incrementAndGet()
            if (FreeBoxArt.usesSteam(game.platformId)) {
                consoleStarted.await()
                FreeArtBatch.stop()
                assertEquals(1, media.saveAcknowledged(id, fixture.answer(null),
                    mapOf(MediaKind.BOX to byteArrayOf(1)), false, existing).files)
                val kept = media.saveAcknowledged(id, fixture.answer(null), mapOf(MediaKind.BOX to byteArrayOf(2)),
                    false, com.goldenageretro.launcher.scrape.ArtSource.STEAM, onlyMissing = true)
                assertEquals(0, kept.files)
                assertEquals(0, kept.failures)
                steamStarted.complete(Unit)
                FreeArtOutcome.AlreadyHasArt
            } else {
                consoleStarted.complete(Unit)
                steamStarted.await()
                FreeArtOutcome.NotFound
            }
        }
        assertTrue(FreeArtBatch.start(fixture.context, ListScrapeInput(games)))
        try {
            withTimeout(15_000) { FreeArtBatch.awaitStopped() }
            val state = checkNotNull(FreeArtBatch.progress.value)
            failure?.let { throw AssertionError("Free artwork worker interrupted after ${calls.get()} dispatches", it) }
            assertFalse("Unexpected interrupted state after ${calls.get()} dispatches: $state", state.interrupted)
            assertEquals(2, calls.get())
            assertEquals(2, state.checked)
            assertEquals(1, state.notFound)
            assertEquals(0, state.skipped)
            assertEquals(1, state.failed)
            assertEquals(0, state.added)
            assertEquals(2L, state.requests)
            val job = LibraryScrapeRuns.open(fixture.context)
            val retained = job.item(checkNotNull(state.jobId), games[1].gameId) as ScrapeRunRead.Item
            assertEquals(ScrapeRunDisposition.FAILED, retained.item.disposition)
            assertEquals(1L, retained.item.requests)
            assertEquals(existing to emptyList<com.goldenageretro.launcher.scrape.ArtSource>(), media.sources(id, MediaKind.BOX))
        } finally { steamStarted.complete(Unit); consoleStarted.complete(Unit) }
    }

    @Test fun knownProviderPauseDoesNotClaimOrDispatchAnAnonymousGame973() = runBlocking {
        AppProviderPauses.of(fixture.context).record("api.screenscraper.fr", null)
        var dispatched = 0
        BatchScrape.scraperFactory = { context, login, observed, requested ->
            OneGameScrape(context, login, fixture.importer(), lookupStage = { _, _ ->
                dispatched++; error("Known host pause must stop before provider lookup")
            }, expected = observed, requestStarted = { dispatched++; requested() })
        }
        assertTrue(BatchScrape.start(fixture.context, "Owned pause973", input(false),
            ScrapeChoice.Choice(emptySet(), true), usableLogin()))
        withTimeout(30_000) { BatchScrape.awaitStopped() }
        val paused = checkNotNull(BatchScrape.progress.value)
        assertEquals(BatchState.WAITING, paused.state)
        assertEquals(0, paused.done)
        assertEquals(0, paused.requests)
        assertEquals(0, dispatched)
        val recorded = LibraryScrapeRuns.open(fixture.context).inspect(checkNotNull(paused.jobId))
            as ScrapeRunRead.Recorded
        assertEquals(0L, recorded.record.claimed)
        assertTrue(recorded.record.pending.isEmpty())
    }

    @Test fun boundWorkerPreservesGenreAcknowledgmentWhenAllDetailsWritesRefuse973() = runBlocking {
        fixture.enable()
        fixture.games.indices.forEach { assertTrue(fixture.details(it).mkdirs()) }
        BatchScrape.scraperFactory = { context, login, observed, requested ->
            OneGameScrape(context, login, fixture.importer(), lookupStage = { _, _ ->
                ScrapeLookup.Found(fixture.answer(listOf(2884)))
            }, expected = observed, requestStarted = requested)
        }
        assertTrue(BatchScrape.start(fixture.context, "Owned refused973", input(false),
            ScrapeChoice.Choice(emptySet(), true), usableLogin()))
        withTimeout(30_000) { BatchScrape.awaitStopped() }
        val done = checkNotNull(BatchScrape.progress.value)
        assertEquals(BatchState.FINISHED, done.state)
        assertEquals(0, done.saved)
        assertEquals(3, done.failed)
        fixture.games.indices.forEach { assertEquals(setOf("racing"), fixture.observed(it)?.genreIds?.toSet()) }
    }
}
