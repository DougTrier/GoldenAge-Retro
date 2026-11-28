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
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.scrape.ListScrapeInput
import com.goldenageretro.launcher.scrape.ScrapeCheckpoint
import com.goldenageretro.launcher.scrape.ScrapeJobControl
import com.goldenageretro.launcher.scrape.ScrapeJobsEntry
import com.goldenageretro.launcher.scrape.ScrapeRunChoices
import com.goldenageretro.launcher.scrape.ScrapedMedia
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.persistence.LibraryBrowseScope
import com.goldenageretro.persistence.LibraryCaptureHistoryRead
import com.goldenageretro.persistence.LibraryCapturedSnapshot
import com.goldenageretro.persistence.LibraryCaptureRetireResult
import com.goldenageretro.persistence.LibraryGameQuery
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.LibrarySelectionContext
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.persistence.ScrapeRunRead
import com.goldenageretro.persistence.ShelfWrite
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Normal maintenance of fifty one-game scopes; no large-library scan, provider request or automatic pruning. */
@RunWith(AndroidJUnit4::class)
class ScrapeTargetHistory980UiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val fixture = ScraperGenreImportFixture(1)
    private val shelf get() = LibraryShelf.open(fixture.context)
    private val jobs get() = LibraryScrapeRuns.open(fixture.context)

    @After fun cleanup() {
        ui.activityRule.scenario.onActivity { it.setContent {} }
        ui.waitUntil(15_000) { !LibraryCaptureHistoryWork.busy }
        ui.waitForIdle(); fixture.close()
    }

    @Test fun forgottenJobsFullPoolHasReachableExplicitCleanupAndCanStartAgain980() = runBlocking {
        assertEquals(ShelfWrite.Saved, shelf.favorite(fixture.games.single(), true))
        val saved = ScrapedMedia(fixture.context).saveAcknowledged(fixture.games.single().gameId.toString(),
            fixture.answer(null), mapOf(MediaKind.BOX to byteArrayOf(9, 8, 0)), false)
        assertEquals(1, saved.files)
        val files = media()
        var context: LibrarySelectionContext? = null
        repeat(50) {
            val record = seedScrape978(fixture)
            context = jobs.capture(record).context
            val ended = record978(ScrapeJobControl.cancel(fixture.context, record))
            assertTrue(ScrapeJobControl.forget(fixture.context, ended) is ScrapeRunRead.Forgotten)
        }
        val owned = checkNotNull(context)
        assertTrue(jobs.history().isEmpty())
        val before = checkNotNull(captures(owned))
        assertEquals(50, before.size)
        val query = LibraryGameQuery.freeze(LibraryBrowseScope.LIBRARY_VISIBLE, null,
            Locale.getDefault().toLanguageTag(), LibraryGameQuery.Order.Title)
        val normal = query.context(UUID.nameUUIDFromBytes(query.specification.toByteArray(Charsets.UTF_8)))
        assertTrue((shelf.bulkCapture().history(normal) as LibraryCaptureHistoryRead.Ready).captures.isEmpty())
        val draft = shelf.selections().read(normal)
        assertNull(ScrapeCheckpoint.start(fixture.context, ListScrapeInput(fixture.games), ScrapeRunChoices.free()))
        show()
        // Parent red stops here: the pool is full, but there is no user route to its private stored lists.
        ui.onNodeWithText(TARGET_LISTS).assertExists()
        click(TARGET_LISTS)
        val group = fixture.context.getString(R.string.scrape_jobs_free, owned.id.toString().take(8))
        waitText(group); snapshot("target-lists980-groups.png"); click(group)
        waitText(fixture.context.getString(R.string.capture276_capture, before.first().operationId.toString()))
        click(fixture.context.getString(R.string.capture276_forget))
        waitText(fixture.context.getString(R.string.capture276_confirm_prompt))
        snapshot("target-lists980-history.png")
        click(fixture.context.getString(R.string.capture276_cancel_confirm))
        assertEquals(50, checkNotNull(captures(owned)).size)
        click(fixture.context.getString(R.string.capture276_forget))
        click(fixture.context.getString(R.string.capture276_confirm_forget))
        ui.waitUntil(20_000) { captures(owned)?.size == 49 }
        assertEquals(draft, shelf.selections().read(normal))
        assertEquals(1L, shelf.favorites())
        assertEquals(files, media())
        val next = ScrapeCheckpoint.start(fixture.context, ListScrapeInput(fixture.games), ScrapeRunChoices.free())
        assertNotNull(next); next?.close()
        assertEquals(50, checkNotNull(captures(owned)).size)
    }

    @Test fun retainedArtworkJobRefusesCaptureDeletionWithTruthfulMessage980() = runBlocking {
        val record = seedScrape978(fixture)
        val capture = jobs.capture(record)
        show(); ui.onNodeWithText(TARGET_LISTS).assertExists(); click(TARGET_LISTS)
        val group = fixture.context.getString(R.string.scrape_jobs_free, capture.context.id.toString().take(8))
        waitText(group); click(group)
        waitText(fixture.context.getString(R.string.capture276_capture, capture.operationId.toString()))
        click(fixture.context.getString(R.string.capture276_forget))
        click(fixture.context.getString(R.string.capture276_confirm_forget))
        val message = fixture.context.getString(R.string.capture276_referenced)
        ui.waitUntil(12_000) { LibraryCaptureHistoryWork.resultCaptureId == capture.operationId &&
            LibraryCaptureHistoryWork.result == LibraryCaptureRetireResult.Referenced }
        ui.onAllNodes(hasScrollToKeyAction()).onFirst().performScrollToNode(hasText(message))
        waitText(message)
        assertEquals("A retained job uses this selection; forget that job first.", message)
        assertEquals(listOf(capture), captures(capture.context))
        assertEquals(record.plan, readScrape978(fixture, record.plan.identity.jobId).plan)
    }

    private fun show() {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            CompositionLocalProvider(LocalContext provides fixture.context) { ScrapeJobsEntry(theme) }
        } }
        click(fixture.context.getString(R.string.scrape_jobs_title))
        ui.waitForIdle()
        waitText(fixture.context.getString(R.string.scrape_jobs_title))
    }

    private fun click(label: String) {
        val control = hasText(label) and hasClickAction()
        ui.waitForIdle()
        val lists = ui.onAllNodes(hasScrollToKeyAction())
        if (lists.fetchSemanticsNodes().size == 1) lists.onFirst().performScrollToNode(control)
        ui.waitUntil(12_000) { ui.onAllNodes(control).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(control).onFirst().performClick(); ui.waitForIdle()
    }

    private fun waitText(label: String) = ui.waitUntil(12_000) {
        ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }

    /** A stale page during the actual retirement transition is an unfinished observation, never a fake count. */
    private fun captures(context: LibrarySelectionContext): List<LibraryCapturedSnapshot>? = runBlocking {
        val first = shelf.bulkCapture().history(context) as? LibraryCaptureHistoryRead.Ready ?: return@runBlocking null
        val next = first.next
        if (next == null) first.captures else {
            val last = shelf.bulkCapture().history(context, next) as? LibraryCaptureHistoryRead.Ready
                ?: return@runBlocking null
            if (last.next == null) first.captures + last.captures else null
        }
    }

    private fun snapshot(name: String) {
        ui.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            val file = File(instrumentation.targetContext.cacheDir, name); check(!file.exists())
            FileOutputStream(file).use { stream ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)); stream.fd.sync()
            }
        } finally { bitmap.recycle() }
    }

    private fun media(): Map<String, List<Byte>> = fixture.context.filesDir.walkTopDown()
        .filter { it.isFile && it.path.contains("scraped") }
        .associate { it.relativeTo(fixture.context.filesDir).path to it.readBytes().toList() }

    private companion object { const val TARGET_LISTS = "Stored target lists" }
}
