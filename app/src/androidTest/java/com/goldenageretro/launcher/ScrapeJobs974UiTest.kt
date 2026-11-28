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
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.scrape.ListScrapeInput
import com.goldenageretro.launcher.scrape.ScrapeCheckpoint
import com.goldenageretro.launcher.scrape.ScrapeJobsEntry
import com.goldenageretro.launcher.scrape.ScrapeRunChoices
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.ScrapeRunRead
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real themed controller surface over private journal; never a provider request or real user data. */
@RunWith(AndroidJUnit4::class)
class ScrapeJobs974UiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun pendingJobCanBeInspectedCancelledForgottenAndClosed974() {
        val fixture = ScraperGenreImportFixture()
        try {
            runBlocking {
                val checkpoint = checkNotNull(ScrapeCheckpoint.start(fixture.context,
                    ListScrapeInput(fixture.games), ScrapeRunChoices.free()))
                val journal = LibraryScrapeRuns.open(fixture.context)
                assertTrue(journal.claim(checkpoint.record, UUID.randomUUID()) is ScrapeRunRead.Claimed)
                checkpoint.close()
            }
            val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
            ui.activityRule.scenario.onActivity { activity -> activity.setContent {
                CompositionLocalProvider(LocalContext provides fixture.context) { ScrapeJobsEntry(theme) }
            } }
            fun text(id: Int) = fixture.context.getString(id)
            ui.onNodeWithText(text(R.string.scrape_jobs_title)).performClick()
            ui.waitUntil(15_000) {
                ui.onAllNodesWithText(text(R.string.scrape_job_unconfirmed)).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onAllNodesWithText(text(R.string.scrape_jobs_resume)).assertCountEquals(0)
            ui.onAllNodesWithText(text(R.string.scrape_jobs_forget)).assertCountEquals(0)
            ui.onNodeWithText(text(R.string.scrape_jobs_cancel)).performScrollTo().performClick()
            ui.waitUntil(15_000) {
                ui.onAllNodesWithText(text(R.string.scrape_jobs_cancelled)).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText(text(R.string.scrape_jobs_forget)).performScrollTo().performClick()
            ui.onNodeWithText(text(R.string.scrape_jobs_forget_note)).assertExists()
            ui.onNodeWithText(text(R.string.scrape_jobs_forget_confirm)).performScrollTo().performClick()
            ui.waitUntil(15_000) {
                ui.onAllNodesWithText(text(R.string.scrape_jobs_empty)).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText(text(R.string.batch_close)).assertIsDisplayed().performClick()
            ui.onNodeWithText(text(R.string.scrape_jobs_title)).assertIsDisplayed()
            runBlocking { assertTrue(LibraryScrapeRuns.open(fixture.context).history().isEmpty()) }
        } finally {
            ui.activityRule.scenario.onActivity { it.setContent {} }; ui.waitForIdle(); fixture.close()
        }
    }
}
