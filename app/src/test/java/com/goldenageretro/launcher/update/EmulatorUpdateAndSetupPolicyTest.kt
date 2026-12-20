/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher.update

import com.goldenageretro.hardware.ControllerFaceLayout
import com.goldenageretro.launcher.apps.NativePortsCatalog
import com.goldenageretro.launcher.apps.ObtainiumBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Verifies INV-912, INV-913, INV-916, INV-918, and INV-919 for setup & emulator update lifecycle. */
class EmulatorUpdateAndSetupPolicyTest {

    @Test fun revokedAccessReopensThePickerThenResumesOnlyTheRequestedRestore() {
        val record = EmulatorAutomationRecord(
            "test.emulator", mappedSecondaryOnly = true, lastBackupRelPath = "previous.bak",
        )
        fun plan(selected: String?, granted: Boolean) =
            DeviceSetupDecisions.controlsOperation(record, true, "original", selected, granted)
        assertEquals(ControlsOperation.PICK_FOLDER, plan(null, false))
        assertEquals(ControlsOperation.RESTORE, plan("original", false))
        assertEquals(ControlsOperation.RESTORE, plan(null, true))
        assertEquals(ControlsOperation.WRONG_FOLDER, plan("different", false))
        assertEquals(
            ControlsOperation.NO_BACKUP,
            DeviceSetupDecisions.controlsOperation(record.copy(lastBackupRelPath = null), true, "a", "a", true),
        )
    }

    @Test fun reapplyPreservesSecondaryOnlyModeAcrossGrantChanges() {
        val record = EmulatorAutomationRecord("test.emulator", mappedSecondaryOnly = true)
        fun plan(selected: String?, granted: Boolean) =
            DeviceSetupDecisions.controlsOperation(record, false, "original", selected, granted)
        assertEquals(ControlsOperation.SECONDARY, plan(null, true))
        assertEquals(ControlsOperation.PICK_FOLDER, plan(null, false))
        assertEquals(ControlsOperation.SECONDARY, plan("original", false))
        val active = record.copy(mappedSecondaryOnly = false)
        assertEquals(ControlsOperation.APPLY, DeviceSetupDecisions.controlsOperation(active, false, "a", null, true))
    }

    @Test fun reapplyKeepsOriginalRestorePointAndNeverRebindsItToAnotherTree() {
        val original = "previous.bak"
        val newer = "replacement.bak"
        assertEquals(original, DeviceSetupDecisions.backupForMapping(original, "a", "a", newer))
        assertEquals(original, DeviceSetupDecisions.backupForMapping(original, "a", "a", null))
        assertEquals(newer, DeviceSetupDecisions.backupForMapping(original, "a", "b", newer))
        assertEquals(null, DeviceSetupDecisions.backupForMapping(original, "a", "b", null))
        val record = EmulatorAutomationRecord("test.emulator", lastBackupRelPath = original)
        assertEquals(
            ControlsOperation.WRONG_FOLDER,
            DeviceSetupDecisions.controlsOperation(record, false, "a", "b", false),
        )
    }

    @Test fun unchangedReleaseFeedStillReportsACachedUpgrade() {
        val cached = CachedEmulatorRelease("test.emulator", "2.0", 2, "https://github.com/", "version-2", 0L)
        val unchanged = GithubReleaseFetchResult.NotModified
        assertEquals(cached, unchanged.confirmedRelease(cached))
        assertTrue(requireNotNull(unchanged.confirmedRelease(cached)).isNewerThan("1.0"))
        assertFalse(requireNotNull(unchanged.confirmedRelease(cached)).isNewerThan("v2.0.0"))
        assertEquals(null, unchanged.confirmedRelease(null))
        assertEquals(null, GithubReleaseFetchResult.RateLimited.confirmedRelease(cached))
        assertEquals(null, GithubReleaseFetchResult.Unavailable("offline").confirmedRelease(cached))
        val updated = cached.copy(latestVersionName = "3.0")
        assertEquals(updated, GithubReleaseFetchResult.Found(updated).confirmedRelease(cached))
    }

