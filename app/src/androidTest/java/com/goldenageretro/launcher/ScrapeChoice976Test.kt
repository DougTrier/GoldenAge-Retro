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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.scrape.batchChoiceNames
import com.goldenageretro.launcher.scrape.BatchProgress
import com.goldenageretro.launcher.scrape.BatchScrape
import com.goldenageretro.launcher.scrape.BatchState
import com.goldenageretro.launcher.scrape.OneGameScrape
import com.goldenageretro.launcher.scrape.ScrapeChoice
import com.goldenageretro.launcher.scrape.ScrapeLookup
import com.goldenageretro.launcher.scrape.ScrapeRunChoices
import com.goldenageretro.launcher.scrape.ScraperLogin
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.ScrapeRunRead
import com.goldenageretro.theme.ThemeResolver
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exact stored options remain the progress description even after global defaults change. */
@RunWith(AndroidJUnit4::class)
class ScrapeChoice976Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val fixture = ScraperGenreImportFixture()
    private val oldFactory = BatchScrape.scraperFactory
    private val oldAccount = BatchScrape.accountRead
    private val oldArt = BatchScrape.artFactory

    @After fun cleanup() {
        BatchScrape.stop(); runBlocking { withTimeout(30_000) { BatchScrape.awaitStopped() } }
        BatchScrape.accountRead = oldAccount
        BatchScrape.scraperFactory = oldFactory; BatchScrape.artFactory = oldArt; BatchScrape.dismiss()
        ui.activityRule.scenario.onActivity { it.setContent {} }; ui.waitForIdle(); fixture.close()
    }

    private fun show(progress: BatchProgress, expected: Int) {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides fixture.context) { Copy(batchChoiceNames(progress), theme) }
        } }
        ui.onNodeWithText(fixture.context.getString(expected)).assertExists()
    }

    @Test fun resumedDetailsJobNeverDisplaysNewBoxDefaults976() = runBlocking {
        BatchScrape.artFactory = { GameArt(it) }
        BatchScrape.accountRead = { _, _ -> com.goldenageretro.launcher.scrape.ScraperResult.Ok(null) }
        BatchScrape.scraperFactory = { context, login, observed, requested ->
            OneGameScrape(context, login, fixture.importer(), lookupStage = { _, _ ->
                BatchScrape.stop(); ScrapeLookup.Found(fixture.answer(null))
            }, expected = observed, requestStarted = requested)
        }
        val login = ScraperLogin(fixture.context)
        assertTrue(BatchScrape.start(fixture.context, "Frozen choices976", fixture.games,
            ScrapeChoice.Choice(emptySet(), true), login))
        withTimeout(30_000) { BatchScrape.awaitStopped() }
        val paused = checkNotNull(BatchScrape.progress.value)
        assertEquals(1, paused.saved)
        val id = checkNotNull(paused.jobId)
        val plan = (LibraryScrapeRuns.open(fixture.context).inspect(id) as ScrapeRunRead.Recorded).record.plan
        assertTrue(ScrapeChoice(fixture.context).save(ScrapeChoice.Choice(setOf(MediaKind.BOX), false)))
        assertTrue(BatchScrape.resume(fixture.context, id, "Frozen choices976", login))
        withTimeout(30_000) { BatchScrape.awaitStopped() }
        val resumed = checkNotNull(BatchScrape.progress.value)
        assertEquals(2, resumed.saved)
        assertEquals(plan.options, resumed.choices)
        assertNotNull(resumed.choices)
        show(resumed, R.string.scrape_details_short)
    }

    @Test fun missingOrForeignOptionsNeverBorrowLatestDefaults976() {
        assertTrue(ScrapeChoice(fixture.context).save(ScrapeChoice.Choice(setOf(MediaKind.BOX), false)))
        val cases = listOf(
            BatchProgress("Reading976", 3) to R.string.batch_choices_loading,
            BatchProgress("Missing976", 3, state = BatchState.INPUT_UNAVAILABLE) to R.string.batch_choices_unavailable,
            BatchProgress("Foreign976", 3, choices = ScrapeRunChoices.free()) to R.string.batch_choices_unavailable)
        cases.forEach { (progress, expected) -> show(progress, expected) }
    }
}
