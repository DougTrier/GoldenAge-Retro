/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.graphics.Bitmap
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
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.FreeArtBatch
import com.goldenageretro.launcher.art.FreeArtOutcome
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.scrape.ListScrapeInput
import com.goldenageretro.launcher.scrape.ScrapeCheckpoint
import com.goldenageretro.launcher.scrape.ScrapeJobsEntry
import com.goldenageretro.launcher.scrape.ScrapeRunChoices
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.ScrapeRunRead
import com.goldenageretro.persistence.ScrapeRunRecord
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real normal controls/workers/SQL/media, with only deterministic provider I/O replaced. */
@RunWith(AndroidJUnit4::class)
class ScrapeRecovery975UiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val fixture = ScraperGenreImportFixture()
    private val oldFetch = FreeArtBatch.fetchGame
    private val oldArt = FreeArtBatch.artFactory
    private val calls = Collections.synchronizedList(mutableListOf<UUID>())
    private val firstEntered = CountDownLatch(1)
    private val secondEntered = CountDownLatch(1)
    private val firstRelease = CountDownLatch(1)
    private val secondRelease = CountDownLatch(1)

    @Before fun bindRealMediaAndGatedProvider() {
        FreeArtBatch.artFactory = { GameArt(it) }
        FreeArtBatch.fetchGame = { context, game, _, _, requested ->
            calls.add(game.gameId); requested()
            when (calls.size) {
                1 -> { firstEntered.countDown(); check(firstRelease.await(30, TimeUnit.SECONDS)) }
                2 -> { secondEntered.countDown(); check(secondRelease.await(30, TimeUnit.SECONDS)) }
            }
            val result = ScrapedMedia(context).saveAcknowledged(game.gameId.toString(), fixture.answer(null),
                mapOf(MediaKind.BOX to byteArrayOf(1, 9, 7, 5)), false)
            FreeArtOutcome.Saved(result.files, result.failures)
        }
    }

    @After fun cleanup() {
        firstRelease.countDown(); secondRelease.countDown(); FreeArtBatch.stop()
        runBlocking { withTimeout(30_000) { FreeArtBatch.awaitStopped() } }
        FreeArtBatch.fetchGame = oldFetch; FreeArtBatch.artFactory = oldArt
        ui.activityRule.scenario.onActivity { it.setContent {} }; ui.waitForIdle(); fixture.close()
    }

    private fun seed(): UUID = runBlocking {
        val checkpoint = checkNotNull(ScrapeCheckpoint.start(fixture.context,
            ListScrapeInput(fixture.games), ScrapeRunChoices.free()))
        checkpoint.record.plan.identity.jobId.also { checkpoint.close() }
    }

    private fun show() {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides fixture.context) { ScrapeJobsEntry(theme) }
        } }
        click(R.string.scrape_jobs_title); waitText(R.string.scrape_jobs_resume)
    }

    private fun click(id: Int) {
        val node = ui.onNodeWithText(fixture.context.getString(id))
        if (id in setOf(R.string.scrape_jobs_title, R.string.batch_close)) node.performClick()
        else node.performScrollTo().performClick()
    }

    private fun waitText(id: Int) {
        ui.waitUntil(12_000) {
            ui.onAllNodesWithText(fixture.context.getString(id)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun record(id: UUID): ScrapeRunRecord = runBlocking {
        (LibraryScrapeRuns.open(fixture.context).inspect(id) as ScrapeRunRead.Recorded).record
    }

    private fun snapshot(name: String) {
        ui.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            val file = File(instrumentation.targetContext.cacheDir, name)
            check(!file.exists())
            FileOutputStream(file).use { stream ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)); stream.fd.sync()
            }
        } finally { bitmap.recycle() }
    }

    private fun assertDone(id: UUID) {
        val completed = record(id)
        assertEquals(3L, completed.counts.saved)
        assertEquals(3L, completed.counts.requests)
        assertTrue(completed.pending.isEmpty())
        assertEquals(fixture.games.map { it.gameId }.toSet(), calls.toSet())
        assertEquals(3, calls.size)
    }

    @Test fun pauseResumeCompletesOriginalsAndUpdatesWithoutManualRefresh975() {
        val id = seed(); show(); click(R.string.scrape_jobs_resume)
        ui.waitUntil(12_000) { firstEntered.count == 0L }
        click(R.string.scrape_jobs_refresh); waitText(R.string.scrape_jobs_pause)
        click(R.string.scrape_jobs_pause); waitText(R.string.scrape_jobs_working)
        firstRelease.countDown(); waitText(R.string.scrape_jobs_resume)
        assertEquals(1L, record(id).counts.saved)
        assertEquals(1, calls.size)
        snapshot("scrape975-paused.png")
        click(R.string.batch_close); click(R.string.scrape_jobs_title)
        waitText(R.string.scrape_jobs_resume)
        assertEquals(1, calls.size)
        click(R.string.scrape_jobs_resume)
        ui.waitUntil(12_000) { secondEntered.count == 0L }
        click(R.string.scrape_jobs_refresh); waitText(R.string.scrape_jobs_pause)
        secondRelease.countDown()
        ui.waitUntil(12_000) { FreeArtBatch.progress.value?.running == false }
        assertDone(id)
        // No further Refresh: the visible record must follow the actual completed worker.
        waitText(R.string.scrape_jobs_complete)
        ui.onNodeWithText(fixture.context.getString(R.string.batch_close)).assertIsDisplayed()
        snapshot("scrape975-complete.png")
    }

    @Test fun livePendingAttemptIsRunningRatherThanRestoredUncertainty975() {
        seed(); show(); click(R.string.scrape_jobs_resume)
        ui.waitUntil(12_000) { firstEntered.count == 0L }
        click(R.string.scrape_jobs_refresh); waitText(R.string.scrape_jobs_pause)
        snapshot("scrape975-live.png")
        ui.onNodeWithText(fixture.context.getString(R.string.scrape_jobs_running)).assertIsDisplayed()
        assertFalse(record(checkNotNull(FreeArtBatch.progress.value?.jobId)).pending.isEmpty())
    }
}
