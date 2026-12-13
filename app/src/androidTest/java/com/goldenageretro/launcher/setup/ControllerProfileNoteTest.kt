/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.controls.ControllerDelivery
import com.goldenageretro.launcher.controls.ControllerPad
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Profile availability and update feedback with real resources and no folder, grant or emulator access. */
@RunWith(AndroidJUnit4::class)
class ControllerProfileNoteTest {
    private val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
    private val retro = EmulatorMappingProfiles.TIER_1_SPECS.single { it.id == "retroarch" }
    private val psp = EmulatorMappingProfiles.TIER_2_SPECS.single { it.id == "ppsspp" }
    private val layout = ControllerFaceLayout.XBOX
    private val label = resources.getString(layoutLabel(layout))
    private val missing = resources.getString(R.string.controls_pad_missing)
    private val manual = resources.getString(R.string.device_setup_profiles_other)
    private val automatic = resources.getString(R.string.device_setup_profiles_here, retro.label)

    private fun folderNote(labels: String) = resources.getString(R.string.device_setup_profiles_folder, labels)

    @Test fun missingCemuInputsRecommendNativeSetupWithoutReportingAFolderError() {
        val cemu = EmulatorMappingProfiles.TIER_1_SPECS.single { it.id == "cemu" }
        val expected = resources.getString(R.string.controls_cemu_pad)
        val message = reapplyControllerProfiles(resources, listOf(cemu), layout) {
            throw ControllerPad.Unavailable(R.string.controls_cemu_pad)
        }
        assertEquals(expected, message)
        assertTrue(message.contains("Cemu"))
    }

    @Test fun missingControllerDoesNotSkipPlayerOneOrDependOnTargetOrder() {
        val updated = resources.getQuantityString(R.plurals.device_setup_updated, 1, 1, label)
        for (targets in listOf(listOf(retro, psp), listOf(psp, retro))) {
            val attempted = mutableListOf<String>()
            val message = reapplyControllerProfiles(resources, targets, layout) { spec ->
                attempted += spec.id
                if (!ControllerPad.canUse(spec, null, emptyList())) throw ControllerPad.Unavailable()
                true
            }
            assertEquals(targets.map { it.id }, attempted)
            assertEquals("$updated $missing", message)
        }
    }

    @Test fun missingPadReviewAndFolderFailuresKeepTheirOwnInstructions() {
        assertEquals(missing, reapplyControllerProfiles(resources, listOf(retro), layout) {
            throw ControllerPad.Unavailable()
        })
        val dolphin = EmulatorMappingProfiles.TIER_1_SPECS.single { it.id == "dolphin" }
        val review = resources.getString(R.string.controls_bulk_review, 0, 2)
        assertEquals("$review $missing", reapplyControllerProfiles(resources, listOf(retro, dolphin), layout) {
            if (it == retro) throw ControllerDelivery.LegacyProfileConflict("legacy.cfg")
            throw ControllerPad.Unavailable()
        })
        val targets = listOf(retro, psp)
        val partial = resources.getString(R.string.device_setup_update_partial, 1, 2, label)
        assertEquals(partial, reapplyControllerProfiles(resources, targets, layout) { it == psp })
        val failed = resources.getString(R.string.device_setup_update_failed)
        assertEquals(failed, reapplyControllerProfiles(resources, targets, layout) { false })
    }

    @Test fun cancelledReapplyNeverStartsAnotherTarget() {
        var attempted = 0
        assertThrows(CancellationException::class.java) {
            reapplyControllerProfiles(resources, listOf(retro, psp), layout) {
                attempted++
                throw CancellationException()
            }
        }
        assertEquals(1, attempted)
    }

    @Test fun oneProviderAndOneSharedFolderAmongManyInstallationsDoNotClaimAllWereApplied() {
        val targets = listOf(retro, EmulatorMappingProfiles.TIER_2_SPECS.first())
        val note = controllerProfileNote(resources, targets, installedCount = 18)
        assertEquals(listOf(automatic, folderNote("PPSSPP"), manual).joinToString(" "), note)
        assertFalse(note.contains("applied", ignoreCase = true))
    }

    @Test fun unavailableDirectProvidersDoNotGetAnOffer() {
        assertEquals(manual, controllerProfileNote(resources, emptyList(), 3))
        assertEquals("", controllerProfileNote(resources, emptyList(), 0))
        assertEquals(automatic, controllerProfileNote(resources, listOf(retro), 1))
    }

    @Test fun folderProfilesUseTheirOwnEditionAndExplainWhichFolderToSelect() {
        val shared = EmulatorMappingProfiles.TIER_2_SPECS
        val labels = "PPSSPP, PPSSPP Gold, PPSSPP Legacy, Flycast"
        assertEquals(folderNote(labels), controllerProfileNote(resources, shared, shared.size))
        for (target in shared) {
            val guidance = resources.getString(controllerPickerHelp(target), target.label)
            assertTrue(guidance.contains(target.label))
            assertTrue(guidance.contains(if (target.id == "flycast") "mappings" else "SYSTEM"))
        }
    }

    @Test fun pspEditionsDistinguishWritingSharedFilesFromLoadingThem() {
        for (target in EmulatorMappingProfiles.TIER_2_SPECS.filter { EmulatorMappingProfiles.isPpsspp(it.id) }) {
            val tip = resources.getString(controllerPickerHelp(target), target.label)
            assertTrue(tip.contains("Memory Stick folder") && tip.contains("Android/data"))
            for (backup in listOf(true, false)) {
                val receipt = resources.getString(activeProfileReceipt(target, backup), target.label)
                assertTrue(receipt.contains("controls.ini") && receipt.contains("Control mapping"))
                assertEquals(backup, receipt.contains("GoldenAge_Backups"))
            }
        }
        assertEquals(R.string.device_setup_controls_replaced, activeProfileReceipt(retro, true))
        assertEquals(R.string.device_setup_controls_ready, activeProfileReceipt(retro, false))
    }

    @Test fun retroArchPickerNamesTheProviderBeforeAskingForFolderAccess() {
        val help = resources.getString(controllerPickerHelp(retro), retro.label)
        val menu = help.indexOf("top-left menu")
        val provider = help.indexOf("RetroArch (AArch64)")
        val folder = help.indexOf("Use this folder")
        assertTrue(help, menu >= 0 && menu < provider && provider < folder && folder < help.indexOf("Allow"))
        fun explainsCores(text: String) = text.substringBefore("Use this folder").let {
            "cores" in it && "above the files" in it
        }
        assertTrue(explainsCores(help))
        for (target in EmulatorMappingProfiles.TIER_1_SPECS.filterNot { it == retro }) {
            if (target.id == "retroarch32") {
                val guidance = resources.getString(controllerPickerHelp(target), target.label)
                assertTrue(guidance.contains("RetroArch (32-bit)"))
                assertTrue(explainsCores(guidance))
                assertFalse(guidance.contains("AArch64"))
            } else assertEquals(R.string.device_setup_connect_help, controllerPickerHelp(target))
        }
    }
}
