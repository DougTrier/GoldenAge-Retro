/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import android.content.ActivityNotFoundException
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.launcher.Action
import com.goldenageretro.launcher.LocalPrimary
import com.goldenageretro.launcher.MoreBelow
import com.goldenageretro.launcher.R
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the real setup controls without touching a checkpoint, invoking a picker or writing any files. */
@RunWith(AndroidJUnit4::class)
class DeviceSetupLayoutTest {
    @get:Rule val ui = createComposeRule()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun folderPickersStayVisibleWhenStorageDiscoveryFinishesOnAShortHandheld() {
        val detected = DeviceStorageProbe.discover(context)
        val snapshot = mutableStateOf<StorageDiscoverySnapshot?>(null)
        val step = mutableStateOf(WizardStep.ROMS)
        val actions = mutableListOf<String>()
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(760.dp, 244.dp)) {
                    DeviceSetupFrame(theme, step.value, "", {}) { body ->
                        if (step.value == WizardStep.ROMS) {
                            RomsStepView(theme, snapshot.value, { actions += "games" }, { actions += "create" },
                                {}, { step.value = WizardStep.BIOS }, body)
                        } else {
                            BiosStepView(theme, snapshot.value, { actions += "bios" }, {}, {}, body)
                        }
                    }
                }
            }
        }
        fun visible(label: Int) = ui.onNodeWithText(context.getString(label)).assertIsDisplayed().also {
            val button = it.fetchSemanticsNode()
            assertEquals(button.size.height.toFloat(), button.boundsInRoot.height, 0.5f)
            assertEquals(button.size.width.toFloat(), button.boundsInRoot.width, 0.5f)
        }
        val folders = R.string.device_setup_choose_folders
        val top = visible(folders).fetchSemanticsNode().boundsInRoot.top
        ui.runOnIdle { snapshot.value = detected }
        assertEquals(top, visible(folders).fetchSemanticsNode().boundsInRoot.top, 0.5f)
        visible(folders).performTouchInput { click() }
        visible(R.string.device_setup_to_bios).performTouchInput { click() }
        visible(R.string.device_setup_configure_bios).performTouchInput { click() }
        ui.runOnIdle { assertEquals(listOf("games", "bios"), actions) }
    }

    @Test fun firstStepFitsTheMeasuredHandheldAndFourByThreePanesWithoutFadingItsActions() {
        val handheld = mutableStateOf(true)
        val labels = listOf("RetroArch (AArch64)", "Azahar", "Citra", "Dolphin Emulator", "Dolphin |MMJR2|", "DraStic")
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                val frame = if (handheld.value) Modifier.requiredSize(760.dp, 244.dp)
                    else Modifier.requiredSize(634.dp, 276.dp)
                Box(frame) {
                    DeviceSetupFrame(theme, WizardStep.EMULATORS, "", {}) { body ->
                        val installed = if (handheld.value) labels + List(17) { "App" } else emptyList()
                        EmulatorsStepView(theme, installed, {}, {}, {}, {}, body)
                    }
                }
            }
        }
        for (wide in listOf(true, false)) {
            ui.runOnIdle { handheld.value = wide }
            val reader = ui.onNode(hasScrollAction()).fetchSemanticsNode()
            assertFalse("All four actions must fit, handheld=$wide", reader.config[MoreBelow])
            ui.onNodeWithText(context.getString(R.string.device_setup_skip)).assertIsDisplayed()
            ui.onNodeWithText(context.getString(R.string.device_setup_to_controls)).assertIsDisplayed()
        }
    }

    @Test fun keyboardFocusMovesToTheNewStepActionWhenThePreviousButtonLeaves() {
        val primary = FocusRequester()
        val step = mutableStateOf(WizardStep.EMULATORS)
        var mode: InputModeManager? = null
        val next = context.getString(R.string.device_setup_to_games)
        ui.setContent {
            val input = LocalInputModeManager.current
            SideEffect { mode = input }
            CompositionLocalProvider(LocalPrimary provides primary, LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(360.dp, 280.dp)) {
                    DeviceSetupFrame(theme, step.value, "", {}) { body ->
                        if (step.value == WizardStep.EMULATORS) {
                            EmulatorsStepView(theme, emptyList(), {}, {}, {}, {}, body)
                        } else {
                            Column(body) { PlatformLayoutToggleButton(theme, ControllerFaceLayout.XBOX) {} }
                            Action(next, theme, primary = true, compact = true) {}
                        }
                    }
                }
            }
        }
        ui.runOnIdle {
            assertTrue(checkNotNull(mode).requestInputMode(InputMode.Keyboard))
            step.value = WizardStep.CONTROLS
        }
        ui.onNodeWithText(next).assertIsFocused().assertIsDisplayed()
    }

    @Test fun compactFourByThreeKeepsAllActionsAndSkipIsDistinctFromContinue() {
        val pressed = mutableListOf<String>()
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                Box(Modifier.requiredSize(320.dp, 240.dp)) {
                    DeviceSetupFrame(theme, WizardStep.EMULATORS, "", {}) { body ->
                        EmulatorsStepView(
                            theme, emptyList(), onContinue = { pressed += "continue" }, onSkip = { pressed += "skip" },
                            onGetMore = {}, onOpenHub = {}, modifier = body,
                        )
                    }
                }
            }
        }
        val controls = context.getString(R.string.device_setup_to_controls)
        val skip = context.getString(R.string.device_setup_skip)
        assertReadable(context.getString(R.string.device_setup_no_emulators))
        for (id in listOf(R.string.action_get_more_emulators, R.string.emulators_hub_title)) {
            assertWholeButton(context.getString(id))
        }
        assertWholeButton(skip)
        ui.onNodeWithText(skip).performTouchInput { click() }
        assertWholeButton(controls)
        ui.onNodeWithText(controls).performTouchInput { click() }
        ui.runOnIdle { assertEquals(listOf("skip", "continue"), pressed) }
    }

    @Test fun narrowRtlPaneWrapsTheLayoutButtonAndAnnouncesTheCurrentStep() {
        val status = context.getString(R.string.device_setup_picker_unavailable)
        val back = context.getString(R.string.device_setup_back)
        var toggles = 0
        var returned: WizardStep? = null
        ui.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(1f, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                Box(Modifier.requiredSize(256.dp, 360.dp)) {
                    DeviceSetupFrame(theme, WizardStep.CONTROLS, status, { returned = it }) { body ->
                        Column(body) {
                            PlatformLayoutToggleButton(theme, ControllerFaceLayout.NINTENDO) { toggles++ }
                        }
                        Action(back, theme) { }
                    }
                }
            }
        }
        val label = context.getString(R.string.device_setup_nintendo)
        val current = context.getString(R.string.device_setup_step, 2, context.getString(R.string.controls_open))
        val emulators = context.getString(R.string.apps_cat_emulators)
        val first = context.getString(R.string.device_setup_completed_step, emulators)
        ui.onNodeWithText(current).assertIsSelected()
        assertReadable(status)
        assertReadable(label)
        assertWholeButton(label)
        ui.onNodeWithText(label).performTouchInput { click() }
        assertWholeButton(first)
        ui.onNodeWithText(first).performTouchInput { click() }
        ui.runOnIdle {
            assertEquals(1, toggles)
            assertEquals(WizardStep.EMULATORS, returned)
        }
    }

    @Test fun missingOrDeniedFolderPickerCanBeRetriedWithoutCrashing() {
        assertFalse(tryOpenSetupPicker { throw ActivityNotFoundException() })
        assertFalse(tryOpenSetupPicker { throw SecurityException() })
        var launches = 0
        assertTrue(tryOpenSetupPicker { launches++ })
        assertEquals(1, launches)
    }

    private fun assertWholeButton(label: String) {
        val button = ui.onNodeWithText(label).performScrollTo().assertIsDisplayed().fetchSemanticsNode()
        assertTrue(label, button.size.height >= theme.metric(MetricRole.ACTION))
        assertEquals(label, button.size.height.toFloat(), button.boundsInRoot.height, 0.5f)
        assertEquals(label, button.size.width.toFloat(), button.boundsInRoot.width, 0.5f)
    }

    private fun assertReadable(label: String) {
        val results = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        assertFalse(label, results.single().hasVisualOverflow)
    }
}
