/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.art.FreeArtBatch
import com.goldenageretro.launcher.art.FreeArtOutcome
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.scrape.ScrapeJobsEntry
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.ScrapeRunCompletion
import com.goldenageretro.persistence.ScrapeRunDisposition
import com.goldenageretro.persistence.ScrapeRunRead
import com.goldenageretro.persistence.ScrapeRunRecord
import com.goldenageretro.persistence.ScrapeRunState
import com.goldenageretro.theme.ThemeResolver
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Normal dialog confirmation and real retry worker; only provider I/O is replaced. */
@RunWith(AndroidJUnit4::class)
class ScrapeRetry978UiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val fixture = ScraperGenreImportFixture(4)
    private val oldFetch = FreeArtBatch.fetchGame
    private val oldArt = FreeArtBatch.artFactory
    private val calls = Collections.synchronizedList(mutableListOf<UUID>())
    private lateinit var savedId: UUID

    @After fun cleanup() {
        FreeArtBatch.stop(); runBlocking { withTimeout(30_000) { FreeArtBatch.awaitStopped() } }
        FreeArtBatch.fetchGame = oldFetch; FreeArtBatch.artFactory = oldArt
        ui.activityRule.scenario.onActivity { it.setContent {} }; ui.waitForIdle(); fixture.close()
    }

    @Test fun dismissDoesNothingAndConfirmationCompletesOnlyUnfinishedOriginals978() {
        FreeArtBatch.artFactory = { GameArt(it) }
        FreeArtBatch.fetchGame = { context, game, _, _, requested ->
            calls.add(game.gameId); requested()
            val written = ScrapedMedia(context).saveAcknowledged(game.gameId.toString(), fixture.answer(null),
                mapOf(MediaKind.BOX to byteArrayOf(9, 7, 8)), false)
            FreeArtOutcome.Saved(written.files, written.failures)
        }
        val original = seed()
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides fixture.context) { ScrapeJobsEntry(theme) }
        } }
        click(R.string.scrape_jobs_title); waitText(R.string.scrape_jobs_retry)
        click(R.string.scrape_jobs_retry); waitText(R.string.scrape_jobs_retry_confirm)
        ui.onNodeWithText("unconfirmed requests", substring = true).assertExists()
        click(R.string.scrape_jobs_retry_back)
        assertEquals(0, calls.size)
        assertEquals(original.state, read(original.plan.identity.jobId).state)
        click(R.string.scrape_jobs_retry); click(R.string.batch_close)
        click(R.string.scrape_jobs_title); waitText(R.string.scrape_jobs_retry)
        assertEquals(0, calls.size)
        click(R.string.scrape_jobs_retry); click(R.string.scrape_jobs_retry_confirm)
        ui.waitUntil(20_000) { calls.size == 3 && FreeArtBatch.progress.value?.running == false }
        waitText(R.string.scrape_jobs_complete)
        ui.onNodeWithText(fixture.context.getString(R.string.scrape_jobs_complete))
            .performScrollTo().assertIsDisplayed()
        val child = read(checkNotNull(FreeArtBatch.progress.value?.jobId))
        assertNotEquals(original.plan.identity.jobId, child.plan.identity.jobId)
        assertEquals(3L, child.plan.total)
        assertEquals(3L, child.counts.saved)
        assertEquals(3, calls.size)
        assertEquals(fixture.games.map { it.gameId }.toSet() - savedId, calls.toSet())
        val ended = read(original.plan.identity.jobId)
        assertEquals(ScrapeRunState.CANCELLED, ended.state)
        assertEquals(original.pending, ended.pending)
        assertEquals(original.counts, ended.counts)
    }

    private fun seed(): ScrapeRunRecord = runBlocking {
        val jobs = LibraryScrapeRuns.open(fixture.context)
        var record = seedScrape978(fixture)
        for (disposition in listOf(ScrapeRunDisposition.SAVED, ScrapeRunDisposition.FAILED)) {
            val claim = jobs.claim(record, UUID.randomUUID()) as ScrapeRunRead.Claimed
            if (disposition == ScrapeRunDisposition.SAVED) savedId = claim.item.pending.gameId
            record = record978(jobs.finish(ScrapeRunCompletion(UUID.randomUUID(), record.plan.identity,
                claim.item.pending, disposition, 1)))
        }
        (jobs.claim(record, UUID.randomUUID()) as ScrapeRunRead.Claimed).record
    }

    private fun click(id: Int) {
        val node = ui.onNodeWithText(fixture.context.getString(id))
        if (id in setOf(R.string.scrape_jobs_title, R.string.batch_close)) node.performClick()
        else node.performScrollTo().performClick()
    }

    private fun waitText(id: Int) = ui.waitUntil(12_000) {
        ui.onAllNodesWithText(fixture.context.getString(id)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun read(id: UUID): ScrapeRunRecord = runBlocking { readScrape978(fixture, id) }
}