    @Test fun refusedExternalUpdateActionCannotReportSuccess() {
        var calls = 0
        assertFalse(tryOpenUpdateLink {
            calls++
            throw SecurityException("External activity refused")
        })
        assertEquals(1, calls)
        assertTrue(tryOpenUpdateLink { calls++ })
        assertEquals(2, calls)
    }

    @Test fun rejectsMultipleOrDisagreeingSignersEvenWithAKnownCertificate() {
        val known = ApkSigner("01".repeat(32), SignerKind.ORDINARY)
        val other = ApkSigner("02".repeat(32), SignerKind.ORDINARY)
        val verified = listOf(known)
        val facts = ApkFacts("test.emulator", 2, verified, multipleSigners = false, debuggable = false)
        assertEquals(known, EmulatorPackageInstaller.candidateSigner(verified, facts))
        assertEquals(null, EmulatorPackageInstaller.candidateSigner(listOf(known, other), facts))
        assertEquals(null, EmulatorPackageInstaller.candidateSigner(verified, facts.copy(multipleSigners = true)))
        assertEquals(null, EmulatorPackageInstaller.candidateSigner(listOf(other), facts))
        val unsigned = listOf(known.copy(kind = SignerKind.UNREADABLE))
        assertEquals(null, EmulatorPackageInstaller.candidateSigner(unsigned, facts.copy(signers = unsigned)))
    }

    @Test fun sessionCleanupPreservesOtherTargetsAndInFlightOrCommittedInstalls() {
        assertTrue(UpdateInstaller.isStaleSession("emu", "emu", active = false, committed = false))
        assertFalse(UpdateInstaller.isStaleSession("emu", "launcher", active = false, committed = false))
        assertFalse(UpdateInstaller.isStaleSession("emu", null, active = false, committed = false))
        assertFalse(UpdateInstaller.isStaleSession("emu", "emu", active = true, committed = false))
        assertFalse(UpdateInstaller.isStaleSession("emu", "emu", active = false, committed = true))
    }

    @Test fun restoringControllerBackupDoesNotLeaveAnActiveMappingForBulkUpdates() {
        val record = EmulatorAutomationRecord(
            "test.emulator",
            mappingStatus = EmulatorMappingStatus.MAPPED,
            mappedControllerKey = "controller",
            mappedLayout = ControllerFaceLayout.XBOX.name,
            lastBackupRelPath = "old.bak",
            updatePolicy = PreLaunchUpdatePolicy.DONT_ASK_AGAIN,
        )
        val restored = DeviceSetupDecisions.afterRestore(record)
        assertEquals(EmulatorMappingStatus.DONT_ASK_AGAIN, restored.mappingStatus)
        assertFalse(DeviceSetupDecisions.needsLayoutUpdate(restored, ControllerFaceLayout.NINTENDO, true))
        assertEquals(null, restored.lastBackupRelPath)
        assertEquals(record.updatePolicy, restored.updatePolicy)
    }

    @Test fun unsuccessfulExportDiscardsOnlyItsOwnPendingRow() {
        for (failure in listOf("insert", "write", "publish")) {
            val rows = mutableSetOf("previous")
            val result = ObtainiumPackExporter.publishNewPack(
                count = 3,
                insert = { if (failure == "insert") null else "pending".also { rows.add(it) } },
                write = { if (failure == "write") throw IOException("Storage full") },
                publish = { if (failure == "publish") 0 else 1 },
                publishedName = { error("Not published") },
                discard = { rows.remove(it) },
            )
            assertFalse(result.saved)
            assertEquals(setOf("previous"), rows)
        }
    }

    @Test fun successfulExportReportsTheNameAllocatedByDownloads() {
        var published = false
        val result = ObtainiumPackExporter.publishNewPack(
            count = 3,
            insert = { "pending" },
            write = {},
            publish = { published = true; 1 },
            publishedName = { if (published) "pack (1).json" else "pack.json" },
            discard = { error("Unexpected discard") },
        )
        assertTrue(result.saved)
        assertEquals("pack (1).json", result.fileName)
    }

