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
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.launcher.update.CachedEmulatorRelease
import com.goldenageretro.launcher.update.DeviceSetupDecisions
import com.goldenageretro.launcher.update.EmulatorAutomationRecord
import com.goldenageretro.launcher.update.EmulatorInstallChannel
import com.goldenageretro.launcher.update.EmulatorMappingStatus
import com.goldenageretro.launcher.update.EmulatorReleaseEntry
import kotlinx.coroutines.CancellationException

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
        private val offered: EmulatorAutomationRecord,
        val installation: String? = null,
        val installedAt: Long = 0L,
    ) : PreLaunchGateDecision {
        /** A revoked grant or reinstall can reopen a previously mapped offer. Ignore stale dialogs. */
        fun decline(current: EmulatorAutomationRecord): EmulatorAutomationRecord {
            val expected = offered.copy(
                updatePolicy = current.updatePolicy, dismissedUpdateVersion = current.dismissedUpdateVersion,
            )
            if (current.controlsPending || current != expected) return current
            return current.copy(mappingStatus = EmulatorMappingStatus.DONT_ASK_AGAIN)
        }
    }

    /** Cached verified upstream update is available and the user has not dismissed it. */
    data class OfferUpdate(
        val entry: EmulatorReleaseEntry,
        val installedVersion: String,
        val latestVersion: String,
        val managedByPlayStore: Boolean,
        val installation: String? = null,
    ) : PreLaunchGateDecision
}

/** One Play press. Only its own verified choices can acquire a prompt or resume after one. */
internal class PreLaunchReview(private val resumed: RouteChoices? = null) {
    private var pending: Pair<RouteChoices, PreLaunchGateDecision>? = null

    fun allows(choices: RouteChoices, evaluate: (String) -> PreLaunchGateDecision): Boolean {
        val option = choices.directPlayOption ?: return false
        if (resumed != null) {
            val shown = resumed.directPlayOption ?: return false
            return choices.preferences == resumed.preferences && option.routeId == shown.routeId &&
                option.packageName == shown.packageName && option.fingerprint == shown.fingerprint
        }
        return checkOffer(choices, option, evaluate)
    }

    /** Called after the launcher verifies the saved receipt. Ask can have a current, explicitly chosen route. */
    fun allowsConfirmed(
        choices: RouteChoices,
        picked: RouteOption,
        evaluate: (String) -> PreLaunchGateDecision,
    ): Boolean {
        val option = choices.options.singleOrNull {
            it.current && it.routeId == picked.routeId && it.packageName == picked.packageName &&
                it.fingerprint != null && it.fingerprint == picked.fingerprint
        } ?: return false
        return checkOffer(choices, option, evaluate)
    }

    private fun checkOffer(
        choices: RouteChoices,
        option: RouteOption,
        evaluate: (String) -> PreLaunchGateDecision,
    ): Boolean {
        val decision = try {
            evaluate(option.packageName)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Optional local setup could not be read. The launcher's normal dispatch checks still run.
            return true
        }
        if (decision == PreLaunchGateDecision.ProceedImmediately) return true
        pending = choices to decision
        return false
    }

    fun offerFor(choices: RouteChoices): PreLaunchGateDecision? = pending?.takeIf { it.first === choices }?.second
}

/**
 * Pure, strictly non-blocking pre-launch gate evaluator (INV-177, INV-913, INV-918, INV-919).
 *
 * Reads ONLY local records and cached release metadata — never initiates network requests so
 * offline handheld launches remain instant.
 */
internal object PreLaunchAutomationGate {

    fun mappingForPlatform(packageName: String, platformId: String): EmulatorMappingSpec? =
        EmulatorMappingProfiles.specForPlatform(packageName, platformId)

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
        if (mappingSpec != null && mappingProviderAvailable && currentFirstInstallTime > 0L) {
            val effective = DeviceSetupDecisions.effectiveMappingStatus(
                record = record,
                currentFirstInstallTime = currentFirstInstallTime,
                hasPersistedSafGrant = hasPersistedSafGrant,
            )
            if (effective == EmulatorMappingStatus.NEVER_PROMPTED) {
                return PreLaunchGateDecision.OfferFirstLaunchMapping(
                    mappingSpec, record, installedAt = currentFirstInstallTime,
                )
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
