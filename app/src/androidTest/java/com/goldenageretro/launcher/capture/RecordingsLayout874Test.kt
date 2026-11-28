/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.capture

import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.File
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual Recordings page; layout/navigation only, never starts capture/streaming or alters a published clip. */
@RunWith(AndroidJUnit4::class)
class RecordingsLayout874Test {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    @Before fun proofOnly() { assertEquals("com.goldenageretro.launcher.proof", ui.activity.packageName) }
    @After fun detach() { ui.activityRule.scenario.onActivity { it.setContent { } } }

    @Test fun onScreenControlResetIsWholeWithoutScrollingThePage() {
        mount()
        categoryIfPresent(ui.activity.getString(R.string.recordings874_control))
        whole(ui.activity.getString(R.string.capture_control_reset))
    }

    @Test fun clipRefreshIsWholeWithoutScrollingThePage() {
        mount()
        categoryIfPresent(ui.activity.getString(R.string.capture_clips))
        whole(ui.activity.getString(R.string.capture_refresh))
    }

    @Test fun customStreamDraftSurvivesSectionNavigationWithoutPersisting() {
        val destinationFile = File(ui.activity.filesDir, "stream-destinations.json")
        assertTrue(!destinationFile.exists())
        mount()
        pick("Recording ▾", "Stream setup")
        pick("Add a service ▾", "Add Custom")
        val server = ui.activity.getString(R.string.stream_server)
        val secret = ui.activity.getString(R.string.stream_key)
        ui.onNodeWithContentDescription(server).performTextReplacement("rtmps://example.invalid/live")
        ui.onNodeWithContentDescription(secret).performTextReplacement("874-disposable-fixture")
        whole(ui.activity.getString(R.string.stream_save))
        whole(ui.activity.getString(R.string.stream_cancel))
        pick("Stream setup ▾", "Your clips")
        pick("Your clips ▾", "Stream setup")
        ui.onNodeWithContentDescription(server).assertTextEquals("rtmps://example.invalid/live")
        ui.onNodeWithContentDescription(secret)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.InputText,
                AnnotatedString("874-disposable-fixture")))
            .assertTextEquals("•".repeat("874-disposable-fixture".length))
        assertTrue(!destinationFile.exists())
        ui.onNodeWithText(ui.activity.getString(R.string.stream_cancel)).performClick()
        ui.onNodeWithText("Add a service ▾").assertIsDisplayed()
        assertTrue(!destinationFile.exists())
    }

    @Test fun invalidStreamFailureSurvivesChangingTheSection() {
        val destinationFile = File(ui.activity.filesDir, "stream-destinations.json")
        assertTrue(!destinationFile.exists())
        mount()
        pick("Recording ▾", "Stream setup")
        pick("Add a service ▾", "Add Custom")
        ui.onNodeWithText(ui.activity.getString(R.string.stream_save)).performClick()
        val refused = ui.activity.getString(R.string.stream_bad_entry)
        ui.onNodeWithText(refused).assertIsDisplayed()
        pick("Stream setup ▾", "On-screen control")
        ui.onNodeWithText(refused).assertIsDisplayed()
        assertTrue(!destinationFile.exists())
    }

    @Test fun leavingShortcutCancelsAssignmentWithoutSavingABinding() {
        val store = CaptureShortcut(ui.activity)
        val before = store.read()
        mount()
        pick("Recording ▾", "Shortcut")
        ui.onNodeWithText(ui.activity.getString(R.string.capture_shortcut_assign)).performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.capture_shortcut_press)).assertIsDisplayed()
        pick("Shortcut ▾", "Recording")
        pick("Recording ▾", "Shortcut")
        whole(ui.activity.getString(R.string.capture_shortcut_assign))
        assertEquals(before, store.read())
    }

    @Test fun cancellingRateSelectionDoesNotWriteCapturePreferences() {
        val preferences = File(ui.activity.filesDir, "capture-settings")
        val before = if (preferences.exists()) preferences.readBytes().toList() else null
        mount()
        val rate = "${ui.activity.getString(R.string.capture_frame_rate)}: " +
            ui.activity.getString(R.string.capture_fps, CaptureSettings(ui.activity).read().first) + " ▾"
        pick(rate, ui.activity.getString(R.string.look872_cancel))
        assertEquals(before, if (preferences.exists()) preferences.readBytes().toList() else null)
    }

    @Test fun enlargedTextKeepsResetReachableInABoundedReader() {
        mount(1.7f)
        pick("Recording ▾", "On-screen control")
        ui.onNodeWithText(ui.activity.getString(R.string.capture_control_reset)).performScrollTo()
            .assertIsDisplayed()
    }

    private fun whole(label: String) {
        val node = ui.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(theme.metric(MetricRole.ACTION), node.boundsInRoot.height, 0.5f)
    }

    private fun categoryIfPresent(label: String) {
        val first = "Recording ▾"
        if (ui.onAllNodesWithText(first).fetchSemanticsNodes().isNotEmpty()) pick(first, label)
    }

    private fun pick(button: String, choice: String) {
        ui.onNodeWithText(button).performClick()
        ui.waitUntil(5_000) { ui.runOnIdle { WindowInspector.getGlobalWindowViews().any {
            it.hasWindowFocus() &&
                (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION
        } } }
        ui.onNodeWithText(choice).assertIsDisplayed().performClick()
    }

    private fun mount(fontScale: Float = 1f) {
        ui.activityRule.scenario.onActivity { it.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                Box(Modifier.requiredSize(785.dp, 300.dp)) { RecordingsPage(theme) }
            }
        } }
        ui.waitUntil(5_000) { ui.runOnIdle { ui.activity.hasWindowFocus() } }
    }
}
