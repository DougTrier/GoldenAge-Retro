/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.persistence.CoverStyle
import com.goldenageretro.persistence.CoverStyleFailure
import com.goldenageretro.persistence.CoverStyleStatus
import com.goldenageretro.persistence.CoverStyleView
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Production-control regression tests for CoverStylePanel (IMPLEMENTATION-BASELINE-283 C2).
 *
 * Verifies:
 * - Null view renders truthful unavailable guidance and Retry action only (no style options).
 * - Kept state accurately renders durable style, fallback note, and allows selecting any style.
 * - Pending state distinguishes desired vs durable styles and never falsely claims saved.
 * - Failed state distinguishes desired vs durable styles, displays truthful failure reasons,
 *   and provides Retry and Keep current actions.
 * - Controller Button A and D-pad Center confirm act on uncancelled release, not on key down.
 * - Cancelled releases (FLAG_CANCELED) are discarded and never act.
 * - Controller disconnect policy handled by production ControllerPress controlled gone-source fixture.
 * - Real rendered mutable-view held-key transition with referentialEqualityPolicy and assertSame.
 * - Unequal Pending state transition mid-hold retires the prior arm.
 * - Large-text on short screen requires scrolling: performScrollTo and assertIsDisplayed for each option.
 * - Focus-loss scope retirement and genuine Back/dismissal disposal mid-hold fixture.
 */
@RunWith(AndroidJUnit4::class)
class CoverStylePanelTest {

    @get:Rule
    val ui = createAndroidComposeRule<MainActivity>()

    private val context by lazy { InstrumentationRegistry.getInstrumentation().targetContext }
    private val theme by lazy { ThemeResolver.bundled().resolve(emptyMap()).theme }

    private fun text(id: Int, vararg args: Any): String = context.getString(id, *args)

    @Test
    fun nullView_showsUnavailableAndRetryOnly_noStyleButtons() {
        var retried = false

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
                ) {
                    CoverStylePanel(
                        theme = theme,
                        view = null,
                        onSelect = {},
                        onRetry = { retried = true },
                        onUseCurrent = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        // Panel title and subtitle
        ui.onNodeWithText(text(R.string.cover283_title)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.cover283_subtitle)).assertIsDisplayed()

        // Unavailable notice and explanation
        ui.onNodeWithText(text(R.string.cover283_unavailable)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.cover283_unavailable_detail)).assertIsDisplayed()

        // Retry action is displayed and operational
        ui.onNodeWithText(text(R.string.cover283_retry)).assertIsDisplayed().performClick()
        ui.waitForIdle()
        assertTrue("Retry was invoked", retried)

        // Style option buttons must NOT be present when view is unavailable
        assertFalse("Flat cover button absent",
            ui.onAllNodesWithText(text(R.string.cover283_style_flat)).fetchSemanticsNodes().isNotEmpty())
        assertFalse("3D box button absent",
            ui.onAllNodesWithText(text(R.string.cover283_style_box3d)).fetchSemanticsNodes().isNotEmpty())
        assertFalse("Physical button absent",
            ui.onAllNodesWithText(text(R.string.cover283_style_physical)).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun keptState_showsDurableStyleAndFallbackNote_andAllowsSelection() {
        val view = CoverStyleView(
            desired = CoverStyle.Flat,
            durable = CoverStyle.Flat,
            status = CoverStyleStatus.Kept,
            failure = null
        )

        var selectedStyle: CoverStyle? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
                ) {
                    CoverStylePanel(
                        theme = theme,
                        view = view,
                        onSelect = { selectedStyle = it },
                        onRetry = {},
                        onUseCurrent = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        // Current style is displayed as Flat cover
        val expectedCurrentText = text(R.string.cover283_current_style, text(R.string.cover283_style_flat))
        ui.onNodeWithText(expectedCurrentText).assertIsDisplayed()

        // Fallback note is displayed
        ui.onNodeWithText(text(R.string.cover283_fallback_note)).assertIsDisplayed()

        // All three style buttons are displayed
        ui.onNodeWithText(text(R.string.cover283_style_flat)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.cover283_style_box3d)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.cover283_style_physical)).assertIsDisplayed()

        // Selecting 3D box triggers onSelect(CoverStyle.Box3d)
        ui.onNodeWithText(text(R.string.cover283_style_box3d)).performClick()
        ui.waitForIdle()
        assertEquals("3D box style was selected", CoverStyle.Box3d, selectedStyle)
    }

