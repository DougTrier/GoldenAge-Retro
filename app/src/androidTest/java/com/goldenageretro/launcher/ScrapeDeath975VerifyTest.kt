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
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.art.FreeArtBatch
import com.goldenageretro.launcher.scrape.ScrapeJobControl
import com.goldenageretro.launcher.scrape.ScrapeJobsEntry
import com.goldenageretro.launcher.scrape.ScrapeRunChoices
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.ScrapeRunRead
import com.goldenageretro.persistence.ScrapeRunState
import com.goldenageretro.theme.ThemeResolver
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Fresh process after the host cut; original identity/files retained and uncertainty never becomes permission. */
@RunWith(AndroidJUnit4::class)
class ScrapeDeath975VerifyTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun freshProcessInspectsOriginalProgressWithoutExecutingPending975() {
        ScrapeDeath975State.requireOperator()
        val marker = ScrapeDeath975State.read()
        assertNotEquals(marker.getInt("pid"), android.os.Process.myPid())
        assertNull(FreeArtBatch.progress.value)
        val fixture = ScrapeDeath975State.reopen(marker)
        val oldFetch = FreeArtBatch.fetchGame
        val calls = AtomicInteger()
        FreeArtBatch.fetchGame = { _, _, _, _, _ -> calls.incrementAndGet(); error("Restoration grants no requests") }
        try {
            verifyStored(fixture, marker)
            val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
            ui.activityRule.scenario.onActivity { activity -> activity.setContent {
                CompositionLocalProvider(LocalContext provides fixture.context) { ScrapeJobsEntry(theme) }
            } }
            ui.onNodeWithText(fixture.context.getString(R.string.scrape_jobs_title)).performClick()
            ui.waitUntil(12_000) {
                ui.onAllNodesWithText(fixture.context.getString(R.string.scrape_job_unconfirmed))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            ui.onAllNodesWithText(fixture.context.getString(R.string.scrape_jobs_resume)).assertCountEquals(0)
            ui.waitForIdle(); assertEquals(0, calls.get())
            screenshot()
            ScrapeDeath975State.write(ScrapeDeath975State.VERIFIED, JSONObject()
                .put("origin_pid", marker.getInt("pid")).put("verification_pid", android.os.Process.myPid())
                .put("requests_after_restore", calls.get()).put("known_saved", 1).put("pending", 1)
                .put("files_and_identity_exact", true))
        } finally {
            FreeArtBatch.fetchGame = oldFetch
            ui.activityRule.scenario.onActivity { it.setContent {} }; ui.waitForIdle(); fixture.close()
        }
    }

    private fun verifyStored(fixture: ScraperGenreImportFixture, marker: JSONObject) = runBlocking {
        val id = UUID.fromString(marker.getString("job"))
        val journal = LibraryScrapeRuns.open(fixture.context)
        val record = (journal.inspect(id) as ScrapeRunRead.Recorded).record
        assertEquals(ScrapeRunState.INTERRUPTED, record.state)
        assertEquals(1L, record.counts.saved); assertEquals(1L, record.counts.requests)
        assertEquals(1, record.pending.size)
        assertEquals(marker.getJSONArray("pending").getString(0), record.pending.single().gameId.toString())
        assertEquals(ScrapeRunChoices.free(), record.plan.options)
        assertFalse(ScrapeJobControl.active(id))
        val expected = marker.getJSONObject("hashes")
        val actual = ScrapeDeath975State.hashes(fixture)
        assertEquals(expected.keys().asSequence().toSet(), actual.keys)
        actual.forEach { (name, hash) -> assertEquals(expected.getString(name), hash) }
        val capture = journal.capture(record)
        val originals = com.goldenageretro.persistence.LibraryShelf.open(fixture.context).bulkCapture()
            .previews(capture).games.map { it.target.gameId }.toSet()
        assertEquals(fixture.games.map { it.gameId }.toSet(), originals)
    }

    private fun screenshot() {
        val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            FileOutputStream(ScrapeDeath975State.file("scrape975-restored.png")).use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)); it.fd.sync()
            }
        } finally { bitmap.recycle() }
    }
}
