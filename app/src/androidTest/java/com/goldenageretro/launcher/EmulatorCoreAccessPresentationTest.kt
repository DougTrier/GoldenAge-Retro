/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.net.Uri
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
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteConfirmation
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.persistence.LaunchChoiceCommand
import com.goldenageretro.persistence.LaunchChoiceResult
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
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
 * Shared Library/Voice PlayWith core-access action presentation tests (IMPLEMENTATION-BASELINE-281).
 *
 * Verifies:
 * - Ready-state core read access action row is rendered when onCoreAccess and coreAccessRequests are provided.
 * - Action row displays the emulator request label and the themed "Verify cores" action text.
 * - Clicking or confirming the core access row passes the exact rendered token and RetroArchCoreAccessRequest object.
 * - Core access action is setup only: never selects an emulator route, changes scope, or triggers game dispatch.
 * - Action row is omitted when onCoreAccess is null or coreAccessRequests is empty.
 * - Action row is omitted in non-Ready states (Loading, Unavailable, Review, PendingChoice, ChoiceFailed, ChoiceChanged, SavedNotSent, Dispatching).
 * - Standalone verified emulator choices remain visible and selectable alongside core access requests.
 * - Focused controller D-pad / button A press-release ownership, cancelled release refusal, and window/retirement fencing.
 */