    @Test fun unreadablePublishedNameDoesNotDiscardOrMislabelTheExport() {
        var discarded = false
        val result = ObtainiumPackExporter.publishNewPack(
            count = 3, insert = { "pending" }, write = {}, publish = { 1 },
            publishedName = { throw IOException("Downloads unavailable") },
            discard = { discarded = true },
        )
        assertTrue(result.saved)
        assertEquals("", result.fileName)
        assertFalse(discarded)
    }

    @Test fun unavailableDeviceAbiDoesNotOfferAnIncompatibleApk() {
        val arm = "emulator-arm64-v8a.apk" to "https://github.com/example/emulator/releases/download/1/arm.apk"
        val intel = "emulator-x86_64.apk" to "https://github.com/example/emulator/releases/download/1/intel.apk"
        assertEquals(null, EmulatorUpdateCatalog.selectBestApkUrl(listOf(arm), deviceAbis = listOf("x86_64")))
        assertEquals(null, EmulatorUpdateCatalog.selectBestApkUrl(listOf(intel), deviceAbis = listOf("arm64-v8a")))
        assertEquals(null, EmulatorUpdateCatalog.selectBestApkUrl(listOf(intel), deviceAbis = listOf("x86")))
        assertEquals(intel.second, EmulatorUpdateCatalog.selectBestApkUrl(
            listOf(arm, intel), preferredToken = "arm64", deviceAbis = listOf("x86_64"),
        ))
    }

    @Test fun existingUserWithFoldersNeverSeesFirstRunWizard912() {
        assertFalse(DeviceSetupDecisions.shouldAutoOpenOnboarding(null, hasExistingFoldersOrGames = true))
        assertFalse(
            DeviceSetupDecisions.shouldAutoOpenOnboarding(
                OnboardingStatus.COMPLETED,
                hasExistingFoldersOrGames = false,
            )
        )
        assertFalse(
            DeviceSetupDecisions.shouldAutoOpenOnboarding(
                OnboardingStatus.DISMISSED,
                hasExistingFoldersOrGames = false,
            )
        )
        assertTrue(DeviceSetupDecisions.shouldAutoOpenOnboarding(null, hasExistingFoldersOrGames = false))
        assertTrue(
            DeviceSetupDecisions.shouldAutoOpenOnboarding(
                OnboardingStatus.NOT_STARTED,
                hasExistingFoldersOrGames = false,
            )
        )
    }

    @Test fun preLaunchUpdateRespectsDontUpdateAndDontAskAgain913() {
        val cached = CachedEmulatorRelease(
            packageName = "org.dolphinemu.dolphinemu",
            latestVersionName = "2609b",
            latestVersionCode = 2609L,
            downloadUrl = "https://example.invalid/dolphin.apk",
            etag = "\"v1\"",
            checkedAtMs = 1000L,
        )
        val freshRec = EmulatorAutomationRecord("org.dolphinemu.dolphinemu")
        assertTrue(DeviceSetupDecisions.shouldOfferPreLaunchUpdate(freshRec, "2606a", cached))

        val dismissedSame = freshRec.copy(dismissedUpdateVersion = "2609b")
        assertFalse(DeviceSetupDecisions.shouldOfferPreLaunchUpdate(dismissedSame, "2606a", cached))

        val newerRelease = cached.copy(latestVersionName = "2610a", latestVersionCode = 2610L)
        assertTrue(DeviceSetupDecisions.shouldOfferPreLaunchUpdate(dismissedSame, "2606a", newerRelease))

        val dontAsk = freshRec.copy(updatePolicy = PreLaunchUpdatePolicy.DONT_ASK_AGAIN)
        assertFalse(DeviceSetupDecisions.shouldOfferPreLaunchUpdate(dontAsk, "2606a", newerRelease))
    }

