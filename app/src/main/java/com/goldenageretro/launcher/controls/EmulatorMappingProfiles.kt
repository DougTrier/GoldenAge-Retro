/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.hardware.DetectedController

/** Classification of an existing emulator controller file before any write (INV-915). */
enum class MappingOrigin { ABSENT, STOCK_DEFAULT, USER_CUSTOMIZED }

/** Storage tier determining how Goldenage delivers controller profiles cleanly without ADB. */
enum class MappingDeliveryTier {
    TIER_1_DOCUMENTS_PROVIDER,
    TIER_2_SHARED_SAF,
    TIER_3_4_EXPORT_KIT,
}

/**
 * Clean-room controller delivery specification for one emulator package.
 *
 * RetroArch targets ONLY `autoconfig/android/` and never reads or edits `retroarch.cfg` or cores (INV-01).
 */
data class EmulatorMappingSpec(
    val id: String,
    val label: String,
    val packageName: String,
    val systemsSummary: String,
    val tier: MappingDeliveryTier,
    val providerAuthority: String?,
    val initialRootId: String?,
    val primaryRelPath: List<String>,
    val secondaryRelPath: List<String>,
    val mimeType: String = "text/plain",
)

object EmulatorMappingProfiles {

    val TIER_1_SPECS: List<EmulatorMappingSpec> = listOf(
        EmulatorMappingSpec(
            id = "retroarch",
            label = "RetroArch (64-bit)",
            packageName = "com.retroarch.aarch64",
            systemsSummary = "40+ classic consoles & handhelds (RetroPad)",
            tier = MappingDeliveryTier.TIER_1_DOCUMENTS_PROVIDER,
            providerAuthority = "com.retroarch.aarch64.documents",
            initialRootId = "/data/user/0/com.retroarch.aarch64",
            primaryRelPath = listOf("autoconfig", "android", "GoldenAge_Pad.cfg"),
            secondaryRelPath = listOf("autoconfig", "android", "GoldenAge_Pad_Secondary.cfg"),
        ),
        EmulatorMappingSpec(
            id = "dolphin",
            label = "Dolphin Emulator",
            packageName = "org.dolphinemu.dolphinemu",
            systemsSummary = "GameCube & Wii",
            tier = MappingDeliveryTier.TIER_1_DOCUMENTS_PROVIDER,
            providerAuthority = "org.dolphinemu.dolphinemu.user",
            initialRootId = "root",
            primaryRelPath = listOf("Config", "GCPadNew.ini"),
            secondaryRelPath = listOf("Config", "Profiles", "GCPad", "GoldenAge-Recommended.ini"),
        ),
        EmulatorMappingSpec(
            id = "cemu",
            label = "Cemu Android",
            packageName = "info.cemu.cemu",
            systemsSummary = "Wii U",
            tier = MappingDeliveryTier.TIER_1_DOCUMENTS_PROVIDER,
            providerAuthority = "info.cemu.cemu.provider",
            initialRootId = "root",
            primaryRelPath = listOf("controllerProfiles", "controller0.xml"),
            secondaryRelPath = listOf("controllerProfiles", "GoldenAge_Gamepad.xml"),
            mimeType = "application/xml",
        ),
    )

