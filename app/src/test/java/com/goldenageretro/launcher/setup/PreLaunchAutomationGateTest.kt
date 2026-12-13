/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.setup

import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.launcher.update.CachedEmulatorRelease
import com.goldenageretro.launcher.update.EmulatorAutomationRecord
import com.goldenageretro.launcher.update.EmulatorMappingStatus
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.launcher.update.PreLaunchUpdatePolicy
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import java.util.UUID
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for offline-first pre-launch gate decisions (INV-177, INV-913, INV-918, INV-919). */
class PreLaunchAutomationGateTest {

    private val dolphinSpec = EmulatorMappingProfiles.specForPackage("org.dolphinemu.dolphinemu")
    private val dolphinEntry = EmulatorUpdateCatalog.entryForPackage("org.dolphinemu.dolphinemu")

    private val absent = LaunchPreference(null, null, null, 0)
    private val snapshot = LaunchChoiceSnapshot(UUID(1, 1), 1, "game", "gamecube", UUID(2, 2), 1, absent, absent)
    private val dolphin = RouteOption(
        "dolphin", "Dolphin", false, "installation", packageName = requireNotNull(dolphinSpec).packageName,
    )

    private fun installed(option: RouteOption = dolphin, preferences: LaunchChoiceSnapshot = snapshot) =
        RouteChoices(preferences, listOf(option), RouteChoiceReason.SingleEmulator)

    @Test fun oneInstalledEditionPausesOnlyItsOwnPressAndResumesWithoutAnotherProbe() {
        val shown = installed()
        val review = PreLaunchReview()
        val offer = PreLaunchGateDecision.OfferFirstLaunchMapping(
            requireNotNull(dolphinSpec), EmulatorAutomationRecord(dolphin.packageName),
        )
        assertFalse(review.allows(shown) { pkg ->
            assertEquals(dolphin.packageName, pkg)
            offer
        })
        assertSame(offer, review.offerFor(shown))
        assertNull(review.offerFor(installed()))
        var probes = 0
        val proceed = PreLaunchReview(shown)
        assertTrue(proceed.allows(installed(dolphin.copy(label = "Translated"))) { probes++; offer })
        assertEquals(0, probes)
        assertFalse(PreLaunchReview().allows(installed()) { probes++; offer })
        assertEquals(1, probes)
    }

    @Test fun aChangedInstallationCoreEditionOrPreferenceRequiresAnotherChoiceAfterTheOffer() {
        val proceed = PreLaunchReview(installed())
        var probes = 0
        val choices = listOf(
            installed(dolphin.copy(fingerprint = "updated")),
            installed(dolphin.copy(routeId = "other")),
            installed(dolphin.copy(packageName = "other")),
            installed(preferences = snapshot.copy(game = absent.copy(revision = 1))),
            installed(preferences = snapshot.copy(system = absent.copy(askEveryTime = true))),
            RouteChoices(snapshot, listOf(dolphin), RouteChoiceReason.InstallationChanged),
        )
        for (changed in choices) {
            assertFalse(proceed.allows(changed) { probes++; PreLaunchGateDecision.ProceedImmediately })
            assertNull(proceed.offerFor(changed))
        }
        assertEquals(0, probes)
    }

    @Test fun optionalLocalSetupFailureLeavesNormalDispatchChecksInCharge() {
        val review = PreLaunchReview()
        val choices = installed()
        assertTrue(review.allows(choices) { throw SecurityException() })
        assertNull(review.offerFor(choices))
    }

    @Test(expected = CancellationException::class)
    fun cancellingSetupCannotContinuePlay() {
        PreLaunchReview().allows(installed()) { throw CancellationException() }
    }

    @Test
    fun dolphinOnlyOffersPlayerOneForGameCubeAndKeepsWiiUpdateChecks() {
        val pkg = requireNotNull(dolphinSpec).packageName
        assertEquals(dolphinSpec, PreLaunchAutomationGate.mappingForPlatform(pkg, "gamecube"))
        val wii = PreLaunchAutomationGate.mappingForPlatform(pkg, "wii")
        assertEquals(null, wii)
        val record = EmulatorAutomationRecord(pkg)
        val cached = CachedEmulatorRelease(pkg, "2609", 2609L, "dolphin.apk", null, 5_000L)
        fun launch(update: CachedEmulatorRelease?) = PreLaunchAutomationGate.evaluate(
            record, wii, true, 1_000L, false, dolphinEntry, "2606", null, update,
        )
        assertEquals(PreLaunchGateDecision.ProceedImmediately, launch(null))
        assertTrue(launch(cached) is PreLaunchGateDecision.OfferUpdate)
        for (spec in EmulatorMappingProfiles.TIER_1_SPECS.filterNot { it == dolphinSpec }) {
            assertEquals(spec, PreLaunchAutomationGate.mappingForPlatform(spec.packageName, "other"))
        }
    }

