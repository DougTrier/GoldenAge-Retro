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
import android.os.Process
import android.provider.DocumentsContract
import androidx.annotation.StringRes
import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.hardware.DetectedController
import com.goldenageretro.launcher.R
import com.goldenageretro.launcher.launch.RetroArchCoreAccessContract
import com.goldenageretro.launcher.launch.RetroArchCoreAccessRequest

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
    @StringRes val systemsSummary: Int,
    val tier: MappingDeliveryTier,
    val providerAuthority: String?,
    val initialRootId: String?,
    val primaryRelPath: List<String>,
    val secondaryRelPath: List<String>,
    // Android's storage provider can append .txt to .ini and .cfg when given text/plain.
    val mimeType: String = "application/octet-stream",
)

object EmulatorMappingProfiles {

    private val retroArch = EmulatorMappingSpec(
        id = "retroarch",
        label = "RetroArch (64-bit)",
        packageName = "com.retroarch.aarch64",
        systemsSummary = R.string.device_setup_summary_retroarch,
        tier = MappingDeliveryTier.TIER_1_DOCUMENTS_PROVIDER,
        providerAuthority = "com.retroarch.aarch64.documents",
        // The root ID contains the Android user number. Do not hard-code a particular profile.
        initialRootId = null,
        primaryRelPath = listOf("autoconfig", "android", "GoldenAge_Pad.cfg"),
        secondaryRelPath = listOf("autoconfig", "android", "GoldenAge_Pad_Secondary.cfg"),
    )

    val TIER_1_SPECS: List<EmulatorMappingSpec> = listOf(
        retroArch,
        EmulatorMappingSpec(
            id = "dolphin",
            label = "Dolphin Emulator",
            packageName = "org.dolphinemu.dolphinemu",
            systemsSummary = R.string.device_setup_summary_dolphin,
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
            systemsSummary = R.string.device_setup_summary_cemu,
            tier = MappingDeliveryTier.TIER_1_DOCUMENTS_PROVIDER,
            providerAuthority = "info.cemu.cemu.provider",
            initialRootId = "root",
            primaryRelPath = listOf("controllerProfiles", "controller0.xml"),
            secondaryRelPath = listOf("controllerProfiles", "GoldenAge_Gamepad.xml"),
            mimeType = "application/xml",
        ),
        // Append editions so an existing setup checkpoint still points at the same earlier target.
        retroArch.copy(
            id = "retroarch32",
            label = "RetroArch (32-bit)",
            packageName = "com.retroarch.ra32",
            providerAuthority = "com.retroarch.ra32.documents",
        ),
    )

    private val ppsspp = EmulatorMappingSpec(
        id = "ppsspp",
        label = "PPSSPP",
        packageName = "org.ppsspp.ppsspp",
        systemsSummary = R.string.device_setup_summary_psp,
        tier = MappingDeliveryTier.TIER_2_SHARED_SAF,
        providerAuthority = null,
        initialRootId = null,
        primaryRelPath = listOf("PSP", "SYSTEM", "controls.ini"),
        secondaryRelPath = listOf("PSP", "SYSTEM", "controls-goldenage-preset.ini"),
    )

    // Older builds offered a generic Controls section. Android Azahar uses its own input settings.
    // Keep this destination solely for users who need to restore an earlier backup.
    private val azaharRestore = EmulatorMappingSpec(
        id = "azahar",
        label = "Azahar",
        packageName = "org.azahar_emu.azahar",
        systemsSummary = R.string.device_setup_summary_azahar,
        tier = MappingDeliveryTier.TIER_2_SHARED_SAF,
        providerAuthority = null,
        initialRootId = null,
        primaryRelPath = listOf("Azahar", "config", "config.ini"),
        secondaryRelPath = listOf("Azahar", "config", "goldenage-controls-preset.ini"),
    )

    val TIER_2_SPECS: List<EmulatorMappingSpec> = listOf(
        ppsspp,
        ppsspp.copy(id = "ppssppgold", label = "PPSSPP Gold", packageName = "org.ppsspp.ppssppgold"),
        ppsspp.copy(id = "ppsspplegacy", label = "PPSSPP Legacy", packageName = "org.ppsspp.ppsspplegacy"),
        EmulatorMappingSpec(
            id = "flycast",
            label = "Flycast",
            packageName = "com.flycast.emulator",
            systemsSummary = R.string.device_setup_summary_flycast,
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

    /** A standalone emulator may launch more systems than its reviewed controller profile covers. */
    internal fun specForPlatform(packageName: String, platformId: String): EmulatorMappingSpec? =
        specForPackage(packageName)?.takeIf {
            when (it.id) {
                "dolphin" -> platformId == "gamecube"
                "flycast" -> platformId == "dreamcast"
                else -> true
            }
        }

    internal fun includingRestore(packageName: String): EmulatorMappingSpec? =
        specForPackage(packageName) ?: azaharRestore.takeIf { it.packageName == packageName }

    internal fun isPpsspp(id: String) = id == "ppsspp" || id == "ppssppgold" || id == "ppsspplegacy"

    fun buildDirectJumpSafIntent(spec: EmulatorMappingSpec): Intent =
        buildDirectJumpSafIntent(spec, null)

    /** EXTRA_INITIAL_URI needs a document or tree URI. A provider root URI is a different address. */
    internal fun buildDirectJumpSafIntent(spec: EmulatorMappingSpec, hint: RetroArchCoreAccessRequest?): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
            val auth = spec.providerAuthority
            val rootId = if (ControllerDestinations.retroArch(spec)) verifiedCoreDataRoot(spec, hint)
                else spec.initialRootId
            if (auth != null && rootId != null) {
                val uri: Uri = DocumentsContract.buildDocumentUri(auth, rootId)
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, uri)
            }
        }