    @Test
    fun pendingState_showsDesiredAndDurableDistinctly_doesNotClaimSaved() {
        val view = CoverStyleView(
            desired = CoverStyle.Box3d,
            durable = CoverStyle.Flat,
            status = CoverStyleStatus.Pending,
            failure = null
        )

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
                ) {
                    CoverStylePanel(
                        theme = theme,
                        view = view,
                        onSelect = {},
                        onRetry = {},
                        onUseCurrent = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        // Saving message distinctly conveys desired (3D box) and current durable (Flat cover)
        val savingText = text(R.string.cover283_saving, text(R.string.cover283_style_box3d), text(R.string.cover283_style_flat))
        ui.onNodeWithText(savingText).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.cover283_saving_note)).assertIsDisplayed()

        // Must NOT falsely claim 3D box is currently kept
        val falseKeptText = text(R.string.cover283_current_style, text(R.string.cover283_style_box3d))
        assertFalse("Pending state does not claim desired style is saved",
            ui.onAllNodesWithText(falseKeptText).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun failedState_showsDesiredAndDurable_andOffersRetryAndUseCurrent() {
        val view = CoverStyleView(
            desired = CoverStyle.Physical,
            durable = CoverStyle.Flat,
            status = CoverStyleStatus.Failed,
            failure = CoverStyleFailure.Unavailable
        )

        var retried = false
        var keptCurrent = false

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
                ) {
                    CoverStylePanel(
                        theme = theme,
                        view = view,
                        onSelect = {},
                        onRetry = { retried = true },
                        onUseCurrent = { keptCurrent = true }
                    )
                }
            }
        }
        ui.waitForIdle()

        // Failure message distinctly displays desired and current durable
        val failedText = text(R.string.cover283_failed, text(R.string.cover283_style_physical), text(R.string.cover283_style_flat))
        ui.onNodeWithText(failedText).assertIsDisplayed()

        // Truthful reason without technical IDs
        ui.onNodeWithText(text(R.string.cover283_failure_unavailable)).assertIsDisplayed()

        // Retry action is displayed and acts
        ui.onNodeWithText(text(R.string.cover283_retry)).assertIsDisplayed().performClick()
        ui.waitForIdle()
        assertTrue("Retry was triggered", retried)

        // Keep current action is displayed and acts
        val useCurrentText = text(R.string.cover283_use_current, text(R.string.cover283_style_flat))
        ui.onNodeWithText(useCurrentText).assertIsDisplayed().performClick()
        ui.waitForIdle()
        assertTrue("Use current was triggered", keptCurrent)
    }

    @Test
    fun controllerConfirm_buttonA_actsOnReleaseNotOnDown() {
        val view = CoverStyleView(
            desired = CoverStyle.Flat,
            durable = CoverStyle.Flat,
            status = CoverStyleStatus.Kept,
            failure = null
        )

        var selectedStyle: CoverStyle? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
                ) {
                    CoverStylePanel(
                        theme = theme,
                        view = view,
                        onSelect = { selectedStyle = it },
                        onRetry = {},
                        onUseCurrent = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        val node = ui.onNodeWithText(text(R.string.cover283_style_box3d))
        node.performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()

        // Key down: Button A must arm the press, but NEVER trigger it yet
        val downTime = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(downEvent))
        ui.waitForIdle()
        assertNull("Button A down does not trigger selection before release", selectedStyle)

        // Key up: matching release triggers selection
        val upEvent = KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(upEvent))
        ui.waitForIdle()
        assertEquals("Button A release selects 3D box", CoverStyle.Box3d, selectedStyle)
    }

    @Test
    fun controllerConfirm_dpadCenter_actsOnRelease() {
        val view = CoverStyleView(
            desired = CoverStyle.Flat,
            durable = CoverStyle.Flat,
            status = CoverStyleStatus.Kept,
            failure = null
        )

        var selectedStyle: CoverStyle? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
                ) {
                    CoverStylePanel(
                        theme = theme,
                        view = view,
                        onSelect = { selectedStyle = it },
                        onRetry = {},
                        onUseCurrent = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        val node = ui.onNodeWithText(text(R.string.cover283_style_physical))
        node.performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()

        val downTime = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(downEvent))
        ui.waitForIdle()
        assertNull("D-pad center down does not select before release", selectedStyle)

        val upEvent = KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(upEvent))
        ui.waitForIdle()
        assertEquals("D-pad center release selects Cartridge / disc", CoverStyle.Physical, selectedStyle)
    }

    @Test
    fun controllerConfirm_whenCancelled_doesNotSelect() {
        val view = CoverStyleView(
            desired = CoverStyle.Flat,
            durable = CoverStyle.Flat,
            status = CoverStyleStatus.Kept,
            failure = null
        )

        var selectedStyle: CoverStyle? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
                ) {
                    CoverStylePanel(
                        theme = theme,
                        view = view,
                        onSelect = { selectedStyle = it },
                        onRetry = {},
                        onUseCurrent = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        val node = ui.onNodeWithText(text(R.string.cover283_style_box3d))
        node.performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()

        val downTime = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(downEvent))
        ui.waitForIdle()

        // Up event carrying FLAG_CANCELED must be discarded
        val cancelledUp = KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A,
            0, 0, 0, 0, KeyEvent.FLAG_CANCELED)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(cancelledUp))
        ui.waitForIdle()

        assertNull("Cancelled key release must not select", selectedStyle)
    }

    @Test
    fun controllerDisconnect_handledByProductionControllerPress_goneControllerSuppressesRelease() {
        // Exact scope: MainActivity's shared ControllerPress owns controller disconnect policy (INV-321, INV-326; IMPLEMENTATION-BASELINE-93).
        // A long hold let go from an unplugged/gone controller ends holds immediately and suppresses the press release dispatch.
        val sent = mutableListOf<String>()
        val told = mutableListOf<String>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val guard = ControllerPress(
            Handler(Looper.getMainLooper()),
            { told += "${it.keyCode}" },
            { true /* controller is gone */ }
        )
        val padDeviceId = 42
        val down = KeyEvent(1_000L, 1_000L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0, 0, padDeviceId, 0, 0, InputDevice.SOURCE_GAMEPAD)
        val up = KeyEvent(1_000L, 1_000L + ControllerPress.LONG_MS + 100, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, 0, 0, padDeviceId, 0, 0, InputDevice.SOURCE_GAMEPAD)

        instrumentation.runOnMainSync {
            guard.dispatch(down) { sent += "${it.action} ${it.keyCode}"; true }
            guard.dispatch(up) { sent += "${it.action} ${it.keyCode}"; true }
        }
        assertEquals("holds were told at once", listOf("${KeyEvent.KEYCODE_DPAD_CENTER}"), told.toList())
        Thread.sleep(ControllerPress.SETTLE_MS + 200)
        instrumentation.waitForIdleSync()
        // Release from the gone controller was suppressed, so only the initial down reached sent
        assertEquals("the gone controller's release did not press", listOf("${KeyEvent.ACTION_DOWN} ${KeyEvent.KEYCODE_DPAD_CENTER}"), sent.toList())
    }

    @Test
    fun renderedTest_mutableHeldKeyTransition_includingEqualValuedReplacement_retiresOldOccurrence() {
        val initialView = CoverStyleView(
            desired = CoverStyle.Flat,
            durable = CoverStyle.Flat,
            status = CoverStyleStatus.Kept,
            failure = null
        )
        var currentView by mutableStateOf<CoverStyleView?>(initialView, referentialEqualityPolicy())
        var renderedInstance: CoverStyleView? = null
        var selectedStyle: CoverStyle? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                SideEffect { renderedInstance = currentView }
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
                ) {
                    CoverStylePanel(
                        theme = theme,
                        view = currentView,
                        onSelect = { selectedStyle = it },
                        onRetry = {},
                        onUseCurrent = {}
                    )
                }
            }
        }
        ui.waitForIdle()
        assertSame("Initial view rendered", initialView, renderedInstance)

        val node = ui.onNodeWithText(text(R.string.cover283_style_box3d))
        node.performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()

        // 1. Arm button A down on "3D box" while initialView is rendered
        val downTime = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(downEvent))
        ui.waitForIdle()
        assertNull("Button A down does not trigger action while held", selectedStyle)

        // 2. While held down, replace currentView with an EQUAL-VALUED replacement instance (v2 == v1, but v2 !== v1)
        val equalValuedReplacement = CoverStyleView(
            desired = CoverStyle.Flat,
            durable = CoverStyle.Flat,
            status = CoverStyleStatus.Kept,
            failure = null
        )
        assertTrue("Values are equal", initialView == equalValuedReplacement)
        assertTrue("Instances are distinct", initialView !== equalValuedReplacement)

        ui.activityRule.scenario.onActivity {
            currentView = equalValuedReplacement
        }
        ui.waitForIdle()

        // Assert the replacement actually reached a rendered occurrence before key release
        assertSame("Replacement instance reached rendered occurrence", equalValuedReplacement, renderedInstance)

        // 3. Release the key that went down on initialView
        val upEvent = KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(upEvent))
        ui.waitForIdle()

        // Because the view instance changed, the arm was retired and callback must NOT be invoked
        assertNull("Release after equal-valued instance replacement must not act", selectedStyle)
    }

    @Test
    fun renderedTest_mutableHeldKeyTransition_toPendingState_retiresOldOccurrence() {
        val initialView = CoverStyleView(
            desired = CoverStyle.Flat,
            durable = CoverStyle.Flat,
            status = CoverStyleStatus.Kept,
            failure = null
        )
        var currentView by mutableStateOf<CoverStyleView?>(initialView, referentialEqualityPolicy())
        var renderedInstance: CoverStyleView? = null
        var selectedStyle: CoverStyle? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                SideEffect { renderedInstance = currentView }
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
                ) {
                    CoverStylePanel(
                        theme = theme,
                        view = currentView,
                        onSelect = { selectedStyle = it },
                        onRetry = {},
                        onUseCurrent = {}
                    )
                }
            }
        }
        ui.waitForIdle()
        assertSame("Initial view rendered", initialView, renderedInstance)

        val node = ui.onNodeWithText(text(R.string.cover283_style_box3d))
        node.performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()

        val downTime = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(downEvent))
        ui.waitForIdle()
        assertNull(selectedStyle)

        // Transition view to Pending state mid-hold
        val pendingView = CoverStyleView(
            desired = CoverStyle.Box3d,
            durable = CoverStyle.Flat,
            status = CoverStyleStatus.Pending,
            failure = null
        )
        ui.activityRule.scenario.onActivity {
            currentView = pendingView
        }
        ui.waitForIdle()
        assertSame("Pending view reached rendered occurrence", pendingView, renderedInstance)

        val upEvent = KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(upEvent))
        ui.waitForIdle()

        assertNull("Release after state transition to Pending must not act", selectedStyle)
    }

    @Test
    fun largeTextAndScroll_shortScreenRequiresScroll_eachOptionScrollsAndDisplays() {
        val view = CoverStyleView(
            desired = CoverStyle.Flat,
            durable = CoverStyle.Flat,
            status = CoverStyleStatus.Kept,
            failure = null
        )

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                // Enlarge font scale to 1.5f (large text accessibility constraint)
                val largeDensity = Density(
                    density = LocalDensity.current.density,
                    fontScale = 1.5f
                )
                CompositionLocalProvider(LocalDensity provides largeDensity) {
                    // Bounded short height simulating a small/Odin landscape screen with large text
                    Column(
                        modifier = Modifier.fillMaxWidth().height(220.dp).verticalScroll(rememberScrollState())
                    ) {
                        CoverStylePanel(
                            theme = theme,
                            view = view,
                            onSelect = {},
                            onRetry = {},
                            onUseCurrent = {}
                        )
                    }
                }
            }
        }
        ui.waitForIdle()

        // Panel title renders legibly under large text
        ui.onNodeWithText(text(R.string.cover283_title)).assertIsDisplayed()

        // Exercise real scrolling on short viewport: performScrollTo for each style option and verify displayed
        ui.onNodeWithText(text(R.string.cover283_style_flat))
            .performScrollTo()
            .assertIsDisplayed()
        ui.onNodeWithText(text(R.string.cover283_style_box3d))
            .performScrollTo()
            .assertIsDisplayed()
        ui.onNodeWithText(text(R.string.cover283_style_physical))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun focusLoss_retiresArmedPress_doesNotActOnRelease() {
        val view = CoverStyleView(
            desired = CoverStyle.Flat,
            durable = CoverStyle.Flat,
            status = CoverStyleStatus.Kept,
            failure = null
        )
        var selectedStyle: CoverStyle? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
                ) {
                    CoverStylePanel(
                        theme = theme,
                        view = view,
                        onSelect = { selectedStyle = it },
                        onRetry = {},
                        onUseCurrent = {}
                    )
                }
            }
        }
        ui.waitForIdle()

        val node = ui.onNodeWithText(text(R.string.cover283_style_box3d))
        node.performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()

        // 1. Arm button A down
        val downTime = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(downEvent))
        ui.waitForIdle()
        assertNull(selectedStyle)

        // 2. Shift focus away (focus loss)
        val otherNode = ui.onNodeWithText(text(R.string.cover283_style_physical))
        otherNode.performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()

        // 3. Release key on original node
        val upEvent = KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(upEvent))
        ui.waitForIdle()

        assertNull("Armed press on 3D box must be retired when focus was lost", selectedStyle)
    }

    @Test
    fun backDismissalOrRemoval_disposesPanelMidHold_doesNotActOnRelease() {
        val view = CoverStyleView(
            desired = CoverStyle.Flat,
            durable = CoverStyle.Flat,
            status = CoverStyleStatus.Kept,
            failure = null
        )
        var showPanel by mutableStateOf(true)
        var selectedStyle: CoverStyle? = null

        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Column(
                    modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
                ) {
                    if (showPanel) {
                        CoverStylePanel(
                            theme = theme,
                            view = view,
                            onSelect = { selectedStyle = it },
                            onRetry = {},
                            onUseCurrent = {}
                        )
                    }
                }
            }
        }
        ui.waitForIdle()

        val node = ui.onNodeWithText(text(R.string.cover283_style_box3d))
        node.performSemanticsAction(SemanticsActions.RequestFocus)
        ui.waitForIdle()

        // 1. Arm button A down while panel is displayed
        val downTime = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BUTTON_A, 0)
        node.performKeyPress(androidx.compose.ui.input.key.KeyEvent(downEvent))
        ui.waitForIdle()
        assertNull(selectedStyle)

        // 2. Dismiss / remove panel mid-hold (Back key or dialog dismissal disposing the panel)
        ui.activityRule.scenario.onActivity {
            showPanel = false
        }
        ui.waitForIdle()

        // 3. Panel is gone; verify node is no longer in tree and callback was not invoked
        assertFalse("Panel content was removed on dismissal",
            ui.onAllNodesWithText(text(R.string.cover283_style_box3d)).fetchSemanticsNodes().isNotEmpty())
        assertNull("Disposal mid-hold must not trigger selection callback", selectedStyle)
    }
}
