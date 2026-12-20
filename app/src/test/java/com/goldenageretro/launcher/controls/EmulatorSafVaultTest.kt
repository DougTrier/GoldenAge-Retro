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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Verifies INV-01, INV-914, and INV-915 for non-destructive controller mapping delivery. */
class EmulatorSafVaultTest {

    @Test fun newDolphinGrantsRequireAReleaseAdvertisingFolderSelection() {
        val profiles = EmulatorMappingProfiles
        val dolphin = checkNotNull(profiles.specForPackage("org.dolphinemu.dolphinemu"))
        for (unavailable in listOf(null, "", "5.0-21383", "5.0-20699", "2407", "2509", "2511", "2511-99", "2513",
                "2606a-custom", "2606\n", "2612.1", "2700", "9999")) {
            assertFalse(unavailable, profiles.canRequestControllerTree(dolphin, unavailable))
        }
        for (supported in listOf("2512", "2512-1", "2603", "2606a", "2609-81", "2609b", "2701")) {
            assertTrue(supported, profiles.canRequestControllerTree(dolphin, supported))
        }
        for (other in profiles.ALL_SPECS - dolphin) assertTrue(profiles.canRequestControllerTree(other, null))
    }

    @Test fun onlyReviewedControllerFilesCanBeTargets() {
        for (spec in EmulatorMappingProfiles.ALL_SPECS) {
            assertTrue(EmulatorSafVault.isBuiltInTarget(spec))
            assertFalse(EmulatorSafVault.isBuiltInTarget(spec.copy(primaryRelPath = listOf("game.rom"))))
            assertFalse(EmulatorSafVault.isBuiltInTarget(spec.copy(secondaryRelPath = listOf("game.sav"))))
        }
    }

    @Test fun reapplyingAProfileDoesNotGrowAnExistingIniFile() {
        val pad = requireNotNull(EmulatorMappingProfiles.specForPackage("org.dolphinemu.dolphinemu"))
        val profile = EmulatorMappingProfiles.generateProfile(pad, null, ControllerFaceLayout.XBOX, false)
        val first = EmulatorMappingProfiles.mergeIntoExistingConfig("dolphin", "[GCPad2]\nDevice = other\n", profile)
        assertEquals(first, EmulatorMappingProfiles.mergeIntoExistingConfig("dolphin", first, profile))
        val old = "\uFEFF[GCPad1]\r\nDevice = old\r\n[GCPad2]\r\nDevice = other\r\n"
        val merged = EmulatorMappingProfiles.mergeIntoExistingConfig("dolphin", old, profile)
        assertTrue(merged.startsWith('\uFEFF'))
        assertTrue(merged.endsWith("[GCPad2]\r\nDevice = other\r\n"))
        assertEquals(merged, EmulatorMappingProfiles.mergeIntoExistingConfig("dolphin", merged, profile))
    }

    @Test fun newBackupReceiptsBindTheEmulatorAndOriginalBytesAndKeepLegacyRestoresAvailable() {
        val pad = requireNotNull(EmulatorMappingProfiles.specForPackage("org.dolphinemu.dolphinemu"))
        val original = byteArrayOf(1, -1)
        val sha = EmulatorSafVault.sha256Hex(original)
        val path = "GoldenAge_Backups/dolphin-1234-$sha-GCPadNew.ini.bak"
        assertTrue(EmulatorSafVault.matchesBackup(pad, path, original))
        assertFalse(EmulatorSafVault.matchesBackup(pad, path, byteArrayOf(2)))
        assertFalse(EmulatorSafVault.matchesBackup(pad, path.replace("dolphin", "cemu"), original))
        assertTrue(EmulatorSafVault.matchesBackup(pad, "GoldenAge_Backups/dolphin-1234-GCPadNew.ini.bak", original))
    }

    @Test fun deniedPadCheckNeverOpensAStreamOrAttemptsRollback() {
        var writes = 0
        assertThrows(ControllerPad.Unavailable::class.java) {
            EmulatorSafVault.replaceVerified(byteArrayOf(1), byteArrayOf(2), { throw ControllerPad.Unavailable() }) {
                writes++
                it
            }
        }
        assertEquals(0, writes)
    }