    @Test
    fun flycastSetupAppliesToDreamcastAndLeavesTheArcadeLayoutsToFlycast() {
        val pkg = "com.flycast.emulator"
        val flycast = requireNotNull(EmulatorMappingProfiles.specForPackage(pkg))
        assertEquals(flycast, PreLaunchAutomationGate.mappingForPlatform(pkg, "dreamcast"))
        for (platform in listOf("naomi", "atomiswave", "other")) {
            assertEquals(null, PreLaunchAutomationGate.mappingForPlatform(pkg, platform))
        }
        for (platform in listOf("gamecube", "wii")) {
            assertEquals(null, PreLaunchAutomationGate.mappingForPlatform("org.dolphinemu.handheld", platform))
        }
    }

    @Test
    fun offersFirstLaunchMappingWhenUnmappedAndProviderPresent() {
        val decision = PreLaunchAutomationGate.evaluate(
            record = EmulatorAutomationRecord("org.dolphinemu.dolphinemu"),
            mappingSpec = dolphinSpec,
            mappingProviderAvailable = true,
            currentFirstInstallTime = 1_000L,
            hasPersistedSafGrant = false,
            catalogEntry = dolphinEntry,
            installedVersionName = "2606",
            installedCertSha256 = null,
            cachedRelease = null,
        )
        assertTrue(decision is PreLaunchGateDecision.OfferFirstLaunchMapping)
        assertEquals(1_000L, (decision as PreLaunchGateDecision.OfferFirstLaunchMapping).installedAt)
    }

    @Test
    fun unknownInstallationNeverOffersControlsEvenWithAProvider() {
        for (missing in listOf(0L, -1L)) {
            val decision = PreLaunchAutomationGate.evaluate(
                record = EmulatorAutomationRecord("org.dolphinemu.dolphinemu"),
                mappingSpec = dolphinSpec,
                mappingProviderAvailable = true,
                currentFirstInstallTime = missing,
                hasPersistedSafGrant = false,
                catalogEntry = dolphinEntry,
                installedVersionName = "2606",
                installedCertSha256 = null,
                cachedRelease = null,
            )
            assertEquals(PreLaunchGateDecision.ProceedImmediately, decision)
        }
    }

    @Test
    fun proceedsImmediatelyWhenMappedAndOfflineWithNoCachedRelease() {
        val decision = PreLaunchAutomationGate.evaluate(
            record = EmulatorAutomationRecord(
                packageName = "org.dolphinemu.dolphinemu",
                mappingStatus = EmulatorMappingStatus.MAPPED,
                mappedFirstInstallTime = 1_000L,
            ),
            mappingSpec = dolphinSpec,
            mappingProviderAvailable = true,
            currentFirstInstallTime = 1_000L,
            hasPersistedSafGrant = true,
            catalogEntry = dolphinEntry,
            installedVersionName = "2606",
            installedCertSha256 = null,
            cachedRelease = null,
        )
        assertEquals(PreLaunchGateDecision.ProceedImmediately, decision)
    }

    @Test
    fun recoversAfterEmulatorReinstallByOfferingMappingAgain() {
        val decision = PreLaunchAutomationGate.evaluate(
            record = EmulatorAutomationRecord(
                packageName = "org.dolphinemu.dolphinemu",
                mappingStatus = EmulatorMappingStatus.MAPPED,
                mappedFirstInstallTime = 1_000L,
            ),
            mappingSpec = dolphinSpec,
            mappingProviderAvailable = true,
            currentFirstInstallTime = 9_999L,
            hasPersistedSafGrant = true,
            catalogEntry = dolphinEntry,
            installedVersionName = "2606",
            installedCertSha256 = null,
            cachedRelease = null,
        )
        assertTrue(decision is PreLaunchGateDecision.OfferFirstLaunchMapping)
        assertEquals(9_999L, (decision as PreLaunchGateDecision.OfferFirstLaunchMapping).installedAt)
    }