    @Test fun playSignedDolphinNeverCrossUpdatedWithGithubApk916() {
        val dolphin = requireNotNull(EmulatorUpdateCatalog.entryForPackage("org.dolphinemu.dolphinemu"))
        val playCert = "172913e46bd3a8d8f135c60fe18af1f62d72e0e5bedeff3f7a5d3b3c1705a6d5"
        val ghCert = "8e7556d64ce8f7f15e36c4b3380aab0e326431146f9b26d2adee35326951fcab"

        val playDecision = EmulatorUpdateCatalog.evaluateAdmission(
            entry = dolphin,
            deviceAbis = setOf("arm64-v8a"),
            installedCertSha256 = playCert,
            candidateCertSha256 = ghCert,
        )
        assertTrue(playDecision is EmulatorUpdateDecision.ManagedByGooglePlay)

        val ghDecision = EmulatorUpdateCatalog.evaluateAdmission(
            entry = dolphin,
            deviceAbis = setOf("arm64-v8a"),
            installedCertSha256 = ghCert,
            candidateCertSha256 = ghCert,
        )
        assertEquals(EmulatorUpdateDecision.AllowDirectInstall(isUpgrade = true), ghDecision)

        val spoofDecision = EmulatorUpdateCatalog.evaluateAdmission(
            entry = dolphin,
            deviceAbis = setOf("arm64-v8a"),
            installedCertSha256 = ghCert,
            candidateCertSha256 = "deadbeef00000000000000000000000000000000000000000000000000000000",
        )
        assertTrue(spoofDecision is EmulatorUpdateDecision.UntrustedSigner)
    }

    @Test fun rejectsUnsupportedAbiBeforeDownload916() {
        val cemu = requireNotNull(EmulatorUpdateCatalog.entryForPackage("info.cemu.cemu"))
        val res = EmulatorUpdateCatalog.evaluateAdmission(
            entry = cemu,
            deviceAbis = setOf("armeabi-v7a"),
            installedCertSha256 = null,
            candidateCertSha256 = null,
        )
        assertTrue(res is EmulatorUpdateDecision.UnsupportedAbi)
    }

    @Test fun offlineNullCacheNeverTriggersBlockingPrompt918() {
        val rec = EmulatorAutomationRecord("org.dolphinemu.dolphinemu")
        assertFalse(DeviceSetupDecisions.shouldOfferPreLaunchUpdate(rec, "2606a", cachedRelease = null))
    }

    @Test fun reinstalledEmulatorResetsOnlyOwnMappingState919() {
        val mapped = EmulatorAutomationRecord(
            packageName = "org.dolphinemu.dolphinemu",
            mappingStatus = EmulatorMappingStatus.MAPPED,
            mappedFirstInstallTime = 100_000L,
        )
        assertEquals(
            EmulatorMappingStatus.MAPPED,
            DeviceSetupDecisions.effectiveMappingStatus(mapped, currentFirstInstallTime = 100_000L, hasPersistedSafGrant = true),
        )
        assertEquals(
            EmulatorMappingStatus.NEVER_PROMPTED,
            DeviceSetupDecisions.effectiveMappingStatus(mapped, currentFirstInstallTime = 200_000L, hasPersistedSafGrant = true),
        )
        assertEquals(
            EmulatorMappingStatus.NEVER_PROMPTED,
            DeviceSetupDecisions.effectiveMappingStatus(mapped, currentFirstInstallTime = 100_000L, hasPersistedSafGrant = false),
        )
    }

