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
import com.goldenageretro.launcher.art.FreeArtBatch
import com.goldenageretro.launcher.art.FreeArtOutcome
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.scrape.BatchScrape
import com.goldenageretro.launcher.scrape.BatchState
import com.goldenageretro.launcher.scrape.ListScrapeInput
import com.goldenageretro.launcher.scrape.ScrapeCheckpoint
import com.goldenageretro.launcher.scrape.ScrapeChoice
import com.goldenageretro.launcher.scrape.ScrapeRetryCommand
import com.goldenageretro.launcher.scrape.ScrapeRetryControl
import com.goldenageretro.launcher.scrape.ScrapeRunChoices
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.launcher.scrape.ScraperResult
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ScrapeRunCompletion
import com.goldenageretro.persistence.ScrapeRunDisposition
import com.goldenageretro.persistence.ScrapeRunOptions
import com.goldenageretro.persistence.ScrapeRunRead
import com.goldenageretro.persistence.ScrapeRunRecord
import com.goldenageretro.persistence.ScrapeRunState
import com.goldenageretro.security.CredentialResult
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exact new retry integration over real Selected capture/journal owners; provider I/O is synthetic. */
@RunWith(AndroidJUnit4::class)
class ScrapeRetry978Test {
    private val fixture = ScraperGenreImportFixture(4)
    private val journal get() = LibraryScrapeRuns.open(fixture.context)
    private val oldAccount = BatchScrape.accountRead
    private val oldFetch = FreeArtBatch.fetchGame
    private val oldArt = FreeArtBatch.artFactory
    private val release = CountDownLatch(1)

    @After fun cleanup() {
        FreeArtBatch.stop(); BatchScrape.stop(); release.countDown()
        runBlocking { withTimeout(30_000) { FreeArtBatch.awaitStopped(); BatchScrape.awaitStopped() } }
        BatchScrape.accountRead = oldAccount; FreeArtBatch.fetchGame = oldFetch; FreeArtBatch.artFactory = oldArt
        BatchScrape.dismiss(); fixture.close()
    }

    @Test fun retryRetainsOriginalOptionsTargetsAndSavedHistory978() = runBlocking {
        val observed = (ScraperLogin(fixture.context).observe() as CredentialResult.Success).value
        var original = seedScrape978(fixture, ScrapeRunChoices.screen(ScrapeChoice.Choice(emptySet(), true), observed))
        val saved = journal.claim(original, UUID.randomUUID()) as ScrapeRunRead.Claimed
        val media = ScrapedMedia(fixture.context).saveAcknowledged(saved.item.pending.gameId.toString(),
            fixture.answer(null), mapOf(MediaKind.BOX to byteArrayOf(9, 7, 8)), false)
        assertEquals(1, media.files)
        original = record978(journal.finish(ScrapeRunCompletion(UUID.randomUUID(), original.plan.identity,
            saved.item.pending, ScrapeRunDisposition.SAVED, 1)))
        original = (journal.claim(original, UUID.randomUUID()) as ScrapeRunRead.Claimed).record
        val files = fixture.context.filesDir.walkTopDown().filter { it.isFile && it.path.contains("scraped") }
            .associate { it.relativeTo(fixture.context.filesDir).path to it.readBytes().toList() }
        assertTrue(ScrapeChoice(fixture.context).save(ScrapeChoice.Choice(setOf(MediaKind.BOX), false)))
        val child = checkNotNull(ScrapeRetryControl.prepare(fixture.context,
            ScrapeRetryCommand(UUID.randomUUID(), original)))
        assertEquals(original.plan.options, child.plan.options)
        assertEquals(3L, child.plan.total)
        assertEquals(ScrapeRunState.PAUSED, child.state)
        assertEquals(0L, child.counts.processed)
        val captured = LibraryShelf.open(fixture.context).bulkCapture().previews(journal.capture(child))
        assertEquals(fixture.games.map { it.gameId }.toSet() - saved.item.pending.gameId,
            captured.games.mapNotNull { it.preview?.gameId }.toSet())
        val ended = readScrape978(fixture, original.plan.identity.jobId)
        assertEquals(ScrapeRunState.CANCELLED, ended.state)
        assertEquals(original.pending, ended.pending)
        assertEquals(original.counts, ended.counts)
        assertEquals(files, fixture.context.filesDir.walkTopDown().filter { it.isFile && it.path.contains("scraped") }
            .associate { it.relativeTo(fixture.context.filesDir).path to it.readBytes().toList() })
        assertEquals(2, journal.history().size)
    }

