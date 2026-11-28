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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.Arrangement
import com.goldenageretro.hardware.ArrangementCodec
import com.goldenageretro.hardware.DisplaySignature
import com.goldenageretro.hardware.Label
import com.goldenageretro.hardware.Observed
import com.goldenageretro.hardware.PhysicalLayout
import com.goldenageretro.launcher.hardware.AndroidCapabilityObserver
import com.goldenageretro.persistence.DisplayArrangements
import com.goldenageretro.theme.ThemeResolver
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** WF-02 Arrange your screens with a real overlay second display (IMPLEMENTATION-BASELINE-27). */
@RunWith(AndroidJUnit4::class)
class ScreenSetupTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val now = AtomicLong(1_000_000)
    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }

    @After fun removeOverlay() { OverlayScreens.remove() }

    private fun twoScreens(): Map<Label, DisplaySignature> {
        shell("settings put global overlay_display_devices 1280x720/213")
        val observer = AndroidCapabilityObserver(context)
        var observed = observer.observe()
        repeat(50) { if (observed.displays.size < 2) { Thread.sleep(100); observed = observer.observe() } }
        return mapOf(Label.One to DisplaySignature.of(observed.displays.single { it.isDefault }),
            Label.Two to DisplaySignature.of(observed.displays.single { !it.isDefault }))
    }

    private fun show() {
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { it.setContent { Column(Modifier.verticalScroll(rememberScrollState())) { ScreenSetupPanel(theme, clock = { now.get() }) } } }
    }

    private fun text(id: Int) = context.getString(id)
    private fun waitFor(id: Int) = ui.waitUntil(10_000) { ui.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty() }
    private fun stored(labels: Map<Label, DisplaySignature>) = runBlocking {
        DisplayArrangements.open(context).read(DisplayArrangements.configurationDigest(Arrangement.configurationKey(labels.values)))
    }

    /** True when a window of this app is on a display other than the default one. */
    private fun windowOnSecondDisplay(): Boolean {
        val dump = shell("dumpsys window windows")
        return Regex("Window\\{[^}]*${context.packageName}[^}]*\\}[^\\n]*\\n[^\\n]*mDisplayId=([1-9]\\d*)").containsMatchIn(dump) ||
            dump.split("Window #").any { it.contains(context.packageName) && Regex("mDisplayId=([1-9]\\d*)").containsMatchIn(it) }
    }

    @Test fun twoOnTopKeptWithinTheWindowIsStoredAndTheSecondScreenShowsItsNumber() {
        val labels = twoScreens()
        val before = stored(labels)?.revision ?: 0L
        show()
        waitFor(R.string.arrange_look)
        ui.waitUntil(10_000) { windowOnSecondDisplay() }
        ui.onNodeWithText(text(R.string.arrange_two_top)).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.arrange_keep)).performScrollTo().performClick()
        waitFor(R.string.arrange_keep_question)
        now.addAndGet(5_000)
        ui.onNodeWithText(text(R.string.arrange_keep)).performScrollTo().performClick()
        waitFor(R.string.arrange_kept)
        val record = requireNotNull(stored(labels))
        assertEquals(before + 1, record.revision)
        val kept = requireNotNull(ArrangementCodec.decode(record.encoded))
        assertEquals(PhysicalLayout.Vertical(Label.Two, Label.One), kept.layout)
        assertEquals(Label.Two, kept.roles.gamesOn); assertEquals(Label.One, kept.roles.libraryOn)
    }

    @Test fun elapsingIsNeverConsentThePreviousLayoutComesBackAndNothingIsStored() {
        val labels = twoScreens()
        val before = stored(labels)
        show()
        waitFor(R.string.arrange_look)
        ui.onNodeWithText(text(R.string.arrange_side)).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.arrange_keep)).performScrollTo().performClick()
        waitFor(R.string.arrange_keep_question)
        now.addAndGet(15_001)
        waitFor(R.string.arrange_restored)
        assertEquals(before, stored(labels))
    }

    @Test fun aDisplayLostBeforeTheNumberWindowCannotOfferKeep() {
        val observed = AndroidCapabilityObserver(context).observe()
        val main = observed.displays.single { it.isDefault }
        val missing = main.copy(sessionId = Int.MAX_VALUE, isDefault = false, presentation = true,
            name = Observed.Known("Missing presentation fixture"))
        val labels = mapOf(Label.One to DisplaySignature.of(main), Label.Two to DisplaySignature.of(missing))
        val before = stored(labels)
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity {
            it.setContent {
                ScreenSetupPanel(theme, observe = { observed.copy(displays = listOf(main, missing)) })
            }
        }
        waitFor(R.string.arrange_unavailable)
        assertTrue("unidentified screens cannot offer a layout", ui.onAllNodesWithText(text(R.string.arrange_look))
            .fetchSemanticsNodes().isEmpty())
        ui.onNodeWithText(text(R.string.arrange_try_again)).performClick()
        waitFor(R.string.arrange_unavailable)
        assertEquals(before, stored(labels))
    }

    @Test fun withOneScreenThereIsNoQuestionAndNothingChanges() {
        shell("settings delete global overlay_display_devices")
        val observer = AndroidCapabilityObserver(context)
        repeat(50) { if (observer.observe().displays.size > 1) Thread.sleep(100) }
        show()
        // One screen all along: the page says one screen is in use, not that Screen 2 is missing (October 14).
        waitFor(R.string.arrange_one_screen_only)
        assertTrue(ui.onAllNodesWithText(text(R.string.arrange_unavailable)).fetchSemanticsNodes().isEmpty())
        assertTrue(ui.onAllNodesWithText(text(R.string.arrange_which_top)).fetchSemanticsNodes().isEmpty())
        ui.onNodeWithText(text(R.string.arrange_one_screen)).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.arrange_nothing_changed)).assertExists()
    }
}