    @Test fun githubReleaseParserPrefersVanillaApkOverGooglePlayAndExcludesDelistedEntries() {
        assertEquals(null, EmulatorUpdateCatalog.entryForPackage("com.dsemu.drastic"))
        val duck = requireNotNull(EmulatorUpdateCatalog.entryForPackage("com.github.stenzek.duckstation"))
        val duckDecision = EmulatorUpdateCatalog.evaluateAdmission(duck, setOf("arm64-v8a"), null, null)
        assertTrue(duckDecision is EmulatorUpdateDecision.ManagedByGooglePlay)

        val selected = EmulatorUpdateCatalog.selectBestApkUrl(
            listOf(
                "azahar-android-googleplay-2127.1.apk" to
                    "https://github.com/azahar-emu/azahar/releases/download/2127.1/azahar-android-googleplay-2127.1.apk",
                "azahar-android-vanilla-2127.1.apk" to
                    "https://github.com/azahar-emu/azahar/releases/download/2127.1/azahar-android-vanilla-2127.1.apk",
            )
        )
        assertEquals(
            "https://github.com/azahar-emu/azahar/releases/download/2127.1/azahar-android-vanilla-2127.1.apk",
            selected,
        )
    }

    @Test fun detectsOutdatedMappedLayoutOnlyWhenSafGrantExists() {
        val mappedNintendo = EmulatorAutomationRecord(
            packageName = "org.dolphinemu.dolphinemu",
            mappingStatus = EmulatorMappingStatus.MAPPED,
            mappedLayout = ControllerFaceLayout.NINTENDO.name,
            mappedSecondaryOnly = true,
        )
        assertTrue(
            DeviceSetupDecisions.needsLayoutUpdate(
                mappedNintendo, ControllerFaceLayout.XBOX, hasPersistedSafGrant = true,
            )
        )
        assertFalse(
            DeviceSetupDecisions.needsLayoutUpdate(
                mappedNintendo, ControllerFaceLayout.NINTENDO, hasPersistedSafGrant = true,
            )
        )
        assertFalse(
            DeviceSetupDecisions.needsLayoutUpdate(
                mappedNintendo, ControllerFaceLayout.XBOX, hasPersistedSafGrant = false,
            )
        )
    }

    @Test fun allObtainiumCatalogSourcesPassStrictBridgeValidation() {
        val sources = EmulatorUpdateCatalog.ENTRIES.mapNotNull { it.obtainiumSourceUrl }
        assertTrue("Expected verified Obtainium GitHub sources", sources.size >= 9)
        for (url in sources) {
            assertTrue("Invalid Obtainium source URL: $url", ObtainiumBridge.validSource(url))
        }
        val lemuroid = requireNotNull(EmulatorUpdateCatalog.entryForPackage("com.swordfish.lemuroid"))
        val nether = requireNotNull(EmulatorUpdateCatalog.entryForPackage("xyz.aethersx2.android"))
        assertEquals(EmulatorInstallChannel.DIRECT_GITHUB_APK, lemuroid.channel)
        assertEquals(EmulatorInstallChannel.DIRECT_GITHUB_APK, nether.channel)
        assertTrue(lemuroid.directCertSha256Allowlist.isNotEmpty())
        assertTrue(nether.directCertSha256Allowlist.isNotEmpty())
        // Fail closed when candidate cert is missing or unpinned.
        assertTrue(
            EmulatorUpdateCatalog.evaluateAdmission(lemuroid, setOf("arm64-v8a"), null, null)
                is EmulatorUpdateDecision.UntrustedSigner
        )
        assertTrue(
            EmulatorUpdateCatalog.evaluateAdmission(nether, setOf("arm64-v8a"), null, "")
                is EmulatorUpdateDecision.UntrustedSigner
        )
        assertEquals(
            EmulatorUpdateDecision.AllowDirectInstall(isUpgrade = false),
            EmulatorUpdateCatalog.evaluateAdmission(
                lemuroid, setOf("arm64-v8a"), null, lemuroid.directCertSha256Allowlist.first(),
            ),
        )
        assertEquals(
            EmulatorUpdateDecision.AllowDirectInstall(isUpgrade = false),
            EmulatorUpdateCatalog.evaluateAdmission(
                nether, setOf("arm64-v8a"), null, nether.directCertSha256Allowlist.first(),
            ),
        )
    }

