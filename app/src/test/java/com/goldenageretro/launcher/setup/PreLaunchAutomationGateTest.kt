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
import com.goldenageretro.launcher.update.CachedEmulatorRelease
import com.goldenageretro.launcher.update.EmulatorAutomationRecord
import com.goldenageretro.launcher.update.EmulatorMappingStatus
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.launcher.update.PreLaunchUpdatePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for offline-first pre-launch gate decisions (INV-177, INV-913, INV-918, INV-919). */
class PreLaunchAutomationGateTest {

    private val dolphinSpec = EmulatorMappingProfiles.specForPackage("org.dolphinemu.dolphinemu")
    private val dolphinEntry = EmulatorUpdateCatalog.entryForPackage("org.dolphinemu.dolphinemu")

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
