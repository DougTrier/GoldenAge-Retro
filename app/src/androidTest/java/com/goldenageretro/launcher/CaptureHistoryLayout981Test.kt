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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.LibraryScrapeRuns
import com.goldenageretro.persistence.LibraryCaptureHistoryRead
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual history renderer at admitted display profiles; inert layout/selection only, no retirement or requests. */
@RunWith(AndroidJUnit4::class)
class CaptureHistoryLayout981Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val fixture = ScraperGenreImportFixture(1)

    @After fun cleanup() {
        ui.activityRule.scenario.onActivity { it.setContent {} }
        ui.waitForIdle(); fixture.close()
    }

    @Test fun compactCountsStayReadable981() = checkHistory(wide = false, font = 1f, name = "compact981.png")
    @Test fun enlargedCountsStayReadable981() = checkHistory(wide = false, font = 2f, name = "enlarged981.png")
    @Test fun wideCountsStayReadable981() = checkHistory(wide = true, font = 1f, name = "wide981.png")

    private fun checkHistory(wide: Boolean, font: Float, name: String) = runBlocking {
        val configuration = ui.activity.resources.configuration
        if (wide) assertTrue("prerequisite: wide window", configuration.screenWidthDp >= 900)
        else assertTrue("prerequisite: compact360 window", configuration.screenWidthDp in 350..370 &&
            configuration.screenHeightDp in 550..650)
        val first = seedScrape978(fixture)
        val second = seedScrape978(fixture)
        val jobs = LibraryScrapeRuns.open(fixture.context)
        val captures = listOf(jobs.capture(first), jobs.capture(second))
        val shelf = LibraryShelf.open(fixture.context)
        val before = fixture.store.status().revision
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val owner = Any()
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalContext provides fixture.context,
                LocalDensity provides Density(density.density, font)) {
                CaptureHistoryScopePanel(theme, shelf, captures.first().context, owner,
                    allowed = { true }, onClose = {})
            }
        } }
        val count = fixture.context.getString(R.string.capture276_counts, "1", "1", "1")
        val inRow = hasText(count) and hasAnyAncestor(hasClickAction())
        ui.waitUntil(12_000) { ui.onAllNodes(inRow, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onAllNodes(inRow, useUnmergedTree = true)[0].performScrollTo().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val result = layouts.single()
        assertEquals("Actual dialog text scale", font, result.layoutInput.density.fontScale, 0.05f)
        snapshot(name)
        readableCount(result, ui.onAllNodes(inRow, useUnmergedTree = true)[0].fetchSemanticsNode(), count)
        val history = shelf.bulkCapture().history(captures.first().context) as LibraryCaptureHistoryRead.Ready
        assertEquals(2, history.captures.size)
        val selected = history.captures.last()
        val label = fixture.context.getString(R.string.capture276_capture, selected.operationId.toString())
        ui.onNode(hasText(label) and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
        val row = ui.onNode(hasText(label) and hasClickAction()).fetchSemanticsNode()
        assertTrue("Whole minimum target height", row.size.height / ui.density.density >= 48f)
        assertEquals(row.size.height.toFloat(), row.boundsInRoot.height, 0.5f)
        val details = hasText(label) and !hasClickAction()
        ui.onAllNodes(hasScrollToKeyAction()).onFirst().performScrollToNode(details)
        ui.onNode(details).assertIsDisplayed()
        ui.onNodeWithText(fixture.context.getString(R.string.capture276_close)).assertIsDisplayed()
        assertEquals(before, fixture.store.status().revision)
        assertEquals(first.plan, readScrape978(fixture, first.plan.identity.jobId).plan)
        assertEquals(second.plan, readScrape978(fixture, second.plan.identity.jobId).plan)
    }

    /** String-text semantics may recompute a wider paragraph; prove actual glyphs fit the drawn node instead. */
    private fun readableCount(result: TextLayoutResult, node: SemanticsNode, count: String) {
        assertTrue("Short target counts retain whole words", result.lineCount <= 2)
        assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, 0.5f)
        assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, 0.5f)
        assertEquals(count.length, result.getLineEnd(result.lineCount - 1, visibleEnd = true))
        repeat(result.lineCount) { assertFalse("No hidden count characters", result.isLineEllipsized(it)) }
        count.indices.forEach { index ->
            val glyph = result.getBoundingBox(index)
            assertTrue("Count character $index fits the actual drawn node: $glyph / ${node.size}",
                glyph.left >= -0.5f && glyph.top >= -0.5f &&
                    glyph.right <= node.size.width + 0.5f && glyph.bottom <= node.size.height + 0.5f)
        }
    }

    private fun snapshot(name: String) {
        ui.waitForIdle()
        val instrument = InstrumentationRegistry.getInstrumentation()
        val bitmap = checkNotNull(instrument.uiAutomation.takeScreenshot())
        try {
            val file = File(instrument.targetContext.cacheDir, name); check(!file.exists())
            FileOutputStream(file).use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)); it.fd.sync() }
        } finally { bitmap.recycle() }
    }
}