    @Test fun everyDirectInstallEntryHasPinnedSha256CertAndEmptyAllowlistFailsClosed916() {
        val hex64 = Regex("^[0-9a-f]{64}$")
        val directEntries = EmulatorUpdateCatalog.ENTRIES.filter { it.releaseApiUrl != null }
        assertTrue("Expected at least 15 direct pinned entries", directEntries.size >= 15)
        for (entry in directEntries) {
            assertTrue("Missing pinned cert for ${entry.id}", entry.directCertSha256Allowlist.isNotEmpty())
            for (cert in entry.directCertSha256Allowlist) {
                assertTrue("Invalid SHA-256 cert format for ${entry.id}: $cert", hex64.matches(cert))
            }
        }
        val syntheticUnpinned = directEntries.first().copy(directCertSha256Allowlist = emptySet())
        val decision = EmulatorUpdateCatalog.evaluateAdmission(
            entry = syntheticUnpinned,
            deviceAbis = setOf("arm64-v8a"),
            installedCertSha256 = null,
            candidateCertSha256 = "0".repeat(64),
        )
        assertTrue("Empty allowlist must fail closed", decision is EmulatorUpdateDecision.UntrustedSigner)
    }

    @Test fun versionComparisonHandlesPrefixesTrailingZerosAndPrereleases() {
        assertEquals(0, EmulatorUpdateCatalog.compareVersionStrings("v1.2.0", "1.2"))
        assertEquals(0, EmulatorUpdateCatalog.compareVersionStrings("r2606", "2606"))
        assertTrue(EmulatorUpdateCatalog.compareVersionStrings("1.2.0", "1.2.0-rc1") > 0)
        assertTrue(EmulatorUpdateCatalog.compareVersionStrings("1.2.0-beta.1", "1.2.0") < 0)
        assertTrue(EmulatorUpdateCatalog.compareVersionStrings("v2.0.1", "v2.0.0") > 0)
        assertTrue(EmulatorUpdateCatalog.compareVersionStrings("2609b", "2606a") > 0)
    }

    @Test fun downloadUrlValidatorRejectsHttpAndHostSpoofing() {
        assertTrue(
            EmulatorPackageInstaller.isAllowedDownloadUrl(
                "https://github.com/org/repo/releases/download/v1/app.apk",
            )
        )
        assertTrue(
            EmulatorPackageInstaller.isAllowedDownloadUrl(
                "https://objects.githubusercontent.com/github-production-release-asset/foo.apk",
            )
        )
        assertFalse(
            EmulatorPackageInstaller.isAllowedDownloadUrl(
                "http://github.com/org/repo/releases/download/v1/app.apk",
            )
        )
        assertFalse(
            EmulatorPackageInstaller.isAllowedDownloadUrl(
                "https://github.com@evil.example/app.apk",
            )
        )
        assertFalse(
            EmulatorPackageInstaller.isAllowedDownloadUrl(
                "https://evil-githubusercontent.com/app.apk",
            )
        )
        assertFalse(
            EmulatorPackageInstaller.isAllowedDownloadUrl(
                "https://raw.githubusercontent.com/org/repo/main/app.apk",
            )
        )
        assertFalse(
            EmulatorPackageInstaller.isAllowedDownloadUrl(
                "https://github.com:8443/org/repo/releases/download/v1/app.apk",
            )
        )
        assertFalse(
            EmulatorPackageInstaller.isAllowedDownloadUrl(
                "https://" + "alice" + "@github.com/org/repo/releases/download/v1/app.apk",
            )
        )
        assertFalse(
            EmulatorPackageInstaller.isAllowedDownloadUrl(
                "https://github.com/org/repo/releases/download/v1/app.apk#frag",
            )
        )
        assertTrue(
            EmulatorPackageInstaller.isAllowedDownloadUrl(
                "https://release-assets.githubusercontent.com/github-production-release-asset/foo.apk",
            )
        )
        assertTrue(
            EmulatorPackageInstaller.isAllowedDownloadUrl(
                "https://buildbot.libretro.com/stable/1.22.2/android/RetroArch_aarch64.apk",
            )
        )
        assertTrue(
            EmulatorPackageInstaller.isAllowedDownloadUrl(
                "https://dl.dolphin-emu.org/releases/2609b/dolphin-2609b.apk",
            )
        )
        assertTrue(
            EmulatorPackageInstaller.isAllowedDownloadUrl(
                "https://www.ppsspp.org/files/2_0_1/ppsspp.apk",
            )
        )
        assertFalse(
            EmulatorPackageInstaller.isAllowedDownloadUrl(
                "http://buildbot.libretro.com/stable/1.22.2/android/RetroArch_aarch64.apk",
            )
        )
        assertFalse(
            EmulatorPackageInstaller.isAllowedDownloadUrl(
                "https://buildbot.libretro.com.evil.example/RetroArch_aarch64.apk",
            )
        )
    }

