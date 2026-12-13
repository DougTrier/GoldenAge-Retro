/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.assertWholeLabel
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.controls.MappingOrigin
import com.goldenageretro.launcher.controls.SafInspectResult
import com.goldenageretro.theme.ThemeResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real setup cards with no storage grants, emulator reads, or saved wizard state. */
@RunWith(AndroidJUnit4::class)
class ControllerSetupCopyTest {
    @get:Rule val ui = createComposeRule()
    private val theme = ThemeResolver.bundled().resolve(emptyMap()).theme
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun compactRtlConflictWrapsTheBadgeAndUsesResourcesInsteadOfRawDiagnostics() {
        val dolphin = EmulatorMappingProfiles.ALL_SPECS.single { it.id == "dolphin" }
        val diagnostic = "internal diagnostic"
        val readable = mutableStateOf(true)
        ui.setContent {
            Pane(WizardStep.CONTROLS) { body ->
                Column(body) {
                    val inspect = SafInspectResult(
                        true, MappingOrigin.USER_CUSTOMIZED, diagnostic, 1L, "", null, canMergeText = readable.value,
                    )
                    ControllerConflictCard(theme, dolphin, inspect, pspReview = null)
                }
            }
        }
        assertTrue(whole(context.getString(R.string.device_setup_custom)).lineCount > 1)
        whole(dolphin.label)
        whole(context.getString(R.string.device_setup_custom_details))
        ui.onNodeWithText(diagnostic, substring = true).assertDoesNotExist()
        ui.runOnIdle { readable.value = false }
        whole(context.getString(R.string.device_setup_unsupported_details))
        ui.onNodeWithText(diagnostic, substring = true).assertDoesNotExist()
    }

    @Test fun compactRtlProfilesDisplayTheResourceForEachEditionAndTheCompleteProgressBadge() {
        val specs = EmulatorMappingProfiles.ALL_SPECS
        val current = mutableStateOf(specs.first())
        ui.setContent {
            Pane(WizardStep.CONTROLS) { body ->
                Column(body) {
                    ControllerProfileCard(theme, current.value, specs.indexOf(current.value) + 1, specs.size)
                }
            }
        }
        specs.forEachIndexed { index, spec ->
            val expected = when (spec.id) {
                "retroarch", "retroarch32" -> R.string.device_setup_summary_retroarch
                "dolphin" -> R.string.device_setup_summary_dolphin
                "cemu" -> R.string.device_setup_summary_cemu
                "ppsspp", "ppssppgold", "ppsspplegacy" -> R.string.device_setup_summary_psp
                "flycast" -> R.string.device_setup_summary_flycast
                else -> error("No expected summary for ${spec.id}")
            }
            assertEquals(spec.id, expected, spec.systemsSummary)
            ui.runOnIdle { current.value = spec }
            whole(context.getString(R.string.device_setup_emulator_progress, index + 1, specs.size))
            whole(spec.label)
            whole(context.getString(expected))
        }
    }

    @Test fun compactRtlWizardKeepsStorageFirmwareAndEmulatorBadgesReadable() {
        val step = mutableStateOf(WizardStep.EMULATORS)
        ui.setContent {
            Pane(step.value) { body ->
                when (step.value) {
                    WizardStep.EMULATORS -> EmulatorsStepView(theme, null, {}, {}, {}, {}, body)
                    WizardStep.ROMS -> RomsStepView(theme, null, {}, {}, {}, {}, body)
                    WizardStep.BIOS -> BiosStepView(theme, null, {}, {}, {}, body)
                    else -> error("Unexpected step")
                }
            }
        }
        whole(context.getString(R.string.device_setup_scanning))
        ui.runOnIdle { step.value = WizardStep.ROMS }
        whole(context.getString(R.string.device_setup_storage))
        ui.runOnIdle { step.value = WizardStep.BIOS }
        whole(context.getString(R.string.device_setup_firmware))
    }

    private fun whole(label: String) = ui.onNodeWithText(label, useUnmergedTree = true)
        .performScrollTo().assertIsDisplayed().assertWholeLabel(label)

    @Composable
    private fun Pane(step: WizardStep, content: @Composable (Modifier) -> Unit) {
        CompositionLocalProvider(
            LocalDensity provides Density(1f, 2f),
            LocalLayoutDirection provides LayoutDirection.Rtl,
        ) {
            Box(Modifier.requiredSize(320.dp, 240.dp)) {
                DeviceSetupFrame(theme, step, "", {}, content = content)
            }
        }
    }
}