    @Test fun thrownWriteErrorRestoresTheExactOriginalBytes() {
        val original = byteArrayOf(-1, 7, 0, 12)
        val writes = mutableListOf<ByteArray>()
        // The pad is gone after the first write begins. Recovery must remain unconditional.
        val checkPad: () -> Unit = { if (writes.isNotEmpty()) throw ControllerPad.Unavailable() }
        val error = assertThrows(IOException::class.java) {
            EmulatorSafVault.replaceVerified(original, byteArrayOf(9), checkPad) { bytes ->
                writes.add(bytes)
                if (writes.size == 1) throw IOException("Simulated full volume")
                bytes
            }
        }
        assertTrue(error.message.orEmpty().contains("restored"))
        assertEquals(2, writes.size)
        assertTrue(writes.last().contentEquals(original))
    }

    @Test fun readbackMismatchNeverReturnsSuccessEvenIfRecoveryAlsoFails() {
        var attempts = 0
        val error = assertThrows(IOException::class.java) {
            EmulatorSafVault.replaceVerified(byteArrayOf(1), byteArrayOf(2)) {
                attempts++
                byteArrayOf(0)
            }
        }
        assertEquals(2, attempts)
        assertTrue(error.message.orEmpty().contains("recovery failed"))
        assertEquals(1, error.suppressed.size)
    }

    @Test fun refusesOversizedMergedConfigBeforeAnyWrite() {
        var writes = 0
        assertThrows(IOException::class.java) {
            EmulatorSafVault.replaceVerified(byteArrayOf(1), ByteArray(512 * 1024 + 1)) {
                writes++
                it
            }
        }
        assertEquals(0, writes)
    }

    @Test fun refusesUnverifiedNewSecondaryProfile() {
        var writes = 0
        assertThrows(IOException::class.java) {
            EmulatorSafVault.replaceVerified(null, byteArrayOf(1)) {
                writes++
                byteArrayOf(2)
            }
        }
        assertEquals(1, writes)
    }

    @Test fun keepsPartialAndUnfamiliarUserMappingsOutOfAutomaticReplacement() {
        val custom = listOf(
            "dolphin" to "[GCPad1]\nD-Pad/Up = Button 9",
            "dolphin" to "[GCPad2]\nC-Stick/Up = Axis 3+",
            "azahar" to "[Controls]\ndpad_left = user",
            "ppsspp" to "[ControlMapping]\nPause = 10-109",
            "cemu" to "<emulated_controller><mappings><entry id=\"1\"/></mappings></emulated_controller>",
        )
        for ((id, text) in custom) {
            assertEquals(id, MappingOrigin.USER_CUSTOMIZED, EmulatorMappingProfiles.classifyConfigText(id, text).first)
        }
    }

    @Test fun keepsOtherDolphinPlayersWhenApplyingTheFirstPad() {
        val old = "[GCPad1]\nButtons/A = old\n[GCPad2]\nButtons/A = second\n"
        val merged = EmulatorMappingProfiles.mergeIntoExistingConfig("dolphin", old, "[GCPad1]\nButtons/A = new\n")
        assertTrue(merged.contains("[GCPad2]\nButtons/A = second"))
        assertTrue(merged.contains("[GCPad1]\nButtons/A = new"))
        assertFalse(merged.contains("Buttons/A = old"))
    }

    @Test fun rejectsPathTraversalAndUnsafeSegments914() {
        assertFalse(EmulatorSafVault.isSafeSegment(".."))
        assertFalse(EmulatorSafVault.isSafeSegment("."))
        assertFalse(EmulatorSafVault.isSafeSegment("../GCPadNew.ini"))
        assertFalse(EmulatorSafVault.isSafeSegment("Config\\GCPadNew.ini"))
        assertFalse(EmulatorSafVault.isSafeSegment("bad\u0000name.ini"))
        assertFalse(EmulatorSafVault.isSafeSegment(""))
        assertTrue(EmulatorSafVault.isSafeSegment("GCPadNew.ini"))
        assertTrue(EmulatorSafVault.isSafeSegment("GoldenAge-Recommended.ini"))
    }

    @Test fun rejectsMismatchedSafAuthorities914() {
        assertFalse(
            EmulatorSafVault.isAuthorityAllowed(
                treeAuthority = "com.android.externalstorage.documents",
                expectedAuthority = "org.dolphinemu.dolphinemu.user",
            )
        )
        assertTrue(
            EmulatorSafVault.isAuthorityAllowed(
                treeAuthority = "org.dolphinemu.dolphinemu.user",
                expectedAuthority = "org.dolphinemu.dolphinemu.user",
            )
        )
        assertTrue(
            EmulatorSafVault.isAuthorityAllowed(
                treeAuthority = "com.android.externalstorage.documents",
                expectedAuthority = null,
            )
        )
        assertFalse(
            EmulatorSafVault.isAuthorityAllowed(
                treeAuthority = "com.evil.provider",
                expectedAuthority = null,
            )
        )
    }