    @Test fun officialDirectStarterFeedsResolveNewestApkAndRejectForeignHosts() {
        val ra = requireNotNull(EmulatorUpdateCatalog.entryForPackage("com.retroarch.aarch64"))
        val raHtml = """
            <a href="/stable/1.9.9/">1.9.9/</a>
            <a href="/stable/1.22.2/">1.22.2/</a>
            <a href="/stable/1.23.0/">1.23.0/</a>
            <a href="/stable/nightly/">nightly/</a>
        """.trimIndent()
        val raRel = requireNotNull(EmulatorUpdateCatalog.parseRetroArchStableIndex(ra, raHtml, null, 100L))
        assertEquals("1.23.0", raRel.latestVersionName)
        assertEquals("https://buildbot.libretro.com/stable/1.23.0/android/RetroArch_aarch64.apk", raRel.downloadUrl)

        val dolphin = requireNotNull(EmulatorUpdateCatalog.entryForPackage("org.dolphinemu.dolphinemu"))
        val dolphinJson = """
            {
              "shortrev": "2609b",
              "artifacts": [
                {"system": "Windows x64", "url": "https://dl.dolphin-emu.org/releases/2609b/dolphin-2609b-x64.7z"},
                {"system": "Android", "url": "https://dl.dolphin-emu.org/releases/2609b/dolphin-2609b.apk"}
              ]
            }
        """.trimIndent()
        val dolRel = requireNotNull(EmulatorUpdateCatalog.parseDolphinUpdateJson(dolphin, dolphinJson, "\"e1\"", 200L))
        assertEquals("2609b", dolRel.latestVersionName)
        assertEquals("https://dl.dolphin-emu.org/releases/2609b/dolphin-2609b.apk", dolRel.downloadUrl)
        val spoofedDolphin = """{"shortrev":"9999","artifacts":[{"system":"Android","url":"https://evil.invalid/a.apk"}]}"""
        assertEquals(null, EmulatorUpdateCatalog.parseDolphinUpdateJson(dolphin, spoofedDolphin, null, 200L))

        val ppsspp = requireNotNull(EmulatorUpdateCatalog.entryForPackage("org.ppsspp.ppsspp"))
        val ppssppHtml = """
            <a href="https://www.ppsspp.org/files/1_20_4/ppsspp.apk">old</a>
            <a href="https://www.ppsspp.org/files/2_0_1/ppsspp_vr.apk">vr</a>
            <a href="https://www.ppsspp.org/files/2_0_1/ppsspp.apk">latest</a>
        """.trimIndent()
        val ppRel = requireNotNull(EmulatorUpdateCatalog.parsePpssppDownloadHtml(ppsspp, ppssppHtml, null, 300L))
        assertEquals("2.0.1", ppRel.latestVersionName)
        assertEquals("https://www.ppsspp.org/files/2_0_1/ppsspp.apk", ppRel.downloadUrl)
    }

    @Test fun setupResumeCheckpointPreservesExactModalAndStep() {
        val checkpoint = SetupResumeCheckpoint(
            stepName = "EMULATORS",
            getMoreOpen = true,
            controlTargetIndex = 2,
        )
        assertEquals("EMULATORS", checkpoint.stepName)
        assertTrue(checkpoint.getMoreOpen)
        assertEquals(2, checkpoint.controlTargetIndex)
    }