    val TIER_2_SPECS: List<EmulatorMappingSpec> = listOf(
        EmulatorMappingSpec(
            id = "ppsspp",
            label = "PPSSPP",
            packageName = "org.ppsspp.ppsspp",
            systemsSummary = "PlayStation Portable",
            tier = MappingDeliveryTier.TIER_2_SHARED_SAF,
            providerAuthority = null,
            initialRootId = null,
            primaryRelPath = listOf("PSP", "SYSTEM", "controls.ini"),
            secondaryRelPath = listOf("PSP", "SYSTEM", "controls-goldenage-preset.ini"),
        ),
        EmulatorMappingSpec(
            id = "azahar",
            label = "Azahar",
            packageName = "org.azahar_emu.azahar",
            systemsSummary = "Nintendo 3DS",
            tier = MappingDeliveryTier.TIER_2_SHARED_SAF,
            providerAuthority = null,
            initialRootId = null,
            primaryRelPath = listOf("Azahar", "config", "config.ini"),
            secondaryRelPath = listOf("Azahar", "config", "goldenage-controls-preset.ini"),
        ),
        EmulatorMappingSpec(
            id = "flycast",
            label = "Flycast",
            packageName = "com.flycast.emulator",
            systemsSummary = "Dreamcast / Naomi / Atomiswave",
            tier = MappingDeliveryTier.TIER_2_SHARED_SAF,
            providerAuthority = null,
            initialRootId = null,
            primaryRelPath = listOf("mappings", "Android_GoldenAge_Pad.cfg"),
            secondaryRelPath = listOf("mappings", "Android_GoldenAge_Pad_Secondary.cfg"),
        ),
    )

    val ALL_SPECS: List<EmulatorMappingSpec> = TIER_1_SPECS + TIER_2_SPECS

    fun specForPackage(packageName: String): EmulatorMappingSpec? =
        ALL_SPECS.firstOrNull { it.packageName == packageName }