    @Test
    fun decliningRecoveryPreservesBackupsAndPolicyAndIgnoresStalePrompts() {
        val spec = checkNotNull(dolphinSpec)
        val original = EmulatorAutomationRecord(
            spec.packageName, mappingStatus = EmulatorMappingStatus.MAPPED, mappedFirstInstallTime = 123L,
            lastBackupRelPath = "original", lastEditedBackupRelPath = "edits",
        )
        for ((install, grant) in listOf(123L to false, 456L to true)) {
            val offer = PreLaunchAutomationGate.evaluate(
                original, spec, true, install, grant, null, null, null, null,
            ) as PreLaunchGateDecision.OfferFirstLaunchMapping
            val withPolicy = original.copy(updatePolicy = PreLaunchUpdatePolicy.DONT_ASK_AGAIN)
            val declined = offer.decline(withPolicy)
            assertEquals(withPolicy.copy(mappingStatus = EmulatorMappingStatus.DONT_ASK_AGAIN), declined)
            assertEquals(PreLaunchGateDecision.ProceedImmediately,
                PreLaunchAutomationGate.evaluate(declined, spec, true, install, grant, null, null, null, null))
            val remapped = original.copy(primarySha256 = "new")
            assertEquals(remapped, offer.decline(remapped))
            val pending = original.copy(controlsPending = true)
            assertEquals(pending, offer.decline(pending))
        }
    }

    @Test
    fun offersPreLaunchUpdateWhenCachedNewerAndPlayCertDetected() {
        val playCert = dolphinEntry?.playStoreCertSha256Allowlist?.firstOrNull()
        val cached = CachedEmulatorRelease(
            packageName = "org.dolphinemu.dolphinemu",
            latestVersionName = "2609",
            latestVersionCode = 2609L,
            downloadUrl = "https://github.com/dolphin-emu/dolphin/releases/download/2609/dolphin.apk",
            etag = "\"v2609\"",
            checkedAtMs = 5_000L,
        )
        val decision = PreLaunchAutomationGate.evaluate(
            record = EmulatorAutomationRecord(
                packageName = "org.dolphinemu.dolphinemu",
                mappingStatus = EmulatorMappingStatus.DONT_ASK_AGAIN,
                updatePolicy = PreLaunchUpdatePolicy.ASK,
            ),
            mappingSpec = dolphinSpec,
            mappingProviderAvailable = true,
            currentFirstInstallTime = 1_000L,
            hasPersistedSafGrant = false,
            catalogEntry = dolphinEntry,
            installedVersionName = "2606",
            installedCertSha256 = playCert,
            cachedRelease = cached,
        )
        assertTrue(decision is PreLaunchGateDecision.OfferUpdate)
        val offer = decision as PreLaunchGateDecision.OfferUpdate
        assertEquals("2609", offer.latestVersion)
        assertTrue("Play-signed install must route to Google Play", offer.managedByPlayStore)
    }

    @Test
    fun respectsDontAskAgainAndDismissedVersion() {
        val cached = CachedEmulatorRelease(
            packageName = "org.dolphinemu.dolphinemu",
            latestVersionName = "2609",
            latestVersionCode = 2609L,
            downloadUrl = "https://github.com/dolphin-emu/dolphin/releases/download/2609/dolphin.apk",
            etag = null,
            checkedAtMs = 5_000L,
        )
        val muted = PreLaunchAutomationGate.evaluate(
            record = EmulatorAutomationRecord(
                packageName = "org.dolphinemu.dolphinemu",
                mappingStatus = EmulatorMappingStatus.DONT_ASK_AGAIN,
                updatePolicy = PreLaunchUpdatePolicy.DONT_ASK_AGAIN,
            ),
            mappingSpec = dolphinSpec,
            mappingProviderAvailable = true,
            currentFirstInstallTime = 1_000L,
            hasPersistedSafGrant = false,
            catalogEntry = dolphinEntry,
            installedVersionName = "2606",
            installedCertSha256 = null,
            cachedRelease = cached,
        )
        assertEquals(PreLaunchGateDecision.ProceedImmediately, muted)

        val dismissed = PreLaunchAutomationGate.evaluate(
            record = EmulatorAutomationRecord(
                packageName = "org.dolphinemu.dolphinemu",
                mappingStatus = EmulatorMappingStatus.DONT_ASK_AGAIN,
                updatePolicy = PreLaunchUpdatePolicy.ASK,
                dismissedUpdateVersion = "2609",
            ),
            mappingSpec = dolphinSpec,
            mappingProviderAvailable = true,
            currentFirstInstallTime = 1_000L,
            hasPersistedSafGrant = false,
            catalogEntry = dolphinEntry,
            installedVersionName = "2606",
            installedCertSha256 = null,
            cachedRelease = cached,
        )
        assertEquals(PreLaunchGateDecision.ProceedImmediately, dismissed)
        assertFalse(cached.latestVersionName.isBlank())
    }
}
