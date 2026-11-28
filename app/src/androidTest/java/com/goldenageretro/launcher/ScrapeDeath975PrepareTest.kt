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
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.ScrapeRunRead
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Expected host cut leaves this method incomplete; it is never reported as a passing JUnit method. */
@RunWith(AndroidJUnit4::class)
class ScrapeDeath975PrepareTest {
    @Test fun prepareOneSavedAndOneUncertainForActualProcessCut975() = runBlocking<Unit> {
        ScrapeDeath975State.requireOperator()
        val fixture = ScraperGenreImportFixture()
        val second = CountDownLatch(1)
        val hold = CountDownLatch(1)
        val calls = AtomicInteger()
        FreeArtBatch.artFactory = { GameArt(it) }
        FreeArtBatch.fetchGame = { context, game, _, _, requested ->
            val ordinal = calls.incrementAndGet(); requested()
            if (ordinal == 2) { second.countDown(); check(hold.await(90, TimeUnit.SECONDS)) }
            val result = ScrapedMedia(context).saveAcknowledged(game.gameId.toString(), fixture.answer(null),
                mapOf(MediaKind.BOX to byteArrayOf(9, 7, 5)), false)
            FreeArtOutcome.Saved(result.files, result.failures)
        }
        assertTrue(FreeArtBatch.start(fixture.context, fixture.games))
        assertTrue(withContext(Dispatchers.IO) { second.await(20, TimeUnit.SECONDS) })
        val journal = LibraryScrapeRuns.open(fixture.context)
        val id = checkNotNull(FreeArtBatch.progress.value?.jobId)
        val record = (journal.inspect(id) as ScrapeRunRead.Recorded).record
        assertEquals(1L, record.counts.saved)
        assertEquals(1L, record.counts.requests)
        assertEquals(1, record.pending.size)
        assertEquals(2, calls.get())
        ScrapeDeath975State.publish(fixture, record)
        // The host confirms this exact PID/APK and cuts it while the provider seam is still entered.
        check(withContext(Dispatchers.IO) { hold.await(90, TimeUnit.SECONDS) }) {
            "Required host process cut did not occur"
        }
        error("A controlled process cut must not return a successful Prepare test")
    }
}