    @Test fun expandedCatalogAndObtainiumPackExportMatchSchema() {
        assertTrue("Expected full verified catalog >= 60 emulators", EmulatorUpdateCatalog.ENTRIES.size >= 60)
        val (jsonText, count) = ObtainiumPackExporter.buildPackJson()
        assertTrue("Expected >= 25 GitHub Obtainium sources", count >= 25)
        assertTrue(jsonText.contains("\"apps\": ["))
        assertTrue(jsonText.contains("\"additionalSettings\": \"{"))
        assertTrue(jsonText.contains("\\\"includePrereleases\\\":true"))
        assertTrue(jsonText.contains("\\\"apkFilterRegEx\\\":\\\"coexists\\\""))
        assertTrue(jsonText.contains("\"overrideSource\": \"GitHub\""))

        val azaharPlus = requireNotNull(EmulatorUpdateCatalog.entryForPackage("io.github.azaharplus.android"))
        val picked = EmulatorUpdateCatalog.selectBestApkUrl(
            listOf(
                "azaharplus-2127.1-A-android_replaces_azahar.apk" to "https://github.com/AzaharPlus/AzaharPlus/releases/download/1/replaces.apk",
                "azaharplus-2127.1-A-android_coexists_with_azahar.apk" to "https://github.com/AzaharPlus/AzaharPlus/releases/download/1/coexists.apk",
            ),
            preferredToken = azaharPlus.obtainiumApkFilter,
        )
        assertEquals("https://github.com/AzaharPlus/AzaharPlus/releases/download/1/coexists.apk", picked)

        val progress = EmulatorDownloadProgress(
            entryId = "joey64",
            label = "Joey64",
            phase = EmulatorDownloadPhase.DOWNLOADING,
            bytesDownloaded = 5L * 1024L * 1024L,
            totalBytes = 10L * 1024L * 1024L,
        )
        assertEquals(0.5f, progress.fraction ?: -1f, 0.001f)
        assertEquals(50, progress.percent)
        assertEquals(null, progress.copy(totalBytes = -1L).percent)
        assertEquals(100, progress.copy(bytesDownloaded = Long.MAX_VALUE).percent)
        assertEquals(0, progress.copy(bytesDownloaded = -1L).percent)
    }

    @Test fun nativePortsCatalogValidatesHttpsSitesAndKnownPackages() {
        assertEquals(4, NativePortsCatalog.DISCOVERY_SITES.size)
        for (site in NativePortsCatalog.DISCOVERY_SITES) {
            assertTrue("Site must be HTTPS: ${site.url}", NativePortsCatalog.isAllowedSiteUrl(site.url))
        }
        assertFalse(NativePortsCatalog.isAllowedSiteUrl("http://recompa.app/"))
        assertFalse(NativePortsCatalog.isAllowedSiteUrl("https://evil.invalid/recomp"))
        assertTrue(NativePortsCatalog.isKnownNativePortPackage("com.dishii.soh"))
        assertTrue(NativePortsCatalog.isKnownNativePortPackage("org.diasurgical.devilutionx"))
        assertTrue(NativePortsCatalog.isKnownNativePortPackage("org.harbourmasters.starship"))
        assertFalse(NativePortsCatalog.isKnownNativePortPackage("org.dolphinemu.dolphinemu"))
        assertFalse(NativePortsCatalog.isKnownNativePortPackage("com.android.settings"))
        val recompa = requireNotNull(NativePortsCatalog.DISCOVERY_SITES.firstOrNull { it.id == "recompa" })
        assertEquals("io.github.kalasyan.recompa", recompa.companionPackage)
        assertTrue(recompa.companionReleaseApiUrl?.startsWith("https://api.github.com/") == true)
        assertTrue(recompa.companionCertSha256Allowlist.isNotEmpty())
    }
}
