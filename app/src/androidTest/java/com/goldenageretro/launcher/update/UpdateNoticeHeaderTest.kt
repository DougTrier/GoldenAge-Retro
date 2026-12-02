/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.goldenageretro.launcher.update

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.provider.Settings
import java.io.File
import androidx.compose.foundation.layout.Column

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.HeaderTab
import com.goldenageretro.launcher.MainActivity
import com.goldenageretro.launcher.Page
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.ThemeLabel
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** UI-only published-release fixture: never downloads an APK or invokes the installer. */
class UpdateNoticeHeaderTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val release = ReleaseFeed.Release("v1.33.0.0+22", ReleaseFeed.Version(1, 33, 0, 22, 0),
        ReleaseFeed.Asset("fixture.apk", "https://github.com/fixture/app/releases/download/v1.33.0.0+22/fixture.apk", 4096),
        "0".repeat(64), null)
    private val state = mutableStateOf(UpdateNoticeState(release = release))
    private val foreground = mutableStateOf(true)
    private val resumed = mutableStateOf(true)
    private var updates = 0
    private val dismissals = mutableListOf<Boolean>()
    private var saveSucceeds = true
    private fun text(id: Int) = context.getString(id)

    private fun show() = ui.activityRule.scenario.onActivity { activity ->
        activity.setContent {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
                Column(Modifier.testTag("notice-preview")) {
                    UpdateNoticeHeader(theme, foreground.value, resumed.value, state.value,
                        onUpdate = { assertEquals(release, it); updates++ },
                        onDismiss = { offered, never ->
                            assertEquals(release, offered)
                            dismissals += never
                            if (saveSucceeds) state.value = UpdateNoticeState(enabled = !never)
                            saveSucceeds
                        }) {
                        HeaderTab(text(R.string.settings), theme, Page.SETTINGS, Page.LIBRARY, false,
                            ThemeLabel.TAB_SETTINGS) { }
                    }
                }
            }
        }
    }

    @Test fun theRedLabelSitsBelowSettingsAndDoesNothingUntilPressed() {
        show()
        val label = ui.onNodeWithText(text(R.string.update_notice_available)).assertIsDisplayed()
        val settings = ui.onNodeWithText(text(R.string.settings)).fetchSemanticsNode().boundsInRoot
        assertTrue("caption below the Settings label", label.fetchSemanticsNode().boundsInRoot.top >= settings.bottom)
        val image = label.captureToImage().asAndroidBitmap()
        var red = 0
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val pixel = image.getPixel(x, y)
            if (AndroidColor.red(pixel) > 180 && AndroidColor.red(pixel) > AndroidColor.green(pixel) + 30) red++
        }
        assertTrue("red text actually drawn", red > 0)
        if (InstrumentationRegistry.getArguments().getString("nativeCapture") == "true") {
            val frame = ui.onNodeWithTag("notice-preview").captureToImage().asAndroidBitmap()
            File(context.cacheDir, "update-notice-header.png").outputStream().use { output ->
                frame.compress(Bitmap.CompressFormat.PNG, 100, output)
            }
        }
        ui.onNodeWithText(text(R.string.update_notice_update)).assertDoesNotExist()
        assertEquals(0, updates)
    }

    @Test fun openingWithAControllerDoesNotAcceptAnUpdateAndAnExplicitChoiceDoes() {
        show()
        ui.onNodeWithText(text(R.string.update_notice_available)).performClick()
        ui.waitUntil(5_000) { ui.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(isFocused()).performKeyInput { pressKey(Key.Enter); pressKey(Key.ButtonA) }
        assertEquals("first focus is release identity, not the download action", 0, updates)
        ui.onNodeWithText(text(R.string.update_notice_update)).performClick()
        assertEquals(1, updates)
    }

    @Test fun dismissHidesThisOfferAndNeverNotifyIsAnExplicitSeparateChoice() {
        show()
        ui.onNodeWithText(text(R.string.update_notice_available)).performClick()
        ui.onNodeWithText(text(R.string.update_notice_dismiss)).performClick()
        ui.waitUntil(5_000) { dismissals.size == 1 }
        assertEquals(listOf(false), dismissals)
        ui.onNodeWithText(text(R.string.update_notice_available)).assertDoesNotExist()
        ui.runOnIdle { state.value = UpdateNoticeState(release = release) }
        ui.onNodeWithText(text(R.string.update_notice_available)).performClick()
        ui.onNodeWithText(text(R.string.update_notice_never)).performClick()
        ui.waitUntil(5_000) { dismissals.size == 2 }
        assertEquals(listOf(false, true), dismissals)
        assertFalse(state.value.enabled)
        assertEquals(0, updates)
    }

    @Test fun aSavedOfferWaitsForTheActiveAppAndReturningDoesNotPopUpAQuestion() {
        foreground.value = false; resumed.value = false
        show()
        ui.onNodeWithText(text(R.string.update_notice_available)).assertDoesNotExist()
        ui.runOnIdle { foreground.value = true; resumed.value = true }
        ui.onNodeWithText(text(R.string.update_notice_available)).assertIsDisplayed().performClick()
        ui.runOnIdle { foreground.value = false; resumed.value = false }
        ui.onNodeWithText(text(R.string.update_notice_update)).assertDoesNotExist()
        ui.runOnIdle { foreground.value = true; resumed.value = true }
        ui.onNodeWithText(text(R.string.update_notice_available)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.update_notice_update)).assertDoesNotExist()
        assertEquals(0, updates)
    }

    @Test fun aFailedPreferenceWriteKeepsTheChoiceAvailableForRetry() {
        saveSucceeds = false
        show()
        ui.onNodeWithText(text(R.string.update_notice_available)).performClick()
        ui.onNodeWithText(text(R.string.update_notice_never)).performClick()
        ui.onNodeWithText(text(R.string.update_notice_save_failed)).assertIsDisplayed()
        assertTrue(state.value.enabled)
        saveSucceeds = true
        ui.onNodeWithText(text(R.string.update_notice_never)).performClick()
        ui.waitUntil(5_000) { !state.value.enabled }
        ui.onNodeWithText(text(R.string.update_notice_available)).assertDoesNotExist()
    }

    @Test fun anotherAppCanStayAliveWhileReturningToGoldenAgeRestoresTheNotice() {
        // Retain the actual instance before it is covered. The rule's getter requires an active ActivityScenario.
        val main = ui.activity
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            val (active, top) = rememberUpdateNoticeForeground()
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
                UpdateNoticeHeader(theme, active, top, state.value, onUpdate = { updates++ }, onDismiss = { _,
                    _ -> true }) {
                    HeaderTab(text(R.string.settings), theme, Page.SETTINGS, Page.LIBRARY, false,
                        ThemeLabel.TAB_SETTINGS) { }
                }
            }
        } }
        ui.waitUntil(5_000) { ui.onAllNodesWithText(text(R.string.update_notice_available)).fetchSemanticsNodes()
            .isNotEmpty() }
        context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        fun top(): Boolean {
            var value = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync { value = main
                .topResumedForUpdateNotices }
            return value
        }
        ui.waitUntil(5_000) { !top() }
        assertEquals(0, updates)
        // Return through Main's real launcher activity while Settings remains in its separate task.
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        // Top-resumed arrives before native window focus and the next Compose draw.
        // Wait for the actual foreground notice, the same condition a person can observe.
        ui.waitUntil(5_000) {
            top() && runCatching {
                ui.onNodeWithText(text(R.string.update_notice_available)).assertIsDisplayed()
            }.isSuccess
        }
        ui.onNodeWithText(text(R.string.update_notice_available)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.update_notice_update)).assertDoesNotExist()
    }
}
