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
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verifies INV-01, INV-914, and INV-915 for non-destructive controller mapping delivery. */
class EmulatorSafVaultTest {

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
