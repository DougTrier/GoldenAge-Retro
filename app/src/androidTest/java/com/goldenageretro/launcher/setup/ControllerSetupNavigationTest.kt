/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import android.net.Uri
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.hardware.ControllerMatch
import com.goldenageretro.hardware.DetectedController
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.assertWholeLabel
import com.goldenageretro.launcher.controls.ControllerPad
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.controls.MappingOrigin
import com.goldenageretro.launcher.controls.SafInspectResult
import com.goldenageretro.launcher.update.ControllerLayoutChoice
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Back dispatch, setup frame and pre-launch dialog. No emulator, folder picker or write needed. */
@RunWith(AndroidJUnit4::class)
class ControllerSetupNavigationTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val emulator = EmulatorMappingProfiles.TIER_1_SPECS.first().label
    private val events = mutableListOf<String>()

    private val pad = DetectedController(
        id = 1, name = "Odin Controller", vendorId = 1, productId = 2, descriptor = "first",
        isGamepad = true, isExternal = false, hasAnalogTriggers = true, hasFaceButtons = true, hasStickAxes = true,
    )
    private val detected = ControllerMatch(pad, emptyList(), true, null)
    private val controller = mutableStateOf<SetupController?>(null)
    private val target = mutableStateOf(EmulatorMappingProfiles.ALL_SPECS.first { it.id == "retroarch" })
    private val conflict = mutableStateOf<PendingConflictState?>(null)

    @Test fun discoveryDistinguishesCheckingFromMissingAndStillOffersPpssppPlayerOne() {
        showControls()
        whole(context.getString(R.string.device_setup_controller_checking))
        ui.onNodeWithText(context.getString(R.string.device_setup_no_controller)).assertDoesNotExist()
        ui.onNodeWithText(context.getString(R.string.device_setup_connect, target.value.label)).assertDoesNotExist()
        ui.runOnIdle { controller.value = SetupController(null) }
        whole(context.getString(R.string.device_setup_no_controller))
        ui.onNodeWithText(context.getString(R.string.device_setup_controller)).assertDoesNotExist()
        ui.onNodeWithText(context.getString(R.string.device_setup_active_controller)).assertDoesNotExist()
        ui.runOnIdle { target.value = EmulatorMappingProfiles.ALL_SPECS.first { it.id == "ppsspp" } }
        whole(context.getString(R.string.device_setup_controller_player_one))
        ui.onNodeWithText(context.getString(R.string.device_setup_connect, target.value.label))
            .performScrollTo().assertIsDisplayed().performClick()
        ui.runOnIdle {
            assertEquals(listOf("ppsspp"), events)
            controller.value = SetupController(detected)
        }
        whole(pad.name)
        ui.onNodeWithText(context.getString(R.string.device_setup_controller_player_one)).assertDoesNotExist()
        ui.onNodeWithText(context.getString(R.string.device_setup_xbox)).assertHasClickAction()
        whole(context.getString(R.string.device_setup_layout_help))
    }

    @Test fun finishingAPickerAfterDiscoveryChangedDoesNotSkipTheReplacementRow() {
        fun install(id: String, at: Long) =
            SetupProfileTarget(EmulatorMappingProfiles.ALL_SPECS.single { it.id == id }, at)
        val psp = install("ppsspp", 10L)
        val flycast = install("flycast", 10L)
        val handled = listOf(psp.identity)
        // The same result must advance correctly whether cancellation or rediscovery finishes first.
        assertEquals(1, nextSetupProfile(listOf(psp, flycast), handled))
        assertEquals(0, nextSetupProfile(listOf(flycast), handled))
        assertEquals(0, nextSetupProfile(listOf(flycast, psp), handled))
        assertEquals(0, nextSetupProfile(listOf(psp.copy(installedAt = 11L), flycast), handled))
        assertEquals(2, nextSetupProfile(listOf(psp, flycast), handled + flycast.identity))
    }

    @Test fun theReviewedInstallationMustStillExistAndCannotBeReplaced() {
        val store = DeviceSetupStore(context)
        val spec = target.value.copy(packageName = context.packageName)
        val installedAt = store.firstInstallTime(spec.packageName)
        val original = SetupProfileTarget(spec, installedAt)
        original.requireInstalled(store)
        assertThrows(IllegalArgumentException::class.java) { original.copy(installedAt = 0L) }
        assertThrows(DeviceSetupStore.InstallationChanged::class.java) {
            original.copy(installedAt = installedAt + 1).requireInstalled(store)
        }
        assertThrows(DeviceSetupStore.InstallationChanged::class.java) {
            original.copy(spec = spec.copy(packageName = "invalid.missing.installation")).requireInstalled(store)
        }
    }

    @Test fun reviewShowsOnlyTheCapturedControllerAndLayoutAndRejectsSwaps() {
        val spec = target.value
        val state = PendingConflictState(
            SetupProfileTarget(spec, 1L), Uri.EMPTY,
            SafInspectResult(true, MappingOrigin.USER_CUSTOMIZED, "", 0L, "", null),
            0, spec, pad, ControllerFaceLayout.NINTENDO, null,
        )
        val other = detected.copy(controller = pad.copy(id = 2, name = "Other", descriptor = "second"))
        conflict.value = state
        controller.value = SetupController(other)
        showControls()
        whole(pad.name)
        ui.onNodeWithText(other.controller.name).assertDoesNotExist()
        val label = context.getString(R.string.device_setup_nintendo)
        whole(label)
        ui.onNodeWithText(label).assertHasNoClickAction()
        ui.onNodeWithText(context.getString(R.string.device_setup_xbox)).assertDoesNotExist()
        ui.onNodeWithText(context.getString(R.string.device_setup_layout_help)).assertDoesNotExist()
        ui.onNodeWithText(context.getString(R.string.device_setup_add_profile)).assertHasClickAction()
        ui.onNodeWithText(context.getString(R.string.device_setup_replace_profile)).assertHasClickAction()
        state.requireController(ControllerLayoutChoice(state.layout, detected))
        for (wrong in listOf(ControllerLayoutChoice(state.layout, other),
            ControllerLayoutChoice(state.layout, null), ControllerLayoutChoice(ControllerFaceLayout.XBOX, detected))) {
            val failure = assertThrows(ControllerPad.Unavailable::class.java) { state.requireController(wrong) }
            assertEquals(R.string.device_setup_controller_changed, failure.guidance)
        }
        press(R.string.device_setup_keep_profile)
        ui.runOnIdle { assertEquals(listOf("keep"), events) }
    }

    private fun showControls() {
        ui.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                Box(Modifier.requiredSize(320.dp, 240.dp)) {
                    DeviceSetupFrame(theme, WizardStep.CONTROLS, "", onJumpStep = {},
                        onKeepControls = if (conflict.value != null) ({ events += "keep" }) else null,
                    ) { body ->
                        ControlsStepView(
                            theme, controller.value, ControllerFaceLayout.XBOX, layoutConfirmed = false,
                            targets = listOf(target.value), outdatedMappedCount = 0, profileNote = "",
                            targetIndex = 0, conflict = conflict.value, onToggleLayout = { events += "toggle" },
                            onReapplyOutdated = { events += "update" }, onConnectCurrent = { events += it.id },
                            onSkipCurrent = {}, onResolveConflict = { _, _ -> events += "write" },
                            onCancelConflict = { events += "keep" }, onBack = {}, onNext = {}, modifier = body,
                        )
                    }
                }
            }
        }
    }

    private fun whole(label: String) {
        ui.onNodeWithText(label, useUnmergedTree = true).performScrollTo().assertIsDisplayed().assertWholeLabel(label)
    }

    @Test fun backWaitsForSavingThenKeepsCustomControlsBeforeLeavingTheStep() {
        val busy = mutableStateOf(false)
        val conflict = mutableStateOf(true)
        val keep = { events += "keep"; conflict.value = false }
        val working = context.getString(R.string.device_setup_working)
        val previous = context.getString(R.string.device_setup_completed_step,
            context.getString(R.string.apps_cat_emulators))
        val back = ui.activity.onBackPressedDispatcher
        ui.setContent {
            BackHandler { events += "left setup" }
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                Box(Modifier.requiredSize(320.dp, 240.dp)) {
                    DeviceSetupFrame(
                        theme, WizardStep.CONTROLS, if (busy.value) working else "",
                        onJumpStep = { events += it.name }, mappingBusy = busy.value,
                        onKeepControls = if (conflict.value) keep else null,
                    ) { body ->
                        Column(body) {
                            PlatformLayoutToggleButton(theme, ControllerFaceLayout.XBOX) { events += "toggle" }
                        }
                    }
                }
            }
        }
        ui.onNodeWithText(previous).assertHasNoClickAction()
        ui.runOnIdle { busy.value = true }
        assertBusy(working)
        ui.runOnIdle {
            back.onBackPressed()
            assertEquals(emptyList<String>(), events)
            busy.value = false
        }
        ui.onNodeWithText(previous).assertHasNoClickAction()
        ui.runOnIdle { back.onBackPressed() }
        ui.onNodeWithText(previous).assertHasClickAction()
        ui.runOnIdle {
            back.onBackPressed()
            assertEquals(listOf("keep", WizardStep.EMULATORS.name), events)
        }
    }

    @Test fun firstLaunchReplacesActionsWithAnAnnouncedStatusWhileSaving() {
        val busy = mutableStateOf(false)
        val controller = context.getString(R.string.device_setup_controller)
        ui.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                FirstLaunchMappingOfferDialog(
                    theme, emulator, controller, applying = busy.value,
                    onCancel = { events += "cancel" },
                    onSetupAndPlay = { events += "apply"; busy.value = true },
                    onLaunchWithoutSetup = { events += "skip" }, onDontAskAgain = { events += "stop" },
                )
            }
        }
        ui.onNodeWithText(context.getString(R.string.controller_prompt_skip)).assertHasClickAction()
        ui.onNodeWithText(context.getString(R.string.controller_prompt_stop)).assertHasClickAction()
        ui.onNodeWithText(context.getString(R.string.controller_prompt_apply))
            .performScrollTo().assertIsDisplayed().performTouchInput { click() }
        val saving = context.getString(R.string.controller_prompt_saving, emulator)
        assertBusy(saving)
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.Back) }
        ui.onNodeWithText(saving).assertIsDisplayed()
        ui.runOnIdle { assertEquals(listOf("apply"), events) }
    }

    @Test fun mappingBackAndCancelLeaveLaunchWithoutSetupAsAnExplicitChoice() {
        ui.setContent {
            FirstLaunchMappingOfferDialog(
                theme, emulator, context.getString(R.string.device_setup_controller),
                onCancel = { events += "cancel" }, onSetupAndPlay = { events += "apply" },
                onLaunchWithoutSetup = { events += "play" }, onDontAskAgain = { events += "stop" },
            )
        }
        pressDialogBack()
        press(R.string.controller_prompt_cancel)
        press(R.string.controller_prompt_skip)
        ui.runOnIdle { assertEquals(listOf("cancel", "cancel", "play"), events) }
    }

    @Test fun savedExtraShowsTheActivationRouteAndWaitsForExplicitPlayWithCurrentControls() {
        val saved = mutableStateOf(false)
        val play: () -> Unit = { events += "play" }
        val help = context.getString(
            R.string.controller_prompt_extra_manage, context.getString(R.string.settings),
            context.getString(R.string.emulators_hub_title), context.getString(R.string.emulators_hub_tab_installed),
            context.getString(R.string.emulators_hub_manage), context.getString(R.string.controls_activate_extra),
        )
        ui.setContent {
            FirstLaunchMappingOfferDialog(
                theme, emulator, context.getString(R.string.device_setup_controller),
                onPlayWithCurrent = if (saved.value) play else null,
                onCancel = { events += "return" }, onSetupAndPlay = { saved.value = true },
                onLaunchWithoutSetup = { error("old launch action") }, onDontAskAgain = { error("policy change") },
            )
        }
        press(R.string.controller_prompt_apply)
        ui.onNodeWithText(context.getString(R.string.device_setup_controls_added, emulator))
            .performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(help).performScrollTo().assertIsDisplayed()
        ui.onAllNodes(hasClickAction()).assertCountEquals(2)
        ui.runOnIdle { assertEquals(emptyList<String>(), events) }
        pressDialogBack()
        press(R.string.controller_prompt_return)
        press(R.string.controller_prompt_play_current)
        ui.runOnIdle { assertEquals(listOf("return", "return", "play"), events) }
    }

    @Test fun updateBackAndCancelLeaveTheVersionAloneAndBackDuringSavingIsIgnored() {
        val busy = mutableStateOf(false)
        ui.setContent {
            PreLaunchEmulatorUpdateDialog(
                theme, emulator, "1", "2", managedByPlayStore = false, applying = busy.value,
                onCancel = { events += "cancel" }, onUpdateNow = { events += "update" },
                onDontUpdate = { events += "dismiss"; busy.value = true }, onDontAskAgain = { events += "stop" },
            )
        }
        pressDialogBack()
        press(R.string.controller_prompt_cancel)
        press(R.string.controller_prompt_dont_update)
        assertBusy(context.getString(R.string.controller_prompt_policy_saving))
        pressDialogBack()
        ui.runOnIdle { assertEquals(listOf("cancel", "cancel", "dismiss"), events) }
    }

    private fun pressDialogBack() {
        // Espresso can wait on the activity behind a focused dialog. Confirm which window
        // owns input, then send Android's Back key and keep the callback assertions below.
        ui.onNode(isDialog()).assertIsDisplayed()
        ui.waitUntil(10_000) {
            val dialog = ui.onAllNodes(isDialog()).fetchSemanticsNodes().singleOrNull()
            val view = (dialog?.root as? ViewRootForTest)?.view
            view != null && ui.runOnIdle { view.isAttachedToWindow && view.hasWindowFocus() }
        }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        ui.waitForIdle()
    }

    private fun press(label: Int) {
        ui.onNodeWithText(context.getString(label)).performScrollTo().performClick()
    }

    private fun assertBusy(label: String) {
        val status = ui.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(LiveRegionMode.Polite, status.config[SemanticsProperties.LiveRegion])
        ui.onNodeWithText(label, useUnmergedTree = true).assertWholeLabel(label)
        ui.onAllNodes(hasClickAction()).assertCountEquals(0)
    }
}
