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
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.scrape.ListScrapeInput
import com.goldenageretro.launcher.scrape.ScrapeCheckpoint
import com.goldenageretro.launcher.scrape.ScrapeJobsEntry
import com.goldenageretro.launcher.scrape.ScrapeRunChoices
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.ScrapeRunRead
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** New rendering obligation only; the actual process-cut boundary already has its own retained proof. */
@RunWith(AndroidJUnit4::class)
class ScrapePending975UiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun inactivePendingSummaryShowsItsWarningOnlyOnce975() {
        val fixture = ScraperGenreImportFixture()
        try {
            runBlocking {
                val checkpoint = checkNotNull(ScrapeCheckpoint.start(fixture.context,
                    ListScrapeInput(fixture.games), ScrapeRunChoices.free()))
                assertTrue(LibraryScrapeRuns.open(fixture.context).claim(checkpoint.record, UUID.randomUUID())
                    is ScrapeRunRead.Claimed)
                checkpoint.close()
            }
            val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
            ui.activityRule.scenario.onActivity { activity -> activity.setContent {
                CompositionLocalProvider(LocalContext provides fixture.context) { ScrapeJobsEntry(theme) }
            } }
            ui.onNodeWithText(fixture.context.getString(R.string.scrape_jobs_title)).performClick()
            val warning = fixture.context.getString(R.string.scrape_job_unconfirmed)
            ui.waitUntil(12_000) { ui.onAllNodesWithText(warning).fetchSemanticsNodes().isNotEmpty() }
            ui.onAllNodesWithText(warning).assertCountEquals(1)
            ui.onNodeWithText(fixture.context.getString(R.string.batch_close)).assertIsDisplayed()
            screenshot()
        } finally {
            ui.activityRule.scenario.onActivity { it.setContent {} }; ui.waitForIdle(); fixture.close()
        }
    }

    private fun screenshot() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            val target = File(instrumentation.targetContext.cacheDir, "scrape975-pending-summary.png")
            check(!target.exists())
            FileOutputStream(target).use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)); it.fd.sync()
            }
        } finally { bitmap.recycle() }
    }
}
