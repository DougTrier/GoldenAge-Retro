/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.controls

import com.goldenageretro.hardware.DetectedController
import com.goldenageretro.launcher.update.EmulatorAutomationRecord

/** Resolve a reviewed relative filename without letting a picker or a stored receipt name arbitrary files. */
internal object ControllerDestinations {
    // RetroArch scans every *.cfg beside the selected driver. A second matching cfg can become
    // active even if the user expressly kept their own controls. Keep the canonical cfg for old receipts.
    private val passivePreset = listOf("autoconfig", "android", "GoldenAge_Pad_Secondary.preset")

    fun retroArch(spec: EmulatorMappingSpec) = spec.id == "retroarch" || spec.id == "retroarch32"

    fun legacyLiveProfile(spec: EmulatorMappingSpec): EmulatorMappingSpec? {
        if (!retroArch(spec) || spec.secondaryRelPath != passivePreset) return null
        return EmulatorMappingProfiles.specForPackage(spec.packageName)
    }

    /** The third document cannot be an alias of the primary, the other preset, or a new backup. */
    fun otherPresetPath(spec: EmulatorMappingSpec): List<String>? {
        if (!retroArch(spec)) return null
        return legacyLiveProfile(spec)?.secondaryRelPath ?: passivePreset
    }

    private fun rootedPsp(spec: EmulatorMappingSpec) = spec.copy(
        primaryRelPath = spec.primaryRelPath.drop(1),
        secondaryRelPath = spec.secondaryRelPath.drop(1),
    )

    private fun flycast(spec: EmulatorMappingSpec, leaf: String) =
        spec.copy(primaryRelPath = listOf("mappings", leaf))

    fun isKnown(spec: EmulatorMappingSpec): Boolean {
        val base = EmulatorMappingProfiles.includingRestore(spec.packageName) ?: return false
        if (base == spec) return true
        return when {
            retroArch(base) -> spec == base.copy(secondaryRelPath = passivePreset)
            EmulatorMappingProfiles.isPpsspp(base.id) -> spec == rootedPsp(base)
            base.id == "flycast" -> {
                val leaf = spec.primaryRelPath.lastOrNull() ?: return false
                FlycastControllerProfile.isPrimaryFileName(leaf) && spec == flycast(base, leaf)
            }
            else -> false
        }
    }

    /** A provider-wide grant can point to a child such as Config or autoconfig instead of its root. */
    fun acceptsRoot(spec: EmulatorMappingSpec, treeId: String): Boolean {
        val root = treeId.trimEnd('/')
        return when (spec.id) {
            "dolphin", "cemu" -> root == "root"
            "retroarch", "retroarch32" -> isCoreDataRoot(root, spec.packageName)
            else -> spec.providerAuthority == null
        }
    }

    /** Only the provider's private Core Data root, including secondary users and adopted storage. */
    private fun isCoreDataRoot(root: String, pkg: String): Boolean {
        val path = root.split('/')
        if (path.first() != "" || path.last() != pkg) return false
        if (path == listOf("", "data", "data", pkg)) return true
        val volume = path.dropLast(3)
        val internal = volume == listOf("", "data")
        val adopted = volume.size == 4 && volume[1] == "mnt" && volume[2] == "expand" &&
            volume[3].isNotBlank() && volume[3] !in listOf(".", "..")
        if (!internal && !adopted) return false
        return path[path.size - 3] == "user" && path[path.size - 2].toIntOrNull()?.let {
            it >= 0 && it.toString() == path[path.size - 2]
        } == true
    }

    /** Resolve using the actual memory-stick root or connected pad. Never guess from a display label. */
    fun forWrite(
        base: EmulatorMappingSpec,
        treeId: String,
        pad: DetectedController?,
        connected: List<DetectedController>,
    ): EmulatorMappingSpec {
        require(EmulatorMappingProfiles.specForPackage(base.packageName) == base)
        return when {
            retroArch(base) -> base.copy(secondaryRelPath = passivePreset)
            EmulatorMappingProfiles.isPpsspp(base.id) -> {
                val folder = treeId.substringAfter(':').trimEnd('/').substringAfterLast('/')
                if (folder.equals("PSP", ignoreCase = true)) rootedPsp(base) else base
            }
            base.id == "flycast" -> {
                val name = requireNotNull(FlycastControllerProfile.uniquePrimaryFileName(pad, connected))
                flycast(base, name)
            }
            else -> base
        }
    }

    /** A recovery may follow a reboot with a different controller attached. Old receipts had fixed paths. */
    fun forRecovery(base: EmulatorMappingSpec, record: EmulatorAutomationRecord): EmulatorMappingSpec {
        require(record.packageName == base.packageName)
        val saved = primaryForRecovery(base, record)
        val extra = record.controlsSecondaryPath ?: return saved
        if (extra == saved.secondaryRelPath.joinToString("/")) return saved
        require(retroArch(saved) && extra == passivePreset.joinToString("/"))
        return saved.copy(secondaryRelPath = passivePreset)
    }

    private fun primaryForRecovery(base: EmulatorMappingSpec, record: EmulatorAutomationRecord): EmulatorMappingSpec {
        val path = record.controlsPrimaryPath ?: return base
        if (path == base.primaryRelPath.joinToString("/")) return base
        if (base.id == "flycast") {
            return flycast(base, requireNotNull(FlycastControllerProfile.storedPrimaryFileName(path)))
        }
        require(EmulatorMappingProfiles.isPpsspp(base.id) && path == "SYSTEM/controls.ini")
        return rootedPsp(base)
    }
}