    @Test fun azaharConfigMergePreservesRendererAndAudioSections() {
        val existing = """
            [Renderer]
            use_gles = true
            resolution_factor = 3

            [Controls]
            button_a = old_binding

            [Audio]
            volume = 0.8
        """.trimIndent()
        val patch = "[Controls]\nbutton_a = new_binding\n"
        val merged = EmulatorMappingProfiles.mergeIntoExistingConfig("azahar", existing, patch)
        assertTrue(merged.contains("[Renderer]"))
        assertTrue(merged.contains("resolution_factor = 3"))
        assertTrue(merged.contains("[Audio]"))
        assertTrue(merged.contains("volume = 0.8"))
        assertTrue(merged.contains("button_a = new_binding"))
        assertFalse(merged.contains("button_a = old_binding"))
    }

    @Test fun tier1SpecsNeverIncludeUnverifiedGenericIniTargets() {
        val ids = EmulatorMappingProfiles.TIER_1_SPECS.map { it.id }.toSet()
        assertFalse("eden must not use generic INI overwrite", "eden" in ids)
        assertFalse("drastic must not use generic INI overwrite", "drastic" in ids)
        assertTrue("retroarch" in ids)
        assertTrue("dolphin" in ids)
        assertTrue("cemu" in ids)
    }

    @Test fun retroArchTargetsOnlyAutoconfigNeverMainCfgInv01() {
        val ra = EmulatorMappingProfiles.specForPackage("com.retroarch.aarch64")
        assertTrue(ra != null)
        assertEquals("com.retroarch.aarch64.documents", ra?.providerAuthority)
        assertEquals(null, ra?.initialRootId)
        assertEquals(listOf("autoconfig", "android", "GoldenAge_Pad.cfg"), ra?.primaryRelPath)
        assertFalse(ra?.primaryRelPath?.contains("retroarch.cfg") == true)
        assertFalse(ra?.secondaryRelPath?.contains("retroarch.cfg") == true)
    }

    @Test fun classifiesAbsentStockAndUserCustomizedConfigs915() {
        assertEquals(MappingOrigin.ABSENT, EmulatorMappingProfiles.classifyConfigText("dolphin", null).first)
        assertEquals(
            MappingOrigin.STOCK_DEFAULT,
            EmulatorMappingProfiles.classifyConfigText("ppsspp", "[ControlMapping]\nPause = 10-106\n").first,
        )
        assertEquals(
            MappingOrigin.USER_CUSTOMIZED,
            EmulatorMappingProfiles.classifyConfigText("dolphin", "[GCPad1]\nButtons/A = Button A\n").first,
        )
        assertEquals(
            MappingOrigin.STOCK_DEFAULT,
            EmulatorMappingProfiles.classifyConfigText("azahar", "[Renderer]\nuse_gles = true\n").first,
        )
        assertEquals(
            MappingOrigin.USER_CUSTOMIZED,
            EmulatorMappingProfiles.classifyConfigText("azahar", "[Controls]\nbutton_a = engine:gamepad,code:96\n").first,
        )
    }

    @Test fun generatesXboxAndNintendoProfilesMatchingDetectedPad() {
        val pad = DetectedController(1, "Odin Controller", 8224, 273, "desc-1", true, false, true, true, true)
        val dolphin = requireNotNull(EmulatorMappingProfiles.specForPackage("org.dolphinemu.dolphinemu"))
        val nin = EmulatorMappingProfiles.generateProfile(dolphin, pad, ControllerFaceLayout.NINTENDO, isSecondary = true)
        val xbox = EmulatorMappingProfiles.generateProfile(dolphin, pad, ControllerFaceLayout.XBOX, isSecondary = false)
        assertTrue(nin.contains("[Profile]"))
        assertTrue(nin.contains("Device = Android/0/Odin Controller"))
        assertTrue(xbox.contains("[GCPad1]"))
        assertTrue(xbox.contains("Buttons/A = `Android/0/Odin Controller:Button B`"))
    }
}
