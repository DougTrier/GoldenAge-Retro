/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.hardware.DetectedController
import com.goldenageretro.launcher.update.EmulatorAutomationRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerDestinationsTest {
    private val profiles = EmulatorMappingProfiles
    private val targets = ControllerDestinations
    private val xbox = ControllerFaceLayout.XBOX
    private val pad = DetectedController(
        1, "Odin Controller", 8224, 273, "controller", true, false, true, true, true,
        motionAxes = setOf(0, 1, 11, 14, 15, 16, 17, 18),
    )

    @Test fun rejectsKnownProviderSubfoldersAndMismatchedEditionRoots() {
        for (target in profiles.TIER_1_SPECS) {
            if (target.id.startsWith("retroarch")) {
                val parent = "/data/user/11/${target.packageName}"
                assertTrue(targets.acceptsRoot(target, parent))
                assertTrue(targets.acceptsRoot(target, "/data/data/${target.packageName}/"))
                assertTrue(targets.acceptsRoot(target, "/mnt/expand/disk-id/user/10/${target.packageName}"))
                assertFalse(targets.acceptsRoot(target, "$parent/autoconfig"))
                assertFalse(targets.acceptsRoot(target, "$parent.bak"))
                assertFalse(targets.acceptsRoot(target, "$parent/files/RetroArch"))
                val shared = "/storage/emulated/11/Android/data/${target.packageName}"
                assertFalse(targets.acceptsRoot(target, shared))
                assertFalse(targets.acceptsRoot(target, "$shared/files/RetroArch"))
                assertFalse(targets.acceptsRoot(target, "/data/user/../${target.packageName}"))
            } else {
                assertTrue(targets.acceptsRoot(target, "root/"))
                assertFalse(targets.acceptsRoot(target, "root/Config"))
            }
        }
    }

    @Test fun bothRetroArchEditionsUseTheirOwnProviderAndRetroPadAxisNumbers() {
        val editions = listOf("com.retroarch.aarch64", "com.retroarch.ra32")
        for (pkg in editions) {
            val spec = requireNotNull(profiles.specForPackage(pkg))
            assertEquals("$pkg.documents", spec.providerAuthority)
            assertFalse(targets.isKnown(spec.copy(packageName = editions.single { it != pkg })))
            val profile = profiles.generateProfile(spec, pad, xbox, false)
            assertTrue("input_r_x_plus_axis = \"+2\"" in profile)
            assertTrue("input_r_y_minus_axis = \"-3\"" in profile)
            assertTrue("input_up_btn = \"h0up\"" in profile)
            assertTrue("input_l2_axis = \"+6\"" in profile)
            assertTrue("input_r2_axis = \"+7\"" in profile)
            assertFalse("axis = \"+11\"" in profile || "axis = \"-14\"" in profile)
        }
    }

    @Test fun bothRetroArchEditionsWriteOnlyOneLiveCfgAndRecoverTheExactPriorReceipt() {
        for (pkg in listOf("com.retroarch.aarch64", "com.retroarch.ra32")) {
            val legacy = requireNotNull(profiles.specForPackage(pkg))
            val current = targets.forWrite(legacy, "/data/user/11/$pkg", pad, listOf(pad))
            assertTrue(targets.isKnown(current))
            assertEquals("autoconfig/android/GoldenAge_Pad.cfg", current.primaryRelPath.joinToString("/"))
            val preset = current.secondaryRelPath.joinToString("/")
            assertEquals("autoconfig/android/GoldenAge_Pad_Secondary.preset", preset)
            assertFalse(current.secondaryRelPath.last().endsWith(".cfg", ignoreCase = true))
            assertEquals(legacy.secondaryRelPath, targets.otherPresetPath(current))
            assertEquals(current.secondaryRelPath, targets.otherPresetPath(legacy))
            assertEquals(legacy, targets.legacyLiveProfile(current))
            assertNull(targets.legacyLiveProfile(legacy))
            val old = EmulatorAutomationRecord(pkg, controlsPrimaryPath = legacy.primaryRelPath.joinToString("/"))
            val saved = old.copy(controlsSecondaryPath = current.secondaryRelPath.joinToString("/"))
            assertEquals(legacy, targets.forRecovery(legacy, old))
            assertEquals(current, targets.forRecovery(legacy, saved))
            assertThrows(IllegalArgumentException::class.java) {
                targets.forRecovery(legacy, saved.copy(controlsSecondaryPath = "autoconfig/android/other.cfg"))
            }
            assertFalse(targets.isKnown(current.copy(secondaryRelPath = current.primaryRelPath)))
        }
    }

    @Test fun controllerWithDigitalDpadAndAlternateTriggersUsesTheReportedInputs() {
        val device = pad.copy(motionAxes = setOf(15, 16, 22, 23), supportedKeys = (19..22).toSet())
        val profile = RetroArchControllerProfile.generate(device, ControllerFaceLayout.NINTENDO)
        assertTrue("input_down_btn = \"20\"" in profile)
        assertTrue("input_l2_axis = \"+8\"" in profile)
        assertTrue("input_r2_axis = \"+9\"" in profile)
        assertTrue("input_a_btn = \"96\"" in profile)
        assertThrows(IllegalArgumentException::class.java) {
            RetroArchControllerProfile.generate(device.copy(name = "Pad\"\ninput_device = \"Other"), xbox)
        }
        assertThrows(IllegalArgumentException::class.java) { RetroArchControllerProfile.generate(null, xbox) }
    }

    @Test fun eachPspEditionCanChooseThePspFolderOrItsParentWithoutNestingPspTwice() {
        for (suffix in listOf("", "gold", "legacy")) {
            val pkg = "org.ppsspp.ppsspp$suffix"
            val base = requireNotNull(profiles.specForPackage(pkg))
            val parent = targets.forWrite(base, "primary:Games", pad, listOf(pad))
            assertEquals(listOf("PSP", "SYSTEM", "controls.ini"), parent.primaryRelPath)
            for (id in listOf("primary:PSP", "AAAA-BBBB:Games/Psp", "primary:psp/")) {
                val atPsp = targets.forWrite(base, id, pad, listOf(pad))
                assertTrue(targets.isKnown(atPsp))
                assertEquals(listOf("SYSTEM", "controls.ini"), atPsp.primaryRelPath)
                assertEquals("SYSTEM", atPsp.secondaryRelPath.first())
                val receipt = EmulatorAutomationRecord(pkg, controlsPrimaryPath = "SYSTEM/controls.ini")
                assertEquals(atPsp, targets.forRecovery(base, receipt))
                assertEquals(parent, targets.forRecovery(base, EmulatorAutomationRecord(pkg)))
                val before = "[ControlMapping]\nPause = 10-109\n"
                val preset = profiles.generateProfile(base, pad, xbox, false)
                assertTrue("Pause = 10-109" in profiles.mergeIntoExistingConfig(base.id, before, preset))
            }
        }
    }

    @Test fun flycastRecoveryUsesTheStoredPathWithoutDependingOnTheAttachedPad() {
        val spec = requireNotNull(profiles.specForPackage("com.flycast.emulator"))
        val target = targets.forWrite(spec, "primary:Flycast", pad, listOf(pad))
        val record = EmulatorAutomationRecord(
            spec.packageName, controlsPrimaryPath = "mappings/Android_Odin Controller.cfg",
        )
        assertEquals(target, targets.forRecovery(spec, record))
        assertTrue(targets.isKnown(target))
        assertFalse(targets.isKnown(target.copy(secondaryRelPath = target.primaryRelPath)))
        assertEquals(spec, targets.forRecovery(spec, record.copy(controlsPrimaryPath = null)))
        assertThrows(IllegalArgumentException::class.java) {
            targets.forRecovery(spec, record.copy(controlsPrimaryPath = "mappings/Android_../other.cfg"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            targets.forWrite(spec, "", pad, listOf(pad, pad.copy(id = 2)))
        }
    }

    @Test fun obsoleteAzaharOfferRemainsAvailableForRestoringOnly() {
        val pkg = "org.azahar_emu.azahar"
        assertNull(profiles.specForPackage(pkg))
        val obsolete = requireNotNull(profiles.includingRestore(pkg))
        assertTrue(targets.isKnown(obsolete))
        assertThrows(IllegalArgumentException::class.java) { targets.forWrite(obsolete, "", pad, listOf(pad)) }
        assertThrows(IllegalArgumentException::class.java) { profiles.generateProfile(obsolete, pad, xbox, false) }
    }
}
