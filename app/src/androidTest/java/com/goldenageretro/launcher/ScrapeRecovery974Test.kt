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
import com.goldenageretro.launcher.scrape.ListScrapeInput
import com.goldenageretro.launcher.scrape.ScrapeCheckpoint
import com.goldenageretro.launcher.scrape.ScrapeJobControl
import com.goldenageretro.launcher.scrape.ScrapeRunChoices
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ScrapeRunPlan
import com.goldenageretro.persistence.ScrapeRunRead
import com.goldenageretro.persistence.ScrapeRunRecord
import com.goldenageretro.persistence.ScrapeRunState
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** New history/control/retirement obligations only; retained973 worker outcomes are not replayed. */
@RunWith(AndroidJUnit4::class)
class ScrapeRecovery974Test {
    private val fixture = ScraperGenreImportFixture()
    private val oldFetch = FreeArtBatch.fetchGame
    private val oldArt = FreeArtBatch.artFactory
    private val free = ScrapeRunChoices.free()
    private val journal get() = LibraryScrapeRuns.open(fixture.context)
    private val release = CountDownLatch(1)

    @After fun cleanup() = runBlocking {
        release.countDown(); FreeArtBatch.stop()
        withTimeout(30_000) { FreeArtBatch.awaitStopped() }
        FreeArtBatch.fetchGame = oldFetch; FreeArtBatch.artFactory = oldArt
        fixture.close()
    }

    private suspend fun start(): ScrapeRunRecord {
        val checkpoint = checkNotNull(ScrapeCheckpoint.start(fixture.context, ListScrapeInput(fixture.games), free))
        return checkpoint.record.also { checkpoint.close() }
    }

    private suspend fun cancelled(record: ScrapeRunRecord): ScrapeRunRecord =
        (ScrapeJobControl.cancel(fixture.context, record) as ScrapeRunRead.Recorded).record

    @Test fun inertHistoryCannotDispatchAndPendingRequiresExplicitCancel974() = runBlocking {
        FreeArtBatch.fetchGame = { _, _, _, _, _ -> error("Inspection must never dispatch") }
        val record = start()
        val claimed = journal.claim(record, UUID.randomUUID()) as ScrapeRunRead.Claimed
        assertEquals(1, journal.history().size)
        assertEquals(ScrapeRunState.INTERRUPTED, journal.history().single().state)
        assertEquals(0L, journal.history().single().counts.processed)
        assertEquals(1, journal.history().single().pending.size)
        assertTrue(journal.forget(UUID.randomUUID(), claimed.record) == ScrapeRunRead.Changed)
        val stopped = cancelled(claimed.record)
        assertEquals(ScrapeRunState.CANCELLED, stopped.state)
        assertEquals(1, stopped.pending.size)
        val forgotten = ScrapeJobControl.forget(fixture.context, stopped)
        assertTrue(forgotten is ScrapeRunRead.Forgotten)
        assertTrue(journal.history().isEmpty())
    }

    @Test fun forgetReplaysReadOnlyPreservesArtAndCannotResurrectStart974() = runBlocking {
        val record = start()
        val game = fixture.games.first()
        val kept = ScrapedMedia(fixture.context).saveAcknowledged(game.gameId.toString(), fixture.answer(null),
            mapOf(MediaKind.BOX to byteArrayOf(1, 4, 9)), false)
        assertEquals(1, kept.files)
        val media = fixture.context.filesDir.walkTopDown().filter { it.isFile && it.path.contains("scraped") }
            .associate { it.relativeTo(fixture.context.filesDir).path to it.readBytes().toList() }
        assertTrue(media.isNotEmpty())
        val stopped = cancelled(record)
        val operation = UUID.randomUUID()
        assertTrue(journal.forget(operation, stopped) is ScrapeRunRead.Forgotten)
        assertTrue(journal.resolveForget(operation, stopped) is ScrapeRunRead.Forgotten)
        assertTrue(journal.forget(operation, stopped) is ScrapeRunRead.Forgotten)
        assertTrue(journal.start(record.plan) is ScrapeRunRead.Unknown)
        assertEquals(ScrapeRunRead.NotRecorded, journal.inspect(record.plan.identity.jobId))
        val after = fixture.context.filesDir.walkTopDown().filter { it.isFile && it.path.contains("scraped") }
            .associate { it.relativeTo(fixture.context.filesDir).path to it.readBytes().toList() }
        assertEquals(media, after)
        val captures = LibraryShelf.open(fixture.context).bulkCapture()
        val originals = captures.previews(journal.capture(stopped)).games.mapNotNull { it.preview?.gameId }
        assertEquals(fixture.games.map { it.gameId }.toSet(), originals.toSet())
    }

