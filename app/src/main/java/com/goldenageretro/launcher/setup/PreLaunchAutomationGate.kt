/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import com.goldenageretro.launcher.controls.EmulatorMappingSpec
import com.goldenageretro.launcher.update.CachedEmulatorRelease
import com.goldenageretro.launcher.update.DeviceSetupDecisions
import com.goldenageretro.launcher.update.EmulatorAutomationRecord
import com.goldenageretro.launcher.update.EmulatorInstallChannel
import com.goldenageretro.launcher.update.EmulatorMappingStatus
import com.goldenageretro.launcher.update.EmulatorReleaseEntry

/**
 * Pure offline-first pre-launch decision evaluated BEFORE [com.goldenageretro.launcher.launch.GameLauncher]
 * records a dispatch (INV-177, INV-913, INV-915, INV-918, INV-919).
 */
internal sealed interface PreLaunchGateDecision {
    /** Fast path: launch the game immediately with zero interruption and zero network calls. */
    data object ProceedImmediately : PreLaunchGateDecision

    /** First launch (or reinstall recovery) of a Tier 1 emulator whose controls are not yet mapped. */
    data class OfferFirstLaunchMapping(
        val spec: EmulatorMappingSpec,
    ) : PreLaunchGateDecision

    /** Cached verified upstream update is available and the user has not dismissed it. */
    data class OfferUpdate(
        val entry: EmulatorReleaseEntry,
        val installedVersion: String,
        val latestVersion: String,
        val managedByPlayStore: Boolean,
    ) : PreLaunchGateDecision
}

/**
 * Pure, strictly non-blocking pre-launch gate evaluator (INV-177, INV-913, INV-918, INV-919).
 *
 * Reads ONLY local records and cached release metadata — never initiates network requests so
 * offline handheld launches remain instant.
 */
internal object PreLaunchAutomationGate {

    fun evaluate(
        record: EmulatorAutomationRecord,
        mappingSpec: EmulatorMappingSpec?,
        mappingProviderAvailable: Boolean,
        currentFirstInstallTime: Long,
        hasPersistedSafGrant: Boolean,
        catalogEntry: EmulatorReleaseEntry?,
        installedVersionName: String?,
        installedCertSha256: String?,
        cachedRelease: CachedEmulatorRelease?,
    ): PreLaunchGateDecision {
        // 1. First-launch (or post-reinstall) Tier 1 controller mapping offer (INV-915, INV-919).
        if (mappingSpec != null && mappingProviderAvailable) {
            val effective = DeviceSetupDecisions.effectiveMappingStatus(
                record = record,
                currentFirstInstallTime = currentFirstInstallTime,
                hasPersistedSafGrant = hasPersistedSafGrant,
            )
            if (effective == EmulatorMappingStatus.NEVER_PROMPTED) {
                return PreLaunchGateDecision.OfferFirstLaunchMapping(mappingSpec)
            }
        }

        // 2. Cached verified upstream emulator update offer (INV-913, INV-916, INV-918).
        if (catalogEntry != null && !installedVersionName.isNullOrBlank()) {
            val shouldOffer = DeviceSetupDecisions.shouldOfferPreLaunchUpdate(
                record = record,
                installedVersionName = installedVersionName,
                cachedRelease = cachedRelease,
            )
            if (shouldOffer && cachedRelease != null) {
                val managedByPlay = catalogEntry.channel == EmulatorInstallChannel.GOOGLE_PLAY_ONLY ||
                    (installedCertSha256 != null &&
                        installedCertSha256.lowercase() in catalogEntry.playStoreCertSha256Allowlist)
                return PreLaunchGateDecision.OfferUpdate(
                    entry = catalogEntry,
                    installedVersion = installedVersionName,
                    latestVersion = cachedRelease.latestVersionName,
                    managedByPlayStore = managedByPlay,
                )
            }
        }

        return PreLaunchGateDecision.ProceedImmediately
    }
}
