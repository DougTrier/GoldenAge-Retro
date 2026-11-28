/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.pm.PackageManager
import androidx.activity.compose.setContent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.goldenageretro.theme.ThemeResolver
import com.goldenageretro.persistence.NeedsReviewService

// T-case coverage (baseline 649): T24 (INV-24), T78 (INV-78), IA-19, IA-22, IA-27.
@RunWith(AndroidJUnit4::class)
class FoundationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    /**
     * Every case starts from the drawn shell. After an install the first start is slower than Compose's idle
     * check, and acting at once found no Manual tab yet ("Failed to inject touch input", 2026-10-12).
     */
    @Before fun theShellIsDrawn() {
        ui.waitUntil(20_000) { ui.onAllNodesWithText("Manual").filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun firstLaunchReachesHonestOfflineShell() {
        // The Library is the game browser (baseline 55); its folders and scanning are Settings → Game folders.
        ui.onNodeWithText(ui.activity.getString(R.string.browser_search)).assertIsDisplayed()
        for (note in listOf("Foundation preview", "Offline shell", "later reviewed stage", "foundation preview"))
            assertTrue(note, ui.onAllNodesWithText(note, substring = true).fetchSemanticsNodes().isEmpty())
        openGameFolders(ui)
        // Folder readiness runs outside Compose's idle tracking and can change the panel height.
        // Assert immediate startup above, then scroll only after that asynchronous text settles.
        val loading = ui.activity.getString(R.string.folder_status_loading)
        ui.waitUntil(timeoutMillis = 5_000) { ui.onAllNodesWithText(loading).fetchSemanticsNodes().isEmpty() }
        // The screen carries only final-state wording: no development notes (Doug, 2026-09-25: "this is not a place to leave notes").
        ui.onNodeWithText("Add folder").performScrollTo().assertIsDisplayed()
        for (note in listOf("Foundation preview", "Offline shell", "later reviewed stage", "foundation preview"))
            assertTrue(note, ui.onAllNodesWithText(note, substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test fun manualIsBundledAndBackReturnsToLibrary() {
        ui.onNodeWithText("Manual").performClick()
        ui.onNodeWithText("Make yourself at home").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("This help is stored on your device.", substring = true).assertExists()
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText(ui.activity.getString(R.string.browser_search)).assertExists()
    }

    @Test fun settingsDoNotRequirePermissionOrAccount() {
        ui.onAllNodesWithText("Settings").filter(hasClickAction()).onFirst().performClick()
        selectSettingsCategory(ui, SettingsCategory882.DEVICE)
        // Concept R001: Settings is tiles; Android Home is one of them, and nothing asks for a permission or account.
        ui.onNodeWithText("Android Home").scrollIfNeeded().assertIsDisplayed().assertHasClickAction()
        ui.onNodeWithText("Opens Android settings").assertExists()
    }

    /** WF-04 in the foundation shell (baseline 24): reachable from Settings, loads a real state, and returns to Settings. */
    @Test fun needsReviewAndIgnoredFilesOpenFromSettingsAndShowAnHonestState() {
        ui.onAllNodesWithText("Settings").filter(hasClickAction()).onFirst().performClick()
        val states = listOf(R.string.review_scan_first, R.string.review_empty_title, R.string.review_unavailable,
            R.string.review_nothing_applied).map { ui.activity.getString(it) }
        ui.onNodeWithText("Needs review").performScrollTo().performClick()
        ui.waitUntil(timeoutMillis = 10_000) { states.any { ui.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() } }
        // Concept R001: inside a section, the header's Settings button returns to Settings; the header does not scroll.
        ui.onAllNodesWithText("Settings").filter(hasClickAction()).onLast().performClick()
        ui.onNodeWithText("Ignored files").performScrollTo().performClick()
        val ignored = listOf(ui.activity.getString(R.string.review_scan_first), ui.activity.getString(R.string.ignored_footer),
            ui.activity.getString(R.string.review_unavailable))
        ui.waitUntil(timeoutMillis = 10_000) { ignored.any { ui.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() } }
    }

    /**
     * Concept R001's header must never push a page button off a narrow screen (found on the 683 dp emulator: inside a
     * Settings section, Settings fell off the edge). With all three buttons shown, each is fully on screen and works.
     */
    @Test fun everyHeaderButtonStaysOnScreenWhenAllThreeAreShown() {
        ui.onAllNodesWithText("Settings").filter(hasClickAction()).onFirst().performClick()
        ui.onNodeWithText("Needs review").performScrollTo().performClick()
        for (label in listOf("Library", "Manual", "Settings"))
            ui.onAllNodesWithText(label).filter(hasClickAction()).onFirst().assertIsDisplayed()
        ui.onAllNodesWithText("Settings").filter(hasClickAction()).onFirst().performClick()
        ui.onNodeWithText("Ignored files").performScrollTo().assertIsDisplayed()
    }

    @Test fun activityRecreationKeepsManualDestination() {
        ui.onNodeWithText("Manual").performClick()
        ui.activityRule.scenario.recreate()
        // The new instance can be reported resumed a moment before it is drawn and readable (FLAKY on API 37, 2026-09-25).
        ui.waitUntil(10_000) { runCatching { ui.onAllNodesWithText("Make yourself at home").fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false) }
        ui.onNodeWithText("Make yourself at home").assertExists()
        ui.onNodeWithText("Your library").assertDoesNotExist()
    }

    @Test fun foundationRequestsNoStorageOrOverlayAuthority() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // The int-flags form still works on every version the app supports, and a test needs no version branch.
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val permissions = info.requestedPermissions?.toSet().orEmpty()
        assertTrue(permissions.none { it in setOf(
            "android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.SYSTEM_ALERT_WINDOW"
        ) })
        // POST_NOTIFICATIONS left this list when Doug approved the background scan's notification (2026-09-26; baseline 38),
        // and INTERNET when ScreenScraper landed (OPEN-DECISIONS 1h; Doug 2026-09-25 and 2026-09-28, IMP-09.06).
        // MANAGE_EXTERNAL_STORAGE left it when Doug asked for the in-app shared-storage browser (October 4, baseline 275;
        // bb1867c0): Android's all-files access, granted by the person on its own settings screen, reviewed in
        // config/manifest-surface.json. Only that one entry left; legacy storage and overlay authority stay forbidden.
        assertEquals(30, context.applicationInfo.minSdkVersion)
    }

    @Test fun missingSystemHomeHandlerLeavesActionableRecoveryAndLibraryReachable() {
        ui.activityRule.scenario.onActivity {
            it.setContent { FoundationShell(ThemeResolver.bundled().resolve(emptyMap()).theme) { false } }
        }
        ui.onAllNodesWithText("Settings").filter(hasClickAction()).onFirst().performClick()
        selectSettingsCategory(ui, SettingsCategory882.DEVICE)
        ui.onNodeWithText("Android Home").scrollIfNeeded().performClick()
        ui.onNodeWithText("Home settings are unavailable here.", substring = true).scrollIfNeeded().assertIsDisplayed()
        ui.onNodeWithText("Library").performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.browser_search)).assertExists()
    }

    @Test fun directionalConfirmCanOpenManualWithoutTouchActivation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Touch-mode changes are window events. Wait for the active window and dispatch before
        // requesting Compose focus; otherwise API30 can clear it after the request but before the key.
        ui.waitUntil(timeoutMillis = 5_000) { ui.activity.hasWindowFocus() }
        val priorTouchMode = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
        instrumentation.setInTouchMode(false)
        try {
            instrumentation.waitForIdleSync()
            ui.waitForIdle()
            // Enter keyboard input through the Android event route too. API30 can report
            // native non-touch mode before Compose has observed an input-mode transition.
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_RIGHT)
            instrumentation.waitForIdleSync()
            ui.waitForIdle()
            ui.onNodeWithText("Manual").performSemanticsAction(SemanticsActions.RequestFocus)
            ui.onNodeWithText("Manual").assertIsFocused()
            ui.onNodeWithText("Manual").performKeyInput { pressKey(Key.DirectionCenter) }
            ui.waitForIdle()
            ui.onNodeWithText("Make yourself at home").assertExists()
        } finally {
            instrumentation.setInTouchMode(priorTouchMode)
            instrumentation.waitForIdleSync()
        }
    }

    @Test fun leavingLibraryInvokesOneOwnerFencePerActualDeparture() {
        val exits = AtomicInteger()
        ui.activityRule.scenario.onActivity {
            it.setContent {
                FoundationShell(
                    ThemeResolver.bundled().resolve(emptyMap()).theme,
                    onLibraryExit = { exits.incrementAndGet() },
                ) { false }
            }
        }

        ui.onAllNodesWithText("Settings").filter(hasClickAction()).onFirst().performClick()
        ui.waitForIdle()
        assertEquals(1, exits.get())
        ui.onNodeWithText("Manual").performClick()
        ui.waitForIdle()
        assertEquals(1, exits.get())
        ui.onNodeWithText("Library").performClick()
        ui.onAllNodesWithText("Settings").filter(hasClickAction()).onFirst().performClick()
        ui.waitForIdle()
        assertEquals(2, exits.get())
    }

    /** Concept R001 slice C: Settings is tiles, each with its state, each opening its section; Back returns to the tiles. */
    @Test fun settingsTilesShowTheirStateAndOpenTheirSections() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        fun t(id: Int) = context.getString(id)
        fun shown(label: String) = ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        val theme = com.goldenageretro.theme.ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity { it.setContent { FoundationShell(theme) { false } } }
        ui.onNodeWithText(t(R.string.settings)).performClick()
        selectSettingsCategory(ui, SettingsCategory882.MAINTENANCE)
        assertTrue("tile ${t(R.string.advanced)}", shown(t(R.string.advanced)))
        selectSettingsCategory(ui, SettingsCategory882.DEVICE)
        ui.waitUntil(5_000) { shown(t(R.string.tile_arrange_line)) }
        listOf(R.string.arrange_title, R.string.voice_title, R.string.tile_home).forEach {
            assertTrue("tile ${t(it)}", shown(t(it)))
        }
        assertTrue("the Home tile says what it does", shown(t(R.string.tile_home_state)))
        assertTrue("the voice tile shows the microphone state", shown(t(R.string.voice_mic_off)) || shown(t(R.string.tile_microphone_allowed)))
        assertTrue("the arrange tile shows the screens", shown(t(R.string.tile_one_screen)) || shown(t(R.string.tile_two_screens)))
        ui.onNodeWithText(t(R.string.tile_home)).scrollIfNeeded().performClick()
        ui.waitUntil(5_000) { shown(t(R.string.home_unavailable)) }
        ui.onNodeWithText(t(R.string.voice_title)).scrollIfNeeded().performClick()
        ui.waitUntil(5_000) { shown(t(R.string.voice_results_later)) }
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        selectSettingsCategory(ui, SettingsCategory882.DEVICE)
        ui.waitUntil(5_000) { shown(t(R.string.tile_arrange_line)) }
        selectSettingsCategory(ui, SettingsCategory882.MAINTENANCE)
        ui.onNodeWithText(t(R.string.advanced)).scrollIfNeeded().performClick()
        ui.waitUntil(5_000) {
            ui.onAllNodesWithText(t(R.string.advanced)).filter(hasClickAction()).fetchSemanticsNodes().isEmpty()
        }
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        selectSettingsCategory(ui, SettingsCategory882.DEVICE)
        ui.waitUntil(5_000) { shown(t(R.string.tile_arrange_line)) }
    }

    /** INV-174: a tile count says it is being counted until it arrives, then shows the listed figure in locale numbers. */
    @Test fun settingsTileCountsSayWhenCountingAndUseLocaleNumbers() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        val gate = kotlinx.coroutines.CompletableDeferred<NeedsReviewService.Load>()
        ui.activityRule.scenario.onActivity { it.setContent { SettingsTiles(theme, { false }, null, load = { gate.await() }, onSection = {}) } }
        val counting = context.getString(R.string.tile_counting)
        ui.waitUntil(5_000) { ui.onAllNodesWithText(counting).fetchSemanticsNodes().size == 2 }
        val ignored = (1..11_622).map { NeedsReviewService.File("g$it", "d$it", null, "root") }
        gate.complete(NeedsReviewService.Load.Ready(NeedsReviewService.Snapshot(emptyList(), emptyList(), emptyList(),
            listOf(NeedsReviewService.IgnoredGroup("not-a-game", ignored, listOf("txt"))))))
        val many = context.resources.getQuantityString(R.plurals.tile_files, 11_622, java.text.NumberFormat.getIntegerInstance().format(11_622))
        ui.waitUntil(5_000) { ui.onAllNodesWithText(many).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("grouped for the locale", many != context.resources.getQuantityString(R.plurals.tile_files, 11_622, "11622"))
        assertTrue("Needs review lists none", ui.onAllNodesWithText(context.resources.getQuantityString(R.plurals.tile_files, 0, "0")).fetchSemanticsNodes().isNotEmpty())
        assertTrue("nothing still says counting", ui.onAllNodesWithText(counting).fetchSemanticsNodes().isEmpty())
    }

    /** INV-174: a count that cannot be read says so; it is never a blank or an invented figure. */
    @Test fun settingsTileCountsSayWhenTheyCannotBeRead() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
        ui.activityRule.scenario.onActivity {
            it.setContent { SettingsTiles(theme, { false }, null, load = { NeedsReviewService.Load.Unavailable }, onSection = {}) }
        }
        ui.waitUntil(5_000) { ui.onAllNodesWithText(context.getString(R.string.tile_count_failed)).fetchSemanticsNodes().size == 2 }
    }

    /** Concept R001: with nothing focused, the first D-pad press lands on the page's primary action, not the header. */
    @Test fun theFirstDirectionalPressLandsOnThePagesPrimaryAction() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ui.waitUntil(timeoutMillis = 5_000) { ui.activity.hasWindowFocus() }
        // Settings is the same on every device state: its first tile is the primary.
        // Window focus can precede the shell's merged navigation semantics (baseline467).
        val settings = hasText("Settings") and hasClickAction()
        ui.waitUntil(5_000) { ui.onAllNodes(settings).fetchSemanticsNodes().size == 1 }
        ui.onNode(settings).performClick()
        selectSettingsCategory(ui, SettingsCategory882.LIBRARY)
        ui.waitUntil(5_000) { ui.onAllNodesWithText(ui.activity.getString(R.string.folders_tile)).fetchSemanticsNodes().isNotEmpty() }
        val priorTouchMode = ui.runOnUiThread { ui.activity.window.decorView.isInTouchMode }
        instrumentation.setInTouchMode(false)
        try {
            instrumentation.waitForIdleSync()
            ui.waitForIdle()
            if (ui.onAllNodes(isFocused()).fetchSemanticsNodes().isEmpty()) {
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_DPAD_UP)
                instrumentation.waitForIdleSync()
                ui.waitForIdle()
            }
            // Game folders is Settings' first tile since the browser became the Library (baseline 55).
            ui.onNode(hasText(ui.activity.getString(R.string.folders_tile)) and hasClickAction()).assertIsFocused()
        } finally {
            instrumentation.setInTouchMode(priorTouchMode)
            instrumentation.waitForIdleSync()
        }
    }
}