    @Test fun staleNonterminalAndReusedNonceCannotDelete974() = runBlocking {
        val first = start()
        assertEquals(ScrapeRunRead.Changed, journal.forget(UUID.randomUUID(), first))
        val stopped = cancelled(first)
        assertEquals(ScrapeRunRead.Changed, journal.forget(UUID.randomUUID(), first))
        assertEquals(ScrapeRunRead.OperationIdReused, journal.forget(first.plan.identity.jobId, stopped))
        val nonce = UUID.randomUUID()
        assertTrue(journal.forget(nonce, stopped) is ScrapeRunRead.Forgotten)
        val other = cancelled(start())
        assertEquals(ScrapeRunRead.OperationIdReused, journal.forget(nonce, other))
        assertTrue(journal.inspect(other.plan.identity.jobId) is ScrapeRunRead.Recorded)
    }

    @Test fun explicitForgetReclaimsOnlyOneOfFiftySlots974() = runBlocking {
        val first = start()
        fun plan(): ScrapeRunPlan = first.plan.copy(identity = first.plan.identity.copy(jobId = UUID.randomUUID()))
        repeat(49) { assertTrue(journal.start(plan()) is ScrapeRunRead.Recorded) }
        assertEquals(50, journal.history().size)
        assertEquals(ScrapeRunRead.Capacity, journal.start(plan()))
        assertTrue(ScrapeJobControl.forget(fixture.context, cancelled(first)) is ScrapeRunRead.Forgotten)
        assertEquals(49, journal.history().size)
        assertTrue(journal.start(plan()) is ScrapeRunRead.Recorded)
        assertEquals(50, journal.history().size)
    }

    @Test fun activeCancelWaitsForKnownOutcomeAndPreventsNextClaim974() = runBlocking {
        val entered = CountDownLatch(1)
        val calls = AtomicInteger()
        FreeArtBatch.artFactory = { GameArt(it) }
        FreeArtBatch.fetchGame = { _, _, _, _, requested ->
            calls.incrementAndGet(); requested(); entered.countDown()
            check(release.await(15, TimeUnit.SECONDS))
            FreeArtOutcome.NotFound
        }
        assertTrue(FreeArtBatch.start(fixture.context, fixture.games))
        assertTrue(withContext(Dispatchers.IO) { entered.await(15, TimeUnit.SECONDS) })
        val id = checkNotNull(FreeArtBatch.progress.value?.jobId)
        val original = (journal.inspect(id) as ScrapeRunRead.Recorded).record
        val cancel = async { ScrapeJobControl.cancel(fixture.context, original) }
        yield()
        assertFalse("Cancel must not claim acknowledgment before in-flight work settles", cancel.isCompleted)
        release.countDown()
        val result = withTimeout(30_000) { cancel.await() } as ScrapeRunRead.Recorded
        assertEquals(ScrapeRunState.CANCELLED, result.record.state)
        assertEquals(1L, result.record.counts.notFound)
        assertEquals(1L, result.record.counts.requests)
        assertTrue(result.record.pending.isEmpty())
        assertFalse(ScrapeJobControl.active(id))
        assertEquals(1, calls.get())
    }
}