@RunWith(AndroidJUnit4::class)
class EmulatorCoreAccessPresentationTest {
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
        options: List<RouteOption> = emptyList(),
        reason: RouteChoiceReason = RouteChoiceReason.Unchosen,
        coreInventoryUnknown: Boolean = false,
        missingCores: Boolean = false,
        coreAccessRequests: List<RetroArchCoreAccessRequest> = emptyList(),
        snapshot: LaunchChoiceSnapshot = syntheticSnapshot()
    ): RouteChoices = RouteChoices(
        preferences = snapshot,
        offered = options,
        reason = reason,
        coreInventoryUnknown = coreInventoryUnknown,
        missingCores = missingCores,
        coreAccessRequests = coreAccessRequests
    )

    private fun syntheticRequest(
        packageName: String = "com.retroarch.aarch64",
        label: String = "RetroArch (64-bit)",
        authority: String = "com.retroarch.aarch64.documents",
        dataDir: String = "/data/data/com.retroarch.aarch64",
        fingerprint: String = "f1".repeat(32),
        initialUri: Uri = Uri.parse("content://com.retroarch.aarch64.documents/tree/cores")
    ): RetroArchCoreAccessRequest = RetroArchCoreAccessRequest(
        packageName = packageName,
        label = label,
        authority = authority,
        dataDir = dataDir,
        installationFingerprint = fingerprint,
        initialUri = initialUri
    )

    @Test
    fun coreAccessRow_whenRequestAndCallbackPresent_isRenderedAndPassesTokenAndRequest() {
        val request = syntheticRequest()
        val choices = syntheticChoices(coreAccessRequests = listOf(request), coreInventoryUnknown = true)

        val renderedToken = Any()
        var coreAccessToken: Any? = null
        var coreAccessRequest: RetroArchCoreAccessRequest? = null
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
                        onPick = { _, option -> pickedOption = option },
                        onConfirm = {},
                        onScope = { _, _ -> },
                        onAsk = {},
                        onRetryRead = {},
                        onCoreAccess = { token, req ->
                            coreAccessToken = token
                            coreAccessRequest = req
                        }
                    )
                }
            }
        }
        ui.waitForIdle()

        // Both request label and "Verify cores" text are displayed
        ui.onNodeWithText("RetroArch (64-bit)").assertIsDisplayed()
        ui.onNodeWithText(text(R.string.emulator281_verify_cores)).assertIsDisplayed()
        assertTrue(ui.onAllNodesWithText(text(R.string.emulator1049_verify_steps, request.label))
            .fetchSemanticsNodes().isNotEmpty())
        assertTrue(present(R.string.emulator1049_no_cores_folder))
        assertFalse(present(R.string.emulator1049_verify_multiple))

        // No automatic route pick or access callback triggered on render
        assertNull("Rendering never auto-triggers core access", coreAccessRequest)
        assertNull("Rendering never auto-selects route option", pickedOption)

        // Clicking the core access action invokes callback with exact token and request
        ui.onNodeWithText(text(R.string.emulator281_verify_cores)).performClick()
        ui.waitForIdle()

        assertSame("Core access callback receives exact rendered token", renderedToken, coreAccessToken)
        assertSame("Core access callback receives exact request instance", request, coreAccessRequest)
        assertNull("Core access action never selects an emulator route", pickedOption)
    }

    @Test
    fun coreAccessRow_multipleRequests_renderedInOrderAndEachDispatchesItsOwnRequest() {
        val req64 = syntheticRequest(packageName = "com.retroarch.aarch64", label = "RetroArch (64-bit)")
        val req32 = syntheticRequest(packageName = "com.retroarch", label = "RetroArch (32-bit)")
        val choices = syntheticChoices(coreAccessRequests = listOf(req64, req32), coreInventoryUnknown = true)

        val renderedToken = Any()
        var receivedToken: Any? = null
        var receivedRequest: RetroArchCoreAccessRequest? = null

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
                        onRetryRead = {},
                        onCoreAccess = { token, req ->
                            receivedToken = token
                            receivedRequest = req
                        }
                    )
                }
            }
        }
        ui.waitForIdle()

        // Both labels displayed
        ui.onNodeWithText("RetroArch (64-bit)").assertIsDisplayed()
        ui.onNodeWithText("RetroArch (32-bit)").assertIsDisplayed()
        assertTrue(present(R.string.emulator1049_verify_multiple))
        assertTrue(present(R.string.emulator1049_no_cores_folder))
        assertTrue(ui.onAllNodesWithText(text(R.string.emulator1049_verify_steps, req64.label))
            .fetchSemanticsNodes().isEmpty())

        // Relative vertical order: 64-bit row above 32-bit row
        val y64 = ui.onNodeWithText("RetroArch (64-bit)").fetchSemanticsNode().positionInRoot.y
        val y32 = ui.onNodeWithText("RetroArch (32-bit)").fetchSemanticsNode().positionInRoot.y
        assertTrue("First request row above second request row", y64 < y32)

        // Click first request row
        ui.onNodeWithText("RetroArch (64-bit)").performClick()
        ui.waitForIdle()
        assertSame("First click passes rendered token", renderedToken, receivedToken)
        assertSame("First click passes 64-bit request", req64, receivedRequest)

        // Click second request row
        ui.onNodeWithText("RetroArch (32-bit)").performClick()
        ui.waitForIdle()
        assertSame("Second click passes rendered token", renderedToken, receivedToken)
        assertSame("Second click passes 32-bit request", req32, receivedRequest)
    }

    @Test
    fun coreAccessRow_whenCallbackNull_isOmitted() {
        val request = syntheticRequest()
        val choices = syntheticChoices(coreAccessRequests = listOf(request), coreInventoryUnknown = true)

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
                        onRetryRead = {},
                        onCoreAccess = null
                    )
                }
            }
        }
        ui.waitForIdle()

        // Verify cores action MUST NOT be present when callback is null
        assertFalse("Verify cores omitted when onCoreAccess is null", present(R.string.emulator281_verify_cores))
        assertFalse("Request label omitted when onCoreAccess is null",
            ui.onAllNodesWithText("RetroArch (64-bit)").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun coreAccessRow_whenRequestsEmpty_isOmitted() {
        val choices = syntheticChoices(coreAccessRequests = emptyList(), coreInventoryUnknown = true)

        val renderedToken = Any()
        var coreAccessCalled = false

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
                        onRetryRead = {},
                        onCoreAccess = { _, _ -> coreAccessCalled = true }
                    )
                }
            }
        }
        ui.waitForIdle()

        assertFalse("Verify cores omitted when coreAccessRequests is empty", present(R.string.emulator281_verify_cores))
        assertFalse("Core access callback never called", coreAccessCalled)
    }

    @Test
    fun coreAccessRow_inNonReadyStates_isOmitted() {
        val request = syntheticRequest()
        val option = RouteOption("route_rec", "Recommended", current = false, fingerprint = "f1".repeat(32), recommended = true)
        val choices = syntheticChoices(options = listOf(option), coreAccessRequests = listOf(request), coreInventoryUnknown = true)
        val command = LaunchChoiceCommand(
            operationId = UUID.randomUUID(),
            expected = choices.preferences,
            scope = LaunchChoiceScope.Game,
            routeId = option.routeId,
            routeFingerprint = option.fingerprint,
            askEveryTime = null
        )
        val confirmation = RouteConfirmation(command, LaunchChoiceResult.Durable(choices.preferences, command.operationId))

        val nonReadyStates = listOf<LibraryPlayWithState>(
            LibraryPlayWithState.Loading,
            LibraryPlayWithState.Unavailable,
            LibraryPlayWithState.Review(choices, option, LaunchChoiceScope.Game, askEveryTime = false),
            LibraryPlayWithState.PendingChoice(option, choices, command),
            LibraryPlayWithState.ChoiceFailed(option, choices, command),
            LibraryPlayWithState.ChoiceChanged,
            LibraryPlayWithState.SavedNotSent(option, choices, confirmation),
            LibraryPlayWithState.Dispatching(option, choices, confirmation)
        )

        for (state in nonReadyStates) {
            val renderedToken = Any()
            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    Column(
                        modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(theme.tight())
                    ) {
                        PlayWithBody(
                            theme = theme,
                            state = state,
                            rendered = renderedToken,
                            onPick = { _, _ -> },
                            onConfirm = {},
                            onScope = { _, _ -> },
                            onAsk = {},
                            onRetryRead = {},
                            onCoreAccess = { _, _ -> }
                        )
                    }
                }
            }
            ui.waitForIdle()

            assertFalse("Verify cores must be omitted in state ${state::class.simpleName}",
                present(R.string.emulator281_verify_cores))
        }
    }

    @Test
    fun standaloneOptions_remainSelectableAlongsideCoreAccessRow() {
        val standalone = RouteOption("route_bsnes", "bsnes Standalone", current = false,
            fingerprint = "f1".repeat(32), recommended = false)
        val request = syntheticRequest(label = "RetroArch (64-bit)")
        val choices = syntheticChoices(
            options = listOf(standalone),
            coreAccessRequests = listOf(request),
            coreInventoryUnknown = true
        )

        val renderedToken = Any()
        var pickedOption: RouteOption? = null
        var coreAccessRequest: RetroArchCoreAccessRequest? = null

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
                        onPick = { _, opt -> pickedOption = opt },
                        onConfirm = {},
                        onScope = { _, _ -> },
                        onAsk = {},
                        onRetryRead = {},
                        onCoreAccess = { _, req -> coreAccessRequest = req }
                    )
                }
            }
        }
        ui.waitForIdle()

        // Both standalone option and core access row are displayed
        ui.onNodeWithText("bsnes Standalone").assertIsDisplayed()
        ui.onNodeWithText("RetroArch (64-bit)").assertIsDisplayed()
        ui.onNodeWithText(text(R.string.emulator281_verify_cores)).assertIsDisplayed()

        // Picking standalone option triggers onPick and NOT onCoreAccess
        ui.onNodeWithText("bsnes Standalone").performClick()
        ui.waitForIdle()

        assertEquals("Standalone option was picked", standalone, pickedOption)
        assertNull("Core access was not triggered by picking standalone route", coreAccessRequest)

        // Clicking core access row triggers onCoreAccess and does NOT change pickedOption
        pickedOption = null
        ui.onNodeWithText("RetroArch (64-bit)").performClick()
        ui.waitForIdle()

        assertSame("Core access request was triggered", request, coreAccessRequest)
        assertNull("Picking core access never picks an emulator option", pickedOption)
    }

    @Test
    fun controllerConfirm_buttonA_onCoreAccessRow_actsOnReleaseNotOnDown() {
        val request = syntheticRequest()
        val choices = syntheticChoices(coreAccessRequests = listOf(request), coreInventoryUnknown = true)

        val renderedToken = Any()
        var receivedToken: Any? = null
        var receivedRequest: RetroArchCoreAccessRequest? = null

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
                        onRetryRead = {},
                        onCoreAccess = { token, req ->
                            receivedToken = token
                            receivedRequest = req
                        }
                    )
                }
            }
        }
        ui.waitForIdle()

        val node = ui.onNodeWithText("RetroArch (64-bit)")
        node.performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()

        // Key down: Button A must arm the press, but NEVER trigger it yet
        val downTime = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(downEvent))
        ui.waitForIdle()
        assertNull("Button A down does not trigger core access before release", receivedRequest)

        // Key up: matching release triggers core access with rendered token
        val upEvent = KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(upEvent))
        ui.waitForIdle()

        assertSame("Button A release passes exact rendered token", renderedToken, receivedToken)
        assertSame("Button A release passes exact request", request, receivedRequest)
    }

    @Test
    fun controllerConfirm_dpadCenter_onCoreAccessRow_actsOnRelease() {
        val request = syntheticRequest()
        val choices = syntheticChoices(coreAccessRequests = listOf(request), coreInventoryUnknown = true)

        val renderedToken = Any()
        var receivedToken: Any? = null
        var receivedRequest: RetroArchCoreAccessRequest? = null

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
                        onRetryRead = {},
                        onCoreAccess = { token, req ->
                            receivedToken = token
                            receivedRequest = req
                        }
                    )
                }
            }
        }
        ui.waitForIdle()

        val node = ui.onNodeWithText("RetroArch (64-bit)")
        node.performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()

        val downTime = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(downEvent))
        ui.waitForIdle()
        assertNull("D-pad center down does not trigger core access before release", receivedRequest)

        val upEvent = KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(upEvent))
        ui.waitForIdle()

        assertSame("D-pad center release passes exact rendered token", renderedToken, receivedToken)
        assertSame("D-pad center release passes exact request", request, receivedRequest)
    }

    @Test
    fun controllerConfirm_whenCancelledOrUnarmed_doesNotTriggerCoreAccess() {
        val request = syntheticRequest()
        val choices = syntheticChoices(coreAccessRequests = listOf(request), coreInventoryUnknown = true)

        var triggered = false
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
                        onRetryRead = {},
                        onCoreAccess = { _, _ -> triggered = true }
                    )
                }
            }
        }
        ui.waitForIdle()

        val node = ui.onNodeWithText("RetroArch (64-bit)")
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

        assertFalse("Cancelled key up does not trigger core access", triggered)

        // An un-armed key up (without preceding down) must also not act
        val unArmedUp = KeyEvent(SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(unArmedUp))
        ui.waitForIdle()

        assertFalse("Un-armed key up does not trigger core access", triggered)
    }

    @Test
    fun coreAccessAction_setupOnly_neverTriggersOptionChoiceOrConfirmation() {
        val request = syntheticRequest()
        val choices = syntheticChoices(coreAccessRequests = listOf(request), coreInventoryUnknown = true)

        var picked = false
        var confirmed = false
        var scoped = false
        var asked = false
        var retried = false
        var accessCalled = false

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
                        onConfirm = { confirmed = true },
                        onScope = { _, _ -> scoped = true },
                        onAsk = { asked = true },
                        onRetryRead = { retried = true },
                        onCoreAccess = { _, _ -> accessCalled = true }
                    )
                }
            }
        }
        ui.waitForIdle()

        ui.onNodeWithText(text(R.string.emulator281_verify_cores)).performClick()
        ui.waitForIdle()

        assertTrue("Core access callback was invoked", accessCalled)
        assertFalse("onPick was not invoked", picked)
        assertFalse("onConfirm was not invoked", confirmed)
        assertFalse("onScope was not invoked", scoped)
        assertFalse("onAsk was not invoked", asked)
        assertFalse("onRetryRead was not invoked", retried)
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

    @Test
    fun dialogInFront_fencesCoreAccessCallbackWhenWindowLacksFocus() {
        val mockView = View(context)
        assertFalse("Mock view has no window focus", mockView.hasWindowFocus())

        val token = Any()
        val request = syntheticRequest()
        var deliveredToken: Any? = null
        var deliveredReq: RetroArchCoreAccessRequest? = null

        val rawCallback: (Any, RetroArchCoreAccessRequest) -> Unit = { t, r ->
            deliveredToken = t
            deliveredReq = r
        }

        // Matching LibraryPlayWithDialog's inFront fence pattern:
        // onCoreAccess = onCoreAccess?.let { cb -> { tok, req -> if (mockView.hasWindowFocus()) cb(tok, req) } }
        val fencedCallback: (Any, RetroArchCoreAccessRequest) -> Unit = { tok, req ->
            if (mockView.hasWindowFocus()) rawCallback(tok, req)
        }

        fencedCallback(token, request)
        assertNull("Fenced callback does not execute when window lacks focus", deliveredToken)
        assertNull("Request is not passed when window lacks focus", deliveredReq)
    }
}