    @Test fun repeatedCommandAndStaleRecordCannotCreateAnotherJob978() = runBlocking {
        val original = seedScrape978(fixture)
        val command = ScrapeRetryCommand(UUID.randomUUID(), original)
        val child = checkNotNull(ScrapeRetryControl.prepare(fixture.context, command))
        assertEquals(command.operationId, child.plan.identity.jobId)
        assertNull(ScrapeRetryControl.prepare(fixture.context, command))
        assertEquals(2, journal.history().size)
        val other = seedScrape978(fixture)
        assertTrue(journal.claim(other, UUID.randomUUID()) is ScrapeRunRead.Claimed)
        assertNull(ScrapeRetryControl.prepare(fixture.context, ScrapeRetryCommand(UUID.randomUUID(), other)))
        assertEquals(3, journal.history().size)
    }

    @Test fun withdrawnOriginalRefusesInsteadOfSilentlyShrinkingScope978() = runBlocking {
        val original = seedScrape978(fixture)
        fixture.unpublish(0)
        val command = ScrapeRetryCommand(UUID.randomUUID(), original)
        assertNull(ScrapeRetryControl.prepare(fixture.context, command))
        assertEquals(ScrapeRunRead.NotRecorded, journal.inspect(command.operationId))
        assertEquals(1, journal.history().size)
        assertEquals(ScrapeRunState.CANCELLED, readScrape978(fixture, original.plan.identity.jobId).state)
    }

    @Test fun retryCannotSwitchToNewAccountOnResume978() = runBlocking {
        val requests = AtomicInteger()
        BatchScrape.accountRead = { _, _ -> requests.incrementAndGet(); ScraperResult.Ok(null) }
        val login = ScraperLogin(fixture.context)
        val observed = (login.observe() as CredentialResult.Success).value
        val original = seedScrape978(fixture,
            ScrapeRunChoices.screen(ScrapeChoice.Choice(emptySet(), true), observed))
        val child = checkNotNull(ScrapeRetryControl.prepare(fixture.context,
            ScrapeRetryCommand(UUID.randomUUID(), original)))
        assertTrue(login.save(observed, "owned-fixture-account", "not-a-real-password") is CredentialResult.Success)
        val changed = (login.observe() as CredentialResult.Success).value
        assertNull(changed.problem)
        assertTrue(changed.signedIn)
        assertTrue(changed.credentialBinding != original.plan.options.credentialBinding)
        assertTrue(BatchScrape.resume(fixture.context, child.plan.identity.jobId, "Retry978", login))
        withTimeout(30_000) { BatchScrape.awaitStopped() }
        assertEquals(BatchState.CREDENTIALS_UNAVAILABLE, BatchScrape.progress.value?.state)
        assertEquals(0, requests.get())
        assertEquals(0L, readScrape978(fixture, child.plan.identity.jobId).claimed)
    }

    @Test fun activeSourceRefusesAndBusyProviderKeepsNewChildInert978() = runBlocking {
        val idle = seedScrape978(fixture)
        val running = seedScrape978(fixture)
        val entered = CountDownLatch(1)
        FreeArtBatch.artFactory = { GameArt(it) }
        FreeArtBatch.fetchGame = { _, _, _, _, requested ->
            requested(); entered.countDown(); check(release.await(30, TimeUnit.SECONDS)); FreeArtOutcome.NotFound
        }
        assertTrue(FreeArtBatch.resume(fixture.context, running.plan.identity.jobId))
        assertTrue(entered.await(12, TimeUnit.SECONDS))
        val active = readScrape978(fixture, running.plan.identity.jobId)
        assertNull(ScrapeRetryControl.prepare(fixture.context, ScrapeRetryCommand(UUID.randomUUID(), active)))
        val child = ScrapeRetryControl.prepare(fixture.context, ScrapeRetryCommand(UUID.randomUUID(), idle))
        assertNotNull(child)
        assertFalse(FreeArtBatch.resume(fixture.context, checkNotNull(child).plan.identity.jobId))
        assertEquals(ScrapeRunState.PAUSED, readScrape978(fixture, child.plan.identity.jobId).state)
        assertEquals(0L, readScrape978(fixture, child.plan.identity.jobId).claimed)
    }
}

/** Existing real list admission seeds the original; the same helper is used by the normal Retry UI case. */
internal suspend fun seedScrape978(fixture: ScraperGenreImportFixture,
    options: ScrapeRunOptions = ScrapeRunChoices.free()): ScrapeRunRecord {
    val checkpoint = checkNotNull(ScrapeCheckpoint.start(fixture.context, ListScrapeInput(fixture.games), options))
    return try { checkpoint.record } finally { checkpoint.close() }
}

internal fun record978(read: ScrapeRunRead): ScrapeRunRecord = (read as ScrapeRunRead.Recorded).record

internal suspend fun readScrape978(fixture: ScraperGenreImportFixture, id: UUID): ScrapeRunRecord =
    record978(LibraryScrapeRuns.open(fixture.context).inspect(id))
