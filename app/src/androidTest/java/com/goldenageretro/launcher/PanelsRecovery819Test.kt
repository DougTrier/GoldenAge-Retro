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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual components/Activity lifecycle, owned file refusals and framework battery reads; no original app state. */
@RunWith(AndroidJUnit4::class)
class PanelsRecovery819Test {
    @get:Rule val ui819 = createAndroidComposeRule<MainActivity>()
    private val real819 = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme819 = ThemeResolver.bundled().resolve(emptyMap()).theme
    private lateinit var fixture819: RecoveryUiFiles819

    private class RecoveryUiFiles819(real819: Context) {
        val root819 = File(real819.filesDir, "panels-ui-proof819-" + UUID.randomUUID()).apply { check(mkdir()) }
        private val private819 = File(root819, "no_backup").apply { check(mkdir()) }
        val queries819 = AtomicInteger()
        val context819 = object : ContextWrapper(real819) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root819
            override fun getNoBackupFilesDir(): File = private819
            override fun getDatabasePath(name: String): File {
                if (name == "goldenage-retro.db") return File(root819, name)
                val path819 = File(name).canonicalFile
                require(File(name).isAbsolute && path819.toPath().startsWith(root819.canonicalFile.toPath()))
                require(path819.name == "database.db")
                return path819
            }
            override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter): Intent? {
                if (receiver == null && filter.hasAction(Intent.ACTION_BATTERY_CHANGED)) {
                    queries819.incrementAndGet()
                    return super.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                }
                return ContextCompat.registerReceiver(baseContext, receiver, filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED)
            }
        }
    }

    @Before fun require819() {
        assertEquals("com.goldenageretro.launcher.proof", real819.packageName)
        assertEquals("operator", InstrumentationRegistry.getArguments().getString("panels819-mode"))
        fixture819 = RecoveryUiFiles819(real819)
    }

    @After fun release819() {
        ui819.mainClock.autoAdvance = true
        ui819.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui819.activityRule.scenario.onActivity { it.setContent { } }
    }

    private fun mount819(library819: Boolean = false) {
        ui819.activityRule.scenario.onActivity { activity819 ->
            activity819.setContent {
                CompositionLocalProvider(LocalContext provides fixture819.context819) {
                    Column(Modifier.fillMaxSize()) {
                        if (library819) LibraryPanels(theme819) { label819, click819 ->
                            Action(label819, theme819, action = click819)
                        } else PanelsPage(theme819)
                    }
                }
            }
        }
        ui819.waitForIdle()
    }

    private fun text819(id819: Int) = real819.getString(id819)
    private fun shown819(text819: String) = ui819.onAllNodesWithText(text819).fetchSemanticsNodes().isNotEmpty()
    private fun await819(text819: String) { ui819.waitUntil(15_000) { shown819(text819) } }
    private fun visible819(text819: String) {
        ui819.onNodeWithText(text819).performScrollTo().assertIsDisplayed()
    }
    private fun click819(text819: String) {
        ui819.onNode(hasText(text819) and hasClickAction()).performScrollTo().assertIsDisplayed().performClick()
    }
    private fun label819(id819: Int, on819: Boolean) =
        text819(id819) + ": " + text819(if (on819) R.string.panels_on else R.string.panels_off)
    private fun blocker819() = File(fixture819.root819, "panels-choice.new").apply { check(mkdir()) }

    @Test fun aUnreadableSavedOffersExplicitRecovery() {
        val saved819 = File(fixture819.root819, PanelChoice.SAVED).apply { writeText("Unknown") }
        mount819(); await819(text819(R.string.panels818_unreadable))
        visible819("Start panel choices again")
        click819("Start panel choices again")
        visible819(text819(R.string.panels819_keep)); assertEquals("Unknown", saved819.readText())
        click819(text819(R.string.panels819_keep)); assertEquals("Unknown", saved819.readText())
        visible819("Start panel choices again")
    }

    @Test fun bLateReadFailureKeepsTheDesiredChoiceVisible() {
        val store819 = PanelChoice(fixture819.context819)
        assertTrue(store819.save(emptySet()))
        mount819(); await819(label819(R.string.panels_clock, false))
        File(fixture819.root819, PanelChoice.SAVED).writeText("Unknown")
        click819(label819(R.string.panels_clock, false)); await819(text819(R.string.panels818_unreadable))
        visible819(label819(R.string.panels_clock, true))
    }

    @Test fun cRecoveredIntentIsReviewableWhenSavedIsUnreadable() {
        val store819 = PanelChoice(fixture819.context819)
        assertTrue(store819.save(emptySet())); val block819 = blocker819()
        assertTrue(store819.attempt(setOf(LibraryPanel.ClockAndBattery)) { true }.retained)
        assertTrue(block819.delete()); File(fixture819.root819, PanelChoice.SAVED).writeText("Unknown")
        mount819(); await819(text819(R.string.manual798_recovered))
        visible819(label819(R.string.panels_clock, true))
    }
    @Test fun dConfirmedRecoveryPreservesTheOldFilesAndAllowsNewEdits() {
        val saved819 = File(fixture819.root819, PanelChoice.SAVED).apply { writeText("Unknown") }
        val unrelated819 = File(fixture819.root819, "unrelated").apply { writeText("kept") }
        mount819(); await819(text819(R.string.panels818_unreadable))
        click819("Start panel choices again"); click819("Start again")
        await819(text819(R.string.panels819_ready)); visible819(label819(R.string.panels_clock, false))
        val archive819 = fixture819.root819.listFiles()!!.single { it.name.startsWith("panels-preserved-") }
        assertEquals("Unknown", File(archive819, saved819.name).readText())
        assertEquals("kept", unrelated819.readText())
        click819(label819(R.string.panels_clock, false))
        val store819 = PanelChoice(fixture819.context819)
        ui819.waitUntil(15_000) { store819.read() == setOf(LibraryPanel.ClockAndBattery) }
        ui819.activityRule.scenario.recreate(); mount819()
        await819(label819(R.string.panels_clock, true)); visible819(label819(R.string.panels_clock, true))
    }

    @Test fun eRefusedRecoveryIsVisibleAndPreservesBothEntries() {
        File(fixture819.root819, PanelChoice.SAVED).writeText("Unknown")
        val marker819 = File(fixture819.root819, "panels-choice.recovery").apply { check(mkdir()) }
        File(marker819, PanelChoice.SAVED).writeText("Earlier")
        mount819(); await819(text819(R.string.panels818_unreadable))
        click819("Start panel choices again"); click819("Start again")
        await819(text819(R.string.panels819_failed)); visible819(text819(R.string.panels819_failed))
        assertEquals("Unknown", File(fixture819.root819, PanelChoice.SAVED).readText())
        assertEquals("Earlier", File(marker819, PanelChoice.SAVED).readText())
    }

}
