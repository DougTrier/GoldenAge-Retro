/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.theme.ThemeResolver
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual components/Activity lifecycle, owned file refusals and framework battery reads; no original app state. */
@RunWith(AndroidJUnit4::class)
class PanelsUi818Test {
    @get:Rule val ui818 = createAndroidComposeRule<MainActivity>()
    private val real818 = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme818 = ThemeResolver.bundled().resolve(emptyMap()).theme
    private lateinit var fixture818: UiFiles818

    private class UiFiles818(real818: Context) {
        val root818 = File(real818.filesDir, "panels-ui-proof818-" + UUID.randomUUID()).apply { check(mkdir()) }
        private val private818 = File(root818, "no_backup").apply { check(mkdir()) }
        val queries818 = AtomicInteger()
        val context818 = object : ContextWrapper(real818) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root818
            override fun getNoBackupFilesDir(): File = private818
            override fun getDatabasePath(name: String): File {
                if (name == "goldenage-retro.db") return File(root818, name)
                val path818 = File(name).canonicalFile
                require(File(name).isAbsolute && path818.toPath().startsWith(root818.canonicalFile.toPath()))
                require(path818.name == "database.db")
                return path818
            }
            override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter): Intent? {
                if (receiver == null && filter.hasAction(Intent.ACTION_BATTERY_CHANGED)) {
                    queries818.incrementAndGet()
                    return super.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                }
                return ContextCompat.registerReceiver(baseContext, receiver, filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED)
            }
        }
    }

    @Before fun require818() {
        assertEquals("com.goldenageretro.launcher.proof", real818.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("panels818-mode"))
        fixture818 = UiFiles818(real818)
    }

    @After fun release818() {
        ui818.mainClock.autoAdvance = true
        ui818.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui818.activityRule.scenario.onActivity { it.setContent { } }
    }

    private fun mount818(library818: Boolean = false) {
        ui818.activityRule.scenario.onActivity { activity818 ->
            activity818.setContent {
                CompositionLocalProvider(LocalContext provides fixture818.context818) {
                    Column(Modifier.fillMaxSize()) {
                        if (library818) LibraryPanels(theme818) { label818, click818 ->
                            Action(label818, theme818, action = click818)
                        } else PanelsPage(theme818)
                    }
                }
            }
        }
        ui818.waitForIdle()
    }

    private fun text818(id818: Int) = real818.getString(id818)
    private fun shown818(text818: String) = ui818.onAllNodesWithText(text818).fetchSemanticsNodes().isNotEmpty()
    private fun await818(text818: String) { ui818.waitUntil(15_000) { shown818(text818) } }
    private fun visible818(text818: String) {
        ui818.onNodeWithText(text818).performScrollTo().assertIsDisplayed()
    }
    private fun click818(text818: String) {
        ui818.onNode(hasText(text818) and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
    }
    private fun label818(id818: Int, on818: Boolean) =
        text818(id818) + ": " + text818(if (on818) R.string.panels_on else R.string.panels_off)
    private fun blocker818() = File(fixture818.root818, "panels-choice.new").apply { check(mkdir()) }

    @Test fun aFailedDesiredChoiceSurvivesRecreationAndExplicitRetry() {
        val store818 = PanelChoice(fixture818.context818)
        assertTrue(store818.save(emptySet())); val block818 = blocker818()
        mount818(); await818(label818(R.string.panels_clock, false))
        click818(label818(R.string.panels_clock, false)); await818(text818(R.string.panels_not_saved))
        visible818(label818(R.string.panels_clock, true)); visible818(text818(R.string.panels_not_saved))
        assertTrue(store818.read().isEmpty()); assertTrue(store818.snapshot().draft != null)
        ui818.activityRule.scenario.recreate(); mount818()
        await818(label818(R.string.panels_clock, true)); visible818(label818(R.string.panels_clock, true))
        assertTrue(store818.read().isEmpty())
        assertTrue(block818.delete()); click818(text818(R.string.manual798_retry))
        ui818.waitUntil(15_000) {
            store818.read() == setOf(LibraryPanel.ClockAndBattery) && !shown818(text818(R.string.panels_not_saved))
        }
        visible818(label818(R.string.panels_clock, true)); assertTrue(store818.snapshot().draft == null)
    }

    @Test fun bUnreadableChoicesAreNotEditableAndRetryLoadsRealChoices() {
        val saved818 = File(fixture818.root818, PanelChoice.SAVED).apply { writeText("Unknown") }
        mount818(); await818(text818(R.string.panels818_unreadable))
        visible818(text818(R.string.panels818_unreadable))
        assertFalse(shown818(label818(R.string.panels_clock, false))); assertEquals("Unknown", saved818.readText())
        // Simulate only this owned fixture's storage becoming readable; no production/private state injection.
        saved818.writeText("ClockAndBattery"); click818(text818(R.string.manual798_retry))
        await818(label818(R.string.panels_clock, true)); visible818(label818(R.string.panels_clock, true))
        for (id818 in listOf(R.string.panels_continue, R.string.panels_added, R.string.panels_achievements)) {
            click818(label818(id818, false)); await818(label818(id818, true))
        }
        val store818 = PanelChoice(fixture818.context818)
        ui818.waitUntil(15_000) { store818.read() == LibraryPanel.entries.toSet() }
        ui818.activityRule.scenario.recreate(); mount818()
        for (id818 in listOf(R.string.panels_continue, R.string.panels_added,
            R.string.panels_clock, R.string.panels_achievements)) {
            await818(label818(id818, true)); visible818(label818(id818, true))
        }
    }

    @Test fun cANewerSavedChoiceWinsAndUseSavedDisposesFailedIntent() {
        val store818 = PanelChoice(fixture818.context818)
        assertTrue(store818.save(emptySet())); val block818 = blocker818()
        mount818(); await818(label818(R.string.panels_clock, false))
        click818(label818(R.string.panels_clock, false)); await818(text818(R.string.panels_not_saved))
        assertTrue(block818.delete()); assertTrue(PanelChoice(fixture818.context818)
            .save(setOf(LibraryPanel.RecentlyAdded)))
        await818(text818(R.string.panels818_conflict)); visible818(text818(R.string.panels818_conflict))
        assertFalse(shown818(text818(R.string.manual798_retry)))
        assertFalse(shown818(text818(R.string.manual798_unretained)))
        click818(text818(R.string.manual798_use_saved)); await818(label818(R.string.panels_added, true))
        visible818(label818(R.string.panels_added, true)); visible818(label818(R.string.panels_clock, false))
        assertEquals(setOf(LibraryPanel.RecentlyAdded), store818.read()); assertTrue(store818.snapshot().draft == null)
    }

    @Test fun dClockQueriesStopWithActivityAndCompositionAndResumeOnce() {
        val store818 = PanelChoice(fixture818.context818)
        assertTrue(store818.save(emptySet())); mount818(library818 = true)
        ui818.mainClock.advanceTimeBy(62_000); assertEquals(0, fixture818.queries818.get())
        assertTrue(store818.save(setOf(LibraryPanel.ClockAndBattery)))
        ui818.waitUntil(15_000) { fixture818.queries818.get() > 0 }
        ui818.mainClock.autoAdvance = false
        val active818 = fixture818.queries818.get()
        ui818.mainClock.advanceTimeBy(31_000)
        assertEquals("active periodic query is a positive clock control", active818 + 1, fixture818.queries818.get())
        ui818.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(Lifecycle.State.CREATED, ui818.activityRule.scenario.state)
        val stopped818 = fixture818.queries818.get()
        ui818.mainClock.advanceTimeBy(62_000)
        assertEquals("no stopped Activity polling", stopped818, fixture818.queries818.get())
        ui818.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui818.mainClock.autoAdvance = true
        ui818.waitUntil(15_000) { fixture818.queries818.get() > stopped818 }
        ui818.mainClock.autoAdvance = false
        val resumed818 = fixture818.queries818.get()
        ui818.mainClock.advanceTimeBy(31_000)
        assertEquals("one resumed loop", resumed818 + 1, fixture818.queries818.get())
        ui818.activityRule.scenario.onActivity { it.setContent { } }
        val removed818 = fixture818.queries818.get()
        ui818.mainClock.advanceTimeBy(62_000)
        assertEquals("no disposed-composition polling", removed818, fixture818.queries818.get())
    }

    @Test fun eRecoveredIntentOnlyDisplaysAndRefusedDispositionIsTruthful() {
        val store818 = PanelChoice(fixture818.context818)
        assertTrue(store818.save(emptySet())); val block818 = blocker818()
        assertTrue(store818.attempt(setOf(LibraryPanel.ClockAndBattery)) { true }.retained)
        mount818(); await818(text818(R.string.manual798_recovered))
        visible818(text818(R.string.manual798_recovered)); visible818(label818(R.string.panels_clock, true))
        assertTrue(store818.read().isEmpty())
        val obstruct818 = File(fixture818.root818, "panels-choice.pending.new").apply { check(mkdir()) }
        click818(text818(R.string.manual798_use_saved)); await818(text818(R.string.manual798_clear_failed))
        visible818(text818(R.string.manual798_clear_failed))
        visible818(label818(R.string.panels_clock, true)); assertTrue(store818.snapshot().draft != null)
        assertTrue(store818.read().isEmpty()); assertTrue(obstruct818.delete())
        click818(text818(R.string.manual798_use_saved)); await818(label818(R.string.panels_clock, false))
        visible818(label818(R.string.panels_clock, false)); assertTrue(store818.snapshot().draft == null)
        assertTrue(block818.delete())
    }
}