    /** Builds a direct-jump SAF tree intent using `DocumentsContract.buildRootUri` for verified Tier 1 providers. */
    fun buildDirectJumpSafIntent(spec: EmulatorMappingSpec): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
            val auth = spec.providerAuthority
            val rootId = spec.initialRootId
            if (auth != null && rootId != null) {
                val uri: Uri = DocumentsContract.buildRootUri(auth, rootId)
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, uri)
            }
        }

    /** Queries Android's PackageManager live to verify the installed emulator actually exports its DocumentsProvider. */
    fun hasExportedDocumentsProvider(context: Context, spec: EmulatorMappingSpec): Boolean {
        val expected = spec.providerAuthority ?: return false
        val intent = Intent(DocumentsContract.PROVIDER_INTERFACE).setPackage(spec.packageName)
        val providers = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.queryIntentContentProviders(
                intent,
                android.content.pm.PackageManager.ResolveInfoFlags.of(0L),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.queryIntentContentProviders(intent, 0)
        }
        return providers.any { it.providerInfo?.authority == expected && it.providerInfo?.exported == true }
    }

    /**
     * Classifies an existing config file into ABSENT, STOCK_DEFAULT, or USER_CUSTOMIZED (INV-915).
     * Defaults conservatively to USER_CUSTOMIZED whenever uncertain so custom controls stay protected.
     */
    fun classifyConfigText(specId: String, existingText: String?): Pair<MappingOrigin, String> {
        if (existingText == null) return MappingOrigin.ABSENT to "No mapping file exists yet"
        val trimmed = existingText.trim()
        if (trimmed.isEmpty()) return MappingOrigin.STOCK_DEFAULT to "Empty stock placeholder file"
        return when (specId) {
            "dolphin" -> {
                val hasUserBind = trimmed.contains("Buttons/", ignoreCase = true) ||
                    trimmed.contains("Main Stick/", ignoreCase = true) ||
                    trimmed.contains("Triggers/", ignoreCase = true)
                val isTouchOnly = trimmed.contains("Touchscreen", ignoreCase = true) && !hasUserBind
                if (isTouchOnly || !hasUserBind) {
                    MappingOrigin.STOCK_DEFAULT to "Stock Dolphin config with no gamepad bindings"
                } else {
                    MappingOrigin.USER_CUSTOMIZED to "Detected existing Dolphin gamepad/stick bindings"
                }
            }
            "ppsspp" -> {
                val nonEmpty = trimmed.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
                val isStockMinimal = nonEmpty.size <= 3 &&
                    nonEmpty.all { it == "[ControlMapping]" || it.startsWith("Pause") }
                if (isStockMinimal) {
                    MappingOrigin.STOCK_DEFAULT to "Stock minimal PPSSPP controls.ini (Pause only)"
                } else {
                    MappingOrigin.USER_CUSTOMIZED to "Detected custom PPSSPP controller mappings"
                }
            }
            "azahar" -> {
                val hasControls = trimmed.contains("[Controls]", ignoreCase = true) &&
                    (trimmed.contains("button_a", ignoreCase = true) ||
                        trimmed.contains("player_0_button_", ignoreCase = true))
                if (!hasControls) {
                    MappingOrigin.STOCK_DEFAULT to "Stock Azahar config without custom gamepad bindings"
                } else {
                    MappingOrigin.USER_CUSTOMIZED to "Detected custom gamepad bindings in Azahar config.ini"
                }
            }
            "retroarch" -> MappingOrigin.USER_CUSTOMIZED to "Existing RetroArch autoconfig file present"
            "cemu" -> {
                if (trimmed.contains("<entry>", ignoreCase = true)) {
                    MappingOrigin.USER_CUSTOMIZED to "Detected existing Cemu controller XML entries"
                } else {
                    MappingOrigin.STOCK_DEFAULT to "Empty Cemu controller XML"
                }
            }
            else -> MappingOrigin.USER_CUSTOMIZED to "Existing emulator mapping present (protected by default)"
        }
    }

    fun generateProfile(
        spec: EmulatorMappingSpec,
        pad: DetectedController?,
        layout: ControllerFaceLayout,
        isSecondary: Boolean,
    ): String {
        val devName = sanitizeDeviceName(pad?.name ?: "GoldenAge Generic Gamepad")
        val vid = pad?.vendorId ?: 0
        val pid = pad?.productId ?: 0
        val desc = pad?.descriptor?.ifBlank { "goldenage-generic-0" } ?: "goldenage-generic-0"
        val (south, east, west, north) = when (layout) {
            ControllerFaceLayout.XBOX -> FaceQuad(96, 97, 99, 100)
            ControllerFaceLayout.NINTENDO -> FaceQuad(97, 96, 100, 99)
        }
        return when (spec.id) {
            "dolphin" -> buildDolphinIni(devName, south, east, west, north, isSecondary)
            "retroarch" -> buildRetroArchAutoconfig(devName, vid, pid, south, east, west, north)
            "cemu" -> buildCemuXml(devName, desc, south, east, west, north)
            "ppsspp" -> buildPpssppIni(south, east, west, north)
            "azahar" -> buildAzaharIni(south, east, west, north)
            "flycast" -> buildFlycastCfg(devName, south, east, west, north)
            else -> buildGenericIni(spec.label, devName, vid, pid, south, east, west, north)
        }
    }

    /**
     * Merges a generated `[Controls]` INI block into an existing multi-section `config.ini` (such as Azahar)
     * without disturbing `[Renderer]`, `[Audio]`, `[System]`, or any other user settings (INV-915).
     */
    fun mergeIntoExistingConfig(specId: String, existingText: String?, generatedProfile: String): String {
        if (specId != "azahar" || existingText.isNullOrBlank()) return generatedProfile
        val lines = existingText.lines()
        val out = ArrayList<String>(lines.size + 32)
        var inControls = false
        var replaced = false
        for (line in lines) {
            val trimmed = line.trim()
            val isHeader = trimmed.startsWith("[") && trimmed.endsWith("]")
            if (isHeader) {
                if (trimmed.equals("[Controls]", ignoreCase = true)) {
                    inControls = true
                    if (!replaced) {
                        out.add(generatedProfile.trimEnd())
                        replaced = true
                    }
                    continue
                } else if (inControls) {
                    inControls = false
                }
            }
            if (!inControls) out.add(line)
        }
        if (!replaced) {
            if (out.isNotEmpty() && out.last().isNotBlank()) out.add("")
            out.add(generatedProfile.trimEnd())
        }
        return out.joinToString("\n") + "\n"
    }

    private data class FaceQuad(val south: Int, val east: Int, val west: Int, val north: Int)

    private fun buildDolphinIni(
        devName: String,
        south: Int,
        east: Int,
        west: Int,
        north: Int,
        isSecondary: Boolean,
    ): String {
        val section = if (isSecondary) "[Profile]" else "[GCPad1]"
        val dev = "Android/0/$devName"
        return """
            # Generated by Goldenage Retro (Non-Destructive Controller Profile)
            $section
            Device = $dev
            Options/Always Connected = True
            Buttons/A = `$dev:Button ${btnName(east)}`
            Buttons/B = `$dev:Button ${btnName(south)}`
            Buttons/X = `$dev:Button ${btnName(north)}`
            Buttons/Y = `$dev:Button ${btnName(west)}`
            Buttons/Z = `$dev:Button R1`
            Buttons/Start = `$dev:Start`
            Main Stick/Up = `$dev:Axis 1-`
            Main Stick/Down = `$dev:Axis 1+`
            Main Stick/Left = `$dev:Axis 0-`
            Main Stick/Right = `$dev:Axis 0+`
            C-Stick/Up = `$dev:Axis 14-`
            C-Stick/Down = `$dev:Axis 14+`
            C-Stick/Left = `$dev:Axis 11-`
            C-Stick/Right = `$dev:Axis 11+`
            Triggers/L = `$dev:Button L2` | `$dev:Axis 22+`
            Triggers/R = `$dev:Button R2` | `$dev:Axis 23+`
            Triggers/L-Analog = `$dev:Axis 22+`
            Triggers/R-Analog = `$dev:Axis 23+`
            D-Pad/Up = `$dev:Axis 16-`
            D-Pad/Down = `$dev:Axis 16+`
            D-Pad/Left = `$dev:Axis 15-`
            D-Pad/Right = `$dev:Axis 15+`
        """.trimIndent() + "\n"
    }

    private fun buildRetroArchAutoconfig(
        devName: String,
        vid: Int,
        pid: Int,
        south: Int,
        east: Int,
        west: Int,
        north: Int,
    ): String = """
        # Generated by Goldenage Retro (RetroArch Autoconfig - zero retroarch.cfg edits)
        input_driver = "android"
        input_device = "$devName"
        input_vendor_id = "$vid"
        input_product_id = "$pid"
        input_b_btn = "$south"
        input_a_btn = "$east"
        input_y_btn = "$west"
        input_x_btn = "$north"
        input_l_btn = "102"
        input_r_btn = "103"
        input_l2_btn = "104"
        input_r2_btn = "105"
        input_l3_btn = "106"
        input_r3_btn = "107"
        input_start_btn = "108"
        input_select_btn = "109"
        input_up_btn = "19"
        input_down_btn = "20"
        input_left_btn = "21"
        input_right_btn = "22"
        input_l_x_plus_axis = "+0"
        input_l_x_minus_axis = "-0"
        input_l_y_plus_axis = "+1"
        input_l_y_minus_axis = "-1"
        input_r_x_plus_axis = "+11"
        input_r_x_minus_axis = "-11"
        input_r_y_plus_axis = "+14"
        input_r_y_minus_axis = "-14"
    """.trimIndent() + "\n"

    private fun buildCemuXml(
        devName: String,
        desc: String,
        south: Int,
        east: Int,
        west: Int,
        north: Int,
    ): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <emulated_controller>
          <type>Wii U GamePad</type>
          <controller>
            <api>Android</api>
            <uuid>${escapeXml(desc)}</uuid>
            <display_name>${escapeXml(devName)}</display_name>
            <mappings>
              <entry><mapping>1</mapping><button>$east</button></entry>
              <entry><mapping>2</mapping><button>$south</button></entry>
              <entry><mapping>3</mapping><button>$north</button></entry>
              <entry><mapping>4</mapping><button>$west</button></entry>
              <entry><mapping>5</mapping><button>102</button></entry>
              <entry><mapping>6</mapping><button>103</button></entry>
              <entry><mapping>7</mapping><button>104</button></entry>
              <entry><mapping>8</mapping><button>105</button></entry>
              <entry><mapping>9</mapping><button>108</button></entry>
              <entry><mapping>10</mapping><button>109</button></entry>
            </mappings>
          </controller>
        </emulated_controller>
    """.trimIndent() + "\n"

    private fun buildPpssppIni(south: Int, east: Int, west: Int, north: Int): String = """
        # Generated by Goldenage Retro (PPSSPP Controls Preset)
        [ControlMapping]
        Cross = 10-$south
        Circle = 10-$east
        Square = 10-$west
        Triangle = 10-$north
        Up = 10-19,10-4033
        Down = 10-20,10-4032
        Left = 10-21,10-4031
        Right = 10-22,10-4030
        Start = 10-108
        Select = 10-109
        L = 10-102
        R = 10-103
        An.Up = 10-4003
        An.Down = 10-4002
        An.Left = 10-4001
        An.Right = 10-4000
    """.trimIndent() + "\n"

    private fun buildAzaharIni(south: Int, east: Int, west: Int, north: Int): String = """
        # Generated by Goldenage Retro (Azahar 3DS Controls Preset)
        [Controls]
        button_a = "engine:gamepad,code:$east"
        button_b = "engine:gamepad,code:$south"
        button_x = "engine:gamepad,code:$north"
        button_y = "engine:gamepad,code:$west"
        button_l = "engine:gamepad,code:102"
        button_r = "engine:gamepad,code:103"
        button_zl = "engine:gamepad,code:104"
        button_zr = "engine:gamepad,code:105"
        button_select = "engine:gamepad,code:109"
        button_start = "engine:gamepad,code:108"
        dpad_up = "engine:gamepad,axis:16,threshold:0.5,direction:-1"
        dpad_down = "engine:gamepad,axis:16,threshold:0.5,direction:1"
        dpad_left = "engine:gamepad,axis:15,threshold:0.5,direction:-1"
        dpad_right = "engine:gamepad,axis:15,threshold:0.5,direction:1"
        circlepad_up = "engine:gamepad,axis:1,threshold:0.5,direction:-1"
        circlepad_down = "engine:gamepad,axis:1,threshold:0.5,direction:1"
        circlepad_left = "engine:gamepad,axis:0,threshold:0.5,direction:-1"
        circlepad_right = "engine:gamepad,axis:0,threshold:0.5,direction:1"
    """.trimIndent() + "\n"

    private fun buildFlycastCfg(
        devName: String,
        south: Int,
        east: Int,
        west: Int,
        north: Int,
    ): String = """
        [analog]
        bind0 = 0-:btn_analog_left
        bind1 = 0+:btn_analog_right
        bind2 = 1-:btn_analog_up
        bind3 = 1+:btn_analog_down
        bind4 = 17+:btn_trigger_left
        bind5 = 18+:btn_trigger_right

        [digital]
        bind0 = $east:btn_a
        bind1 = $south:btn_b
        bind2 = $north:btn_x
        bind3 = $west:btn_y
        bind4 = 108:btn_start
        bind5 = 109:btn_menu
        bind6 = 19:btn_dpad1_up
        bind7 = 20:btn_dpad1_down
        bind8 = 21:btn_dpad1_left
        bind9 = 22:btn_dpad1_right

        [emulator]
        dead_zone = 10
        mapping_name = $devName
        saturation = 100
        version = 3
    """.trimIndent() + "\n"

    private fun buildGenericIni(
        label: String,
        devName: String,
        vid: Int,
        pid: Int,
        south: Int,
        east: Int,
        west: Int,
        north: Int,
    ): String = """
        # Generated by Goldenage Retro ($label)
        [Controls]
        device = $devName
        vendor_id = $vid
        product_id = $pid
        south = $south
        east = $east
        west = $west
        north = $north
    """.trimIndent() + "\n"

    private fun btnName(code: Int): String = when (code) {
        96 -> "A"
        97 -> "B"
        99 -> "X"
        100 -> "Y"
        else -> code.toString()
    }

    private fun sanitizeDeviceName(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9 ._\\-]"), "").trim().ifEmpty { "Generic Gamepad" }.take(64)

    private fun escapeXml(value: String): String =
        value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
