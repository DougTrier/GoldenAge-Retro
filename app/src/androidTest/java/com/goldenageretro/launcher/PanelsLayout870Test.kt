/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real editor, unique proof-private files and fixed viewport; no original settings or library polling. */
@RunWith(AndroidJUnit4::class)
class PanelsLayout870Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val real = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private lateinit var root: File
    private lateinit var context: Context
    private lateinit var store: PanelChoice
    private var fontScale by mutableStateOf(1f)

    @Before fun prepare() {
        assertEquals("com.goldenageretro.launcher.proof", real.packageName)
        root = File(real.filesDir, "panels-layout870-" + UUID.randomUUID()).apply { check(mkdir()) }
        val privateFiles = File(root, "no_backup").apply { check(mkdir()) }
        context = object : ContextWrapper(real) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
            override fun getNoBackupFilesDir(): File = privateFiles
        }
        store = PanelChoice(context)
        assertTrue(store.save(emptySet()))
    }

    @After fun detach() {
        ui.activityRule.scenario.onActivity { it.setContent { } }
    }

    @Test fun allFourNormalChoicesAreWholeWithoutPageScrolling() {
        mount()
        labels(false).forEach { wholeAction(it) }
        val title = ui.onNodeWithText(real.getString(R.string.panels_title)).fetchSemanticsNode().boundsInRoot
        val subtitle = ui.onNodeWithText(real.getString(R.string.panels_subtitle)).fetchSemanticsNode().boundsInRoot
        assertEquals("Heading and explanation share the row center", title.center.y, subtitle.center.y, 0.5f)
        assertEquals(emptySet<LibraryPanel>(), store.read())
    }

    @Test fun failedWriteKeepsAllChoicesErrorAndRetryVisibleWithoutPageScrolling() {
        check(File(root, "panels-choice.new").mkdir())
        mount()
        val clock = ui.onNodeWithText(label(R.string.panels_clock, false))
        // Setup may scroll the old renderer; the post-failure visibility assertions never scroll.
        if (!clock.isDisplayed()) clock.performScrollTo()
        clock.assertIsDisplayed().performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText(real.getString(R.string.panels_not_saved))
            .fetchSemanticsNodes().isNotEmpty() }
        labels(true).forEach { wholeAction(it) }
        wholeText(real.getString(R.string.panels_not_saved))
        wholeAction(real.getString(R.string.manual798_retry))
        wholeAction(real.getString(R.string.manual798_use_saved))
        assertEquals(emptySet<LibraryPanel>(), store.read())
    }

    @Test fun recoveryConfirmationIsWholeAndSurvivesLargerTextBeforeKeep() {
        val saved = File(root, PanelChoice.SAVED).apply { writeText("Unknown") }
        mount(expected = real.getString(R.string.panels818_unreadable))
        wholeAction(real.getString(R.string.panels819_reset))
        ui.onNodeWithText(real.getString(R.string.panels819_reset)).performClick()
        wholeText(real.getString(R.string.panels819_confirm))
        wholeAction(real.getString(R.string.panels819_start))
        wholeAction(real.getString(R.string.panels819_keep))
        ui.runOnIdle { fontScale = 1.5f }
        val keep = ui.onNodeWithText(real.getString(R.string.panels819_keep))
        keep.performScrollTo()
        keep.assertIsDisplayed().performClick()
        ui.onNodeWithText(real.getString(R.string.panels819_confirm)).assertDoesNotExist()
        assertEquals("Unknown", saved.readText())
    }

    @Test fun largerTextKeepsEveryNormalChoiceReachableAndWhole() {
        fontScale = 1.5f
        mount()
        labels(false).forEach { label ->
            val node = ui.onNodeWithText(label)
            node.performScrollTo()
            node.assertIsDisplayed()
            val natural = node.getUnclippedBoundsInRoot()
            val height = node.fetchSemanticsNode().boundsInRoot.height
            assertTrue("At least the themed action height", height >= theme.metric(MetricRole.ACTION))
            assertEquals("Whole enlarged action", natural.bottom.value - natural.top.value, height, 0.5f)
        }
        assertEquals(emptySet<LibraryPanel>(), store.read())
    }

    private fun label(id: Int, on: Boolean) = real.getString(id) + ": " +
        real.getString(if (on) R.string.panels_on else R.string.panels_off)

    private fun labels(clockOn: Boolean) = listOf(label(R.string.panels_continue, false),
        label(R.string.panels_added, false), label(R.string.panels_clock, clockOn),
        label(R.string.panels_achievements, false))

    private fun wholeAction(value: String) {
        val node = ui.onNodeWithText(value).assertIsDisplayed()
        assertEquals("Whole action target: $value", theme.metric(MetricRole.ACTION),
            node.fetchSemanticsNode().boundsInRoot.height, 0.5f)
    }

    private fun wholeText(value: String) {
        val node = ui.onNodeWithText(value).assertIsDisplayed()
        val natural = node.getUnclippedBoundsInRoot()
        assertEquals("Whole status text", natural.bottom.value - natural.top.value,
            node.fetchSemanticsNode().boundsInRoot.height, 0.5f)
    }

    private fun mount(expected: String = label(R.string.panels_clock, false)) {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                CompositionLocalProvider(LocalContext provides context, LocalDensity provides Density(1f, fontScale)) {
                    Box(Modifier.requiredSize(784.dp, 288.dp)) { PanelsPage(theme) }
                }
            }
        }
        ui.waitUntil(10_000) { ui.onAllNodesWithText(expected)
            .fetchSemanticsNodes().isNotEmpty() }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
    }
}
