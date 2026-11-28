/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.SearchLibrary
import com.goldenageretro.theme.ThemeResolver
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Shared Library/Voice PlayWith presentation tests (IMPLEMENTATION-BASELINE-280).
 *
 * Verifies:
 * - Grouped emulator options: "Recommended for this device" (shown only when recommended == true) and "Installed alternatives".
 * - Column vertical layout matches the real dialog, preserving option identity and visual ordering.
 * - Presentation never automatically selects or dispatches an option.
 * - "Remember my choice" section heading in Review state above Game/System/Ask controls and change note.
 * - Truthful RetroArch core inventory guidance when core directory/access cannot be verified or cores are missing.
 * - Standalone verified emulator choices remain visible and selectable even when RetroArch core inventory is unknown/missing.
 * - Focused controller D-pad / button A press-release ownership, cancelled release refusal, and window/retirement fencing.
 * - Exact rendered token ownership across option picks, scope switches, ask toggles, and confirmations.
 */
@RunWith(AndroidJUnit4::class)
class EmulatorChoicePresentationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme

    private fun text(id: Int): String = context.getString(id)
    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)
    private fun present(id: Int): Boolean = ui.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty()

    private fun syntheticSnapshot(platformId: String = "super-nintendo"): LaunchChoiceSnapshot =
        LaunchChoiceSnapshot(
            generation = UUID.fromString("00000000-0000-0000-0000-000000000001"),
            epoch = 1L,
            gameId = "00000000-0000-0000-0000-000000000002",
            platformId = platformId,
            browseId = UUID.fromString("00000000-0000-0000-0000-000000000003"),
            browseRevision = 1L,
            game = LaunchPreference(null, null, null, 1L),
            system = LaunchPreference(null, null, null, 1L)
        )

    private fun syntheticChoices(
        options: List<RouteOption>,
        reason: RouteChoiceReason = RouteChoiceReason.Unchosen,
        coreInventoryUnknown: Boolean = false,
        missingCores: Boolean = false,
        snapshot: LaunchChoiceSnapshot = syntheticSnapshot()
    ): RouteChoices = RouteChoices(
        preferences = snapshot,
        offered = options,
        reason = reason,
        coreInventoryUnknown = coreInventoryUnknown,
        missingCores = missingCores
    )

    @Test
    fun recommendedGrouping_whenRecommendedPresent_showsBothSectionsInOrder() {
        val recOption = RouteOption("route_snes9x", "Snes9x", current = false, fingerprint = "f1".repeat(32), recommended = true)
        val altOption1 = RouteOption("route_bsnes", "bsnes", current = false, fingerprint = "f2".repeat(32), recommended = false)
        val altOption2 = RouteOption("route_retroarch_2005", "RetroArch Snes9x 2005", current = false, fingerprint = "f3".repeat(32), recommended = false)
        val choices = syntheticChoices(listOf(recOption, altOption1, altOption2))

        val renderedToken = Any()
        var pickedToken: Any? = null
        var pickedOption: RouteOption? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())
                ) {
                    PlayWithBody(
                        theme = theme,
                        state = LibraryPlayWithState.Ready(choices),
                        rendered = renderedToken,
                        onPick = { token, option -> pickedToken = token; pickedOption = option },
                        onConfirm = {},
                        onScope = { _, _ -> },
                        onAsk = {},
                        onRetryRead = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        // Both group headers are present
        ui.onNodeWithText(text(R.string.emulator280_recommended)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.emulator280_installed_alternatives)).assertIsDisplayed()

        // All options are displayed
        ui.onNodeWithText("Snes9x").assertIsDisplayed()
        ui.onNodeWithText("bsnes").assertIsDisplayed()
        ui.onNodeWithText("RetroArch Snes9x 2005").assertIsDisplayed()

        // Relative visual order in Column: Recommended header < Snes9x < Alternatives header < bsnes < RetroArch 2005
        val recHeaderY = ui.onNodeWithText(text(R.string.emulator280_recommended)).fetchSemanticsNode().positionInRoot.y
        val recOptionY = ui.onNodeWithText("Snes9x").fetchSemanticsNode().positionInRoot.y
        val altHeaderY = ui.onNodeWithText(text(R.string.emulator280_installed_alternatives)).fetchSemanticsNode().positionInRoot.y
        val altOption1Y = ui.onNodeWithText("bsnes").fetchSemanticsNode().positionInRoot.y
        val altOption2Y = ui.onNodeWithText("RetroArch Snes9x 2005").fetchSemanticsNode().positionInRoot.y

        assertTrue("Recommended header above recommended option", recHeaderY < recOptionY)
        assertTrue("Recommended option above alternatives header", recOptionY < altHeaderY)
        assertTrue("Alternatives header above first alternative", altHeaderY < altOption1Y)
        assertTrue("First alternative above second alternative", altOption1Y < altOption2Y)

        // No auto-selection occurred
        assertNull("Rendering never auto-selects", pickedOption)

        // Picking an option passes the rendered token
        ui.onNodeWithText("Snes9x").performClick()
        ui.waitForIdle()
        assertSame("Pick passes exact rendered token", renderedToken, pickedToken)
        assertEquals("Pick selected the recommended option", recOption, pickedOption)
    }

    @Test
    fun recommendedGrouping_whenNoRecommendedPresent_showsOnlyInstalledAlternatives() {
        val alt1 = RouteOption("route_bsnes", "bsnes", current = false, fingerprint = "f1".repeat(32), recommended = false)
        val alt2 = RouteOption("route_retroarch", "RetroArch Snes9x", current = false, fingerprint = "f2".repeat(32), recommended = false)
        val choices = syntheticChoices(listOf(alt1, alt2))

        val renderedToken = Any()
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())
                ) {
                    PlayWithBody(
                        theme = theme,
                        state = LibraryPlayWithState.Ready(choices),
                        rendered = renderedToken,
                        onPick = { _, _ -> },
                        onConfirm = {},
                        onScope = { _, _ -> },
                        onAsk = {},
                        onRetryRead = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        // "Recommended for this device" MUST NOT be shown
        assertFalse("Recommended header omitted when none recommended", present(R.string.emulator280_recommended))

        // "Installed alternatives" header is shown
        ui.onNodeWithText(text(R.string.emulator280_installed_alternatives)).assertIsDisplayed()
        ui.onNodeWithText("bsnes").assertIsDisplayed()
        ui.onNodeWithText("RetroArch Snes9x").assertIsDisplayed()

        // Alternatives header is above the options
        val altHeaderY = ui.onNodeWithText(text(R.string.emulator280_installed_alternatives)).fetchSemanticsNode().positionInRoot.y
        val opt1Y = ui.onNodeWithText("bsnes").fetchSemanticsNode().positionInRoot.y
        assertTrue("Alternatives header above options", altHeaderY < opt1Y)
    }

    @Test
    fun noAutomaticSelection_whenRenderedWithRecommendations_doesNotSelectAnyOption() {
        val rec = RouteOption("rec", "Recommended Emulator", current = false, fingerprint = "f1".repeat(32), recommended = true)
        val alt = RouteOption("alt", "Alternative Emulator", current = false, fingerprint = "f2".repeat(32), recommended = false)
        val choices = syntheticChoices(listOf(rec, alt))

        var picked = false
        val renderedToken = Any()

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())
                ) {
                    PlayWithBody(
                        theme = theme,
                        state = LibraryPlayWithState.Ready(choices),
                        rendered = renderedToken,
                        onPick = { _, _ -> picked = true },
                        onConfirm = {},
                        onScope = { _, _ -> },
                        onAsk = {},
                        onRetryRead = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        assertFalse("Rendering choices never auto-selects any route", picked)
    }

    @Test
    fun reviewState_showsRememberMyChoiceSectionOverScopeControlsAndPassesTokens() {
        val option = RouteOption("route_snes9x", "Snes9x", current = false, fingerprint = "f1".repeat(32), recommended = true)
        val choices = syntheticChoices(listOf(option))

        val renderedToken = Any()
        var confirmedToken: Any? = null
        var scopedToken: Any? = null
        var chosenScope: LaunchChoiceScope? = null
        var askedToken: Any? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())
                ) {
                    PlayWithBody(
                        theme = theme,
                        state = LibraryPlayWithState.Review(choices, option, LaunchChoiceScope.Game, askEveryTime = false),
                        rendered = renderedToken,
                        onPick = { _, _ -> },
                        onConfirm = { token -> confirmedToken = token },
                        onScope = { token, scope -> scopedToken = token; chosenScope = scope },
                        onAsk = { token -> askedToken = token },
                        onRetryRead = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        // "Remember my choice" section heading is displayed
        ui.onNodeWithText(text(R.string.emulator280_remember_choice)).assertIsDisplayed()

        // Existing controls and notes are displayed
        ui.onNodeWithText(text(R.string.library260_play_with_change_note)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.launch264_game_scope)).assertIsDisplayed()
        val systemScopeLabel = text(R.string.launch264_system_scope, SearchLibrary.systemName(choices.preferences.platformId))
        ui.onNodeWithText(systemScopeLabel).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.launch264_ask_off)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.launch264_confirm, option.label)).assertIsDisplayed()

        // Visual position: Remember my choice is placed above change note and scope controls
        val rememberY = ui.onNodeWithText(text(R.string.emulator280_remember_choice)).fetchSemanticsNode().positionInRoot.y
        val changeNoteY = ui.onNodeWithText(text(R.string.library260_play_with_change_note)).fetchSemanticsNode().positionInRoot.y
        val gameScopeY = ui.onNodeWithText(text(R.string.launch264_game_scope)).fetchSemanticsNode().positionInRoot.y
        assertTrue("Remember my choice above change note", rememberY < changeNoteY)
        assertTrue("Change note above scope controls", changeNoteY < gameScopeY)

        // Scope switch passes rendered token
        ui.onNodeWithText(systemScopeLabel).performClick()
        ui.waitForIdle()
        assertSame("Scope switch passes rendered token", renderedToken, scopedToken)
        assertEquals("Scope switched to System", LaunchChoiceScope.System, chosenScope)

        // Ask toggle passes rendered token
        ui.onNodeWithText(text(R.string.launch264_ask_off)).performClick()
        ui.waitForIdle()
        assertSame("Ask toggle passes rendered token", renderedToken, askedToken)

        // Confirm passes rendered token
        ui.onNodeWithText(text(R.string.launch264_confirm, option.label)).performClick()
        ui.waitForIdle()
        assertSame("Confirm passes rendered token", renderedToken, confirmedToken)
    }

    @Test
    fun pendingChoiceState_preservesRecommendedAndAlternativesGrouping_withoutClickability() {
        val recOption = RouteOption("route_rec", "Recommended", current = false, fingerprint = "f1".repeat(32), recommended = true)
        val altOption = RouteOption("route_alt", "Alternative", current = false, fingerprint = "f2".repeat(32), recommended = false)
        val choices = syntheticChoices(listOf(recOption, altOption))
        val command = LaunchChoiceCommand(
            operationId = UUID.randomUUID(),
            expected = choices.preferences,
            scope = LaunchChoiceScope.Game,
            routeId = recOption.routeId,
            routeFingerprint = recOption.fingerprint,
            askEveryTime = null
        )

        val renderedToken = Any()
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())
                ) {
                    PlayWithBody(
                        theme = theme,
                        state = LibraryPlayWithState.PendingChoice(recOption, choices, command),
                        rendered = renderedToken,
                        onPick = { _, _ -> },
                        onConfirm = {},
                        onScope = { _, _ -> },
                        onAsk = {},
                        onRetryRead = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        // Saving label is displayed
        ui.onNodeWithText(text(R.string.play_with_saving, recOption.label)).assertIsDisplayed()

        // Both section headers are displayed
        ui.onNodeWithText(text(R.string.emulator280_recommended)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.emulator280_installed_alternatives)).assertIsDisplayed()

        // Both options displayed
        ui.onNodeWithText("Recommended").assertIsDisplayed()
        ui.onNodeWithText("Alternative").assertIsDisplayed()

        // Neither option row is clickable during save
        assertFalse("Recommended row has no click action while saving",
            ui.onAllNodesWithText("Recommended").filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty())
        assertFalse("Alternative row has no click action while saving",
            ui.onAllNodesWithText("Alternative").filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun coreInventoryUnknown_whenEmpty_showsTruthfulGuidance_notGenericEmpty() {
        val choices = syntheticChoices(options = emptyList(), coreInventoryUnknown = true, missingCores = false)

        val renderedToken = Any()
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())
                ) {
                    PlayWithBody(
                        theme = theme,
                        state = LibraryPlayWithState.Ready(choices),
                        rendered = renderedToken,
                        onPick = { _, _ -> },
                        onConfirm = {},
                        onScope = { _, _ -> },
                        onAsk = {},
                        onRetryRead = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        // Truthful guidance without generic storage-grant promise is shown
        val expected = text(R.string.emulator280_core_inventory_unknown)
        ui.onNodeWithText(expected).assertIsDisplayed()
        assertEquals("RetroArch cores cannot be verified on this device. Open RetroArch to check them, or choose a verified alternative.", expected)

        // Generic "None installed" is NOT shown
        assertFalse("Generic none installed omitted when core inventory unknown", present(R.string.play_with_none))
        assertFalse("Missing cores notice omitted when state is unknown", present(R.string.emulator280_missing_cores))
    }

    @Test
    fun missingCores_whenEmpty_showsTruthfulGuidance_notGenericEmpty() {
        val choices = syntheticChoices(options = emptyList(), coreInventoryUnknown = false, missingCores = true)

        val renderedToken = Any()
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())
                ) {
                    PlayWithBody(
                        theme = theme,
                        state = LibraryPlayWithState.Ready(choices),
                        rendered = renderedToken,
                        onPick = { _, _ -> },
                        onConfirm = {},
                        onScope = { _, _ -> },
                        onAsk = {},
                        onRetryRead = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        // Missing cores notice is shown
        ui.onNodeWithText(text(R.string.emulator280_missing_cores)).assertIsDisplayed()

        // Generic "None installed" is NOT shown
        assertFalse("Generic none installed omitted when cores are missing", present(R.string.play_with_none))
        assertFalse("Unknown core guidance omitted when missing is confirmed", present(R.string.emulator280_core_inventory_unknown))
    }

    @Test
    fun genericNoneInstalled_whenEmptyWithoutCoreIssues_showsNoneInstalled() {
        val choices = syntheticChoices(options = emptyList(), coreInventoryUnknown = false, missingCores = false)

        val renderedToken = Any()
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())
                ) {
                    PlayWithBody(
                        theme = theme,
                        state = LibraryPlayWithState.Ready(choices),
                        rendered = renderedToken,
                        onPick = { _, _ -> },
                        onConfirm = {},
                        onScope = { _, _ -> },
                        onAsk = {},
                        onRetryRead = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        // Generic "None installed" is shown
        ui.onNodeWithText(text(R.string.play_with_none)).assertIsDisplayed()

        // Neither core notice is shown
        assertFalse(present(R.string.emulator280_core_inventory_unknown))
        assertFalse(present(R.string.emulator280_missing_cores))
    }

    @Test
    fun coreInventoryUnknown_withStandaloneAlternatives_doesNotHideStandaloneOptions() {
        val standalone = RouteOption("route_bsnes", "bsnes Standalone", current = false,
            fingerprint = "f1".repeat(32), recommended = false)
        val choices = syntheticChoices(listOf(standalone), coreInventoryUnknown = true, missingCores = false)

        val renderedToken = Any()
        var pickedToken: Any? = null
        var pickedOption: RouteOption? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())
                ) {
                    PlayWithBody(
                        theme = theme,
                        state = LibraryPlayWithState.Ready(choices),
                        rendered = renderedToken,
                        onPick = { token, option -> pickedToken = token; pickedOption = option },
                        onConfirm = {},
                        onScope = { _, _ -> },
                        onAsk = {},
                        onRetryRead = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        // Guidance caption is shown
        ui.onNodeWithText(text(R.string.emulator280_core_inventory_unknown)).assertIsDisplayed()

        // Standalone option is NOT hidden; it is displayed and selectable
        ui.onNodeWithText("bsnes Standalone").assertIsDisplayed().performClick()
        ui.waitForIdle()

        assertSame("Pick passes rendered token", renderedToken, pickedToken)
        assertEquals("Pick selected the standalone alternative", standalone, pickedOption)
    }

    @Test
    fun missingCores_withStandaloneAlternatives_doesNotHideStandaloneOptions() {
        val standalone = RouteOption("route_bsnes", "bsnes Standalone", current = false,
            fingerprint = "f1".repeat(32), recommended = false)
        val choices = syntheticChoices(listOf(standalone), coreInventoryUnknown = false, missingCores = true)

        val renderedToken = Any()
        var pickedToken: Any? = null
        var pickedOption: RouteOption? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())
                ) {
                    PlayWithBody(
                        theme = theme,
                        state = LibraryPlayWithState.Ready(choices),
                        rendered = renderedToken,
                        onPick = { token, option -> pickedToken = token; pickedOption = option },
                        onConfirm = {},
                        onScope = { _, _ -> },
                        onAsk = {},
                        onRetryRead = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        // Guidance caption is shown
        ui.onNodeWithText(text(R.string.emulator280_missing_cores)).assertIsDisplayed()

        // Standalone option is NOT hidden; it is displayed and selectable
        ui.onNodeWithText("bsnes Standalone").assertIsDisplayed().performClick()
        ui.waitForIdle()

        assertSame("Pick passes rendered token", renderedToken, pickedToken)
        assertEquals("Pick selected the standalone alternative", standalone, pickedOption)
    }

    @Test
    fun optionWithoutFingerprint_isNotClickable() {
        val unavailableIdentity = RouteOption("route_unknown", "Unverified Emulator", current = false,
            fingerprint = null, recommended = false)
        val choices = syntheticChoices(listOf(unavailableIdentity))

        var picked = false
        val renderedToken = Any()

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())
                ) {
                    PlayWithBody(
                        theme = theme,
                        state = LibraryPlayWithState.Ready(choices),
                        rendered = renderedToken,
                        onPick = { _, _ -> picked = true },
                        onConfirm = {},
                        onScope = { _, _ -> },
                        onAsk = {},
                        onRetryRead = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        ui.onNodeWithText("Unverified Emulator").assertIsDisplayed()
        assertFalse("Option without fingerprint has no click action",
            ui.onAllNodesWithText("Unverified Emulator").filter(hasClickAction()).fetchSemanticsNodes().isNotEmpty())
        assertFalse("Unverified route was not picked", picked)
    }

    @Test
    fun controllerConfirm_focusedOption_actsOnReleaseNotOnDown() {
        val option = RouteOption("route_snes9x", "Snes9x", current = false, fingerprint = "f1".repeat(32), recommended = true)
        val choices = syntheticChoices(listOf(option))

        val renderedToken = Any()
        var pickedOption: RouteOption? = null
        var pickedToken: Any? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())
                ) {
                    PlayWithBody(
                        theme = theme,
                        state = LibraryPlayWithState.Ready(choices),
                        rendered = renderedToken,
                        onPick = { token, opt -> pickedToken = token; pickedOption = opt },
                        onConfirm = {},
                        onScope = { _, _ -> },
                        onAsk = {},
                        onRetryRead = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        // Focus the row
        val node = ui.onNodeWithText("Snes9x")
        node.performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()

        // Key down: Button A must arm the press, but NEVER trigger it yet
        val downTime = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(downEvent))
        ui.waitForIdle()
        assertNull("Button A down does not trigger pick before release", pickedOption)

        // Key up: matching release triggers the pick with the rendered token
        val upEvent = KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(upEvent))
        ui.waitForIdle()

        assertSame("Controller release passes exact rendered token", renderedToken, pickedToken)
        assertEquals("Controller release picks focused option", option, pickedOption)
    }

    @Test
    fun controllerConfirm_dpadCenter_actsOnRelease() {
        val option = RouteOption("route_bsnes", "bsnes", current = false, fingerprint = "f2".repeat(32), recommended = false)
        val choices = syntheticChoices(listOf(option))

        val renderedToken = Any()
        var pickedOption: RouteOption? = null
        var pickedToken: Any? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())
                ) {
                    PlayWithBody(
                        theme = theme,
                        state = LibraryPlayWithState.Ready(choices),
                        rendered = renderedToken,
                        onPick = { token, opt -> pickedToken = token; pickedOption = opt },
                        onConfirm = {},
                        onScope = { _, _ -> },
                        onAsk = {},
                        onRetryRead = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        val node = ui.onNodeWithText("bsnes")
        node.performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()

        val downTime = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(downEvent))
        ui.waitForIdle()
        assertNull("D-pad center down does not pick before release", pickedOption)

        val upEvent = KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(upEvent))
        ui.waitForIdle()

        assertSame("D-pad center release passes exact rendered token", renderedToken, pickedToken)
        assertEquals("D-pad center release picks focused option", option, pickedOption)
    }

    @Test
    fun controllerConfirm_whenCancelledOrMismatched_doesNotAct() {
        val option = RouteOption("route_snes9x", "Snes9x", current = false, fingerprint = "f1".repeat(32), recommended = true)
        val choices = syntheticChoices(listOf(option))

        var picked = false
        val renderedToken = Any()

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(theme.tight())
                ) {
                    PlayWithBody(
                        theme = theme,
                        state = LibraryPlayWithState.Ready(choices),
                        rendered = renderedToken,
                        onPick = { _, _ -> picked = true },
                        onConfirm = {},
                        onScope = { _, _ -> },
                        onAsk = {},
                        onRetryRead = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        val node = ui.onNodeWithText("Snes9x")
        node.performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()

        // Down arms the press
        val downTime = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(downEvent))
        ui.waitForIdle()

        // Up event carrying FLAG_CANCELED must be discarded
        val cancelledUp = KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A,
            0, 0, 0, 0, KeyEvent.FLAG_CANCELED)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(cancelledUp))
        ui.waitForIdle()

        assertFalse("Cancelled key up does not trigger pick", picked)

        // An un-armed key up (without preceding down) must also not act
        val unArmedUp = KeyEvent(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(unArmedUp))
        ui.waitForIdle()

        assertFalse("Un-armed key up does not trigger pick", picked)
    }

    @Test
    fun ownedPress_retiredOrLostWindowFocus_doesNotAct() {
        val occurrence = Any()
        var acted = false
        val press = OwnedPress(occurrence)
        press.action = { acted = true }

        // Host without window focus: act() must refuse
        val mockView = View(context)
        press.host = mockView
        assertFalse("Mock view has no window focus", mockView.hasWindowFocus())
        press.act()
        assertFalse("OwnedPress must not act when host view has no window focus", acted)

        // Generation invalidation on retire
        val initialGeneration = press.generation
        press.retire()
        assertNotEquals("Retire advances press generation", initialGeneration, press.generation)
        press.act(initialGeneration)
        assertFalse("Old generation cannot act after retire", acted)

        // Close permanently disables the press
        press.close()
        press.act()
        assertFalse("Closed press never acts", acted)

        // DialogPress without window focus returns null token
        val dialogPress = DialogPress { occurrence }
        dialogPress.began()
        dialogPress.host = mockView
        assertNull("DialogPress requires host window focus to return token", dialogPress.token(occurrence))
    }
}