    /** Core verification starts at cores. Controller setup needs its parent, the same edition's Core Data. */
    private fun verifiedCoreDataRoot(spec: EmulatorMappingSpec, hint: RetroArchCoreAccessRequest?): String? {
        if (hint == null || hint.packageName != spec.packageName || hint.authority != spec.providerAuthority ||
            hint.installationFingerprint.isBlank()) return null
        val user = RetroArchCoreAccessContract.userOf(Process.myUid())
        val cores = RetroArchCoreAccessContract.coresDirectory(hint.dataDir, hint.packageName, user) ?: return null
        if (hint.initialUri != DocumentsContract.buildDocumentUri(hint.authority, cores)) return null
        return hint.dataDir.takeIf { ControllerDestinations.acceptsRoot(spec, it) }
    }

    // Dolphin advertised FLAG_SUPPORTS_IS_CHILD in release 2512 (and official dev builds YYMM-NNN like 2609-81).
    // Older exports cannot appear in ACTION_OPEN_DOCUMENT_TREE; custom forks stay rejected (INV-ONB-11).
    private val dolphinRelease = Regex("""([2-9][0-9](?:0[1-9]|1[0-2]))(?:[a-z]|-[0-9]{1,6})?""")

    internal fun canRequestControllerTree(spec: EmulatorMappingSpec, version: String?): Boolean {
        if (spec.id != "dolphin") return true
        val release = dolphinRelease.matchEntire(version.orEmpty()) ?: return false
        return release.groupValues[1].toInt() >= 2512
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
        return providers.any {
            val info = it.providerInfo ?: return@any false
            info.packageName == spec.packageName && info.authority == expected && info.exported
        }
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
            "dolphin" -> MappingOrigin.USER_CUSTOMIZED to "Existing Dolphin controller settings"
            "ppsspp", "ppssppgold", "ppsspplegacy" -> {
                if (PpssppControllerProfile.isStock(existingText)) {
                    MappingOrigin.STOCK_DEFAULT to "Minimal PPSSPP controls placeholder"
                } else {
                    MappingOrigin.USER_CUSTOMIZED to "Existing PPSSPP controller mappings"
                }
            }
            "azahar" -> {
                val hasControls = trimmed.contains("[Controls]", ignoreCase = true)
                if (!hasControls) {
                    MappingOrigin.STOCK_DEFAULT to "Stock Azahar config without custom gamepad bindings"
                } else {
                    MappingOrigin.USER_CUSTOMIZED to "Detected custom gamepad bindings in Azahar config.ini"
                }
            }
            "retroarch" -> MappingOrigin.USER_CUSTOMIZED to "Existing RetroArch autoconfig file present"
            "cemu" -> MappingOrigin.USER_CUSTOMIZED to "Existing Cemu controller XML"
            else -> MappingOrigin.USER_CUSTOMIZED to "Existing emulator mapping present (protected by default)"
        }
    }

    fun generateProfile(
        spec: EmulatorMappingSpec,
        pad: DetectedController?,
        layout: ControllerFaceLayout,
        isSecondary: Boolean,
    ): String {
        val (south, east, west, north) = when (layout) {
            ControllerFaceLayout.XBOX -> FaceQuad(96, 97, 99, 100)
            ControllerFaceLayout.NINTENDO -> FaceQuad(97, 96, 100, 99)
        }
        return when (spec.id) {
            "dolphin" -> DolphinControllerProfile.generate(pad, layout, isSecondary)
            "retroarch", "retroarch32" -> RetroArchControllerProfile.generate(pad, layout)
            "cemu" -> CemuControllerProfile.generate(pad, layout)
            "ppsspp", "ppssppgold", "ppsspplegacy" -> PpssppControllerProfile.generate(south, east, west, north)
            "flycast" -> FlycastControllerProfile.generate(pad, layout)
            else -> throw IllegalArgumentException("No reviewed controller profile for this target.")
        }
    }

    /**
     * Replace only the chosen INI section, keeping other players and unrelated settings (INV-915).
     */
    fun mergeIntoExistingConfig(specId: String, existingText: String?, generatedProfile: String): String {
        if (isPpsspp(specId)) return PpssppControllerProfile.merge(existingText, generatedProfile)
        if (existingText.isNullOrBlank()) return generatedProfile
        val targetSection = when (specId) {
            "azahar" -> "[Controls]"
            "dolphin" -> "[GCPad1]"
            else -> return generatedProfile
        }
        val bom = if (existingText.startsWith('\uFEFF')) "\uFEFF" else ""
        val newline = if ("\r\n" in existingText) "\r\n" else "\n"
        val lines = existingText.removePrefix(bom).lines()
        val block = generatedProfile.trimEnd().lines().joinToString(newline)
        val marker = block.lineSequence().firstOrNull()?.takeIf { it.startsWith("# Generated by Goldenage Retro") }
        val out = ArrayList<String>(lines.size + 32)
        var inControls = false
        var replaced = false
        for (line in lines) {
            val trimmed = line.trim()
            val isHeader = trimmed.startsWith("[") && ']' in trimmed
            if (isHeader) {
                if (trimmed.startsWith(targetSection, ignoreCase = true)) {
                    inControls = true
                    if (!replaced) {
                        if (marker != null && out.lastOrNull() == marker) out.removeAt(out.lastIndex)
                        out.add(block)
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
            out.add(block)
        }
        val result = bom + out.joinToString(newline)
        return if (result.endsWith(newline)) result else result + newline
    }

    private data class FaceQuad(val south: Int, val east: Int, val west: Int, val north: Int)
}
