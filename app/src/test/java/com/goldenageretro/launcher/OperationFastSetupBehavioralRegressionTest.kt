/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import com.goldenageretro.launcher.apps.isExcludedFromAutoAndroidGames
import com.goldenageretro.launcher.controls.EmulatorMappingProfiles
import com.goldenageretro.launcher.launch.EmulatorRoutes
import com.goldenageretro.launcher.launch.RouteChoiceReason
import com.goldenageretro.launcher.launch.RouteChoices
import com.goldenageretro.launcher.launch.RouteOption
import com.goldenageretro.launcher.launch.automaticEmulatorDefault
import com.goldenageretro.launcher.setup.DetectedDrive
import com.goldenageretro.launcher.setup.DetectedFolderCandidate
import com.goldenageretro.launcher.setup.DeviceStorageProbe
import com.goldenageretro.launcher.setup.FirstRunAutoSetup
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.LibraryScanStatus
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Deterministic behavioral regression gate for Operation Fast Setup (INV-ONB-01..06).
 * Enforced by `scripts/check_gate_blind_behavior.py` inside `GASS-ENG-BEHAVIOR`.
 */
class OperationFastSetupBehavioralRegressionTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun onb01_backDismissesOpenCompanionGameDetailsInsteadOfExiting() {
        // INV-ONB-01: Back / controller B closes open companion Game Details rather than finishing MainActivity.
        assertTrue(
            shouldDismissViewingOnBack(
                viewing = "game-1",
                playWithDialogOpen = false,
                selecting = false,
                lettersShown = false,
            ),
        )
        assertFalse(
            shouldDismissViewingOnBack(
                viewing = null,
                playWithDialogOpen = false,
                selecting = false,
                lettersShown = false,
            ),
        )
        // Higher-priority local overlays/modes retain their own Back handlers first.
        assertFalse(
            shouldDismissViewingOnBack(
                viewing = "game-1",
                playWithDialogOpen = true,
                selecting = false,
                lettersShown = false,
            ),
        )
        assertFalse(
            shouldDismissViewingOnBack(
                viewing = "game-1",
                playWithDialogOpen = false,
                selecting = true,
                lettersShown = false,
            ),
        )
        assertFalse(
            shouldDismissViewingOnBack(
                viewing = "game-1",
                playWithDialogOpen = false,
                selecting = false,
                lettersShown = true,
            ),
        )
    }

    @Test
    fun onb02_playWithAndGameSettingsModalsFocusPrimaryActionNotClose() {
        // INV-ONB-02: Actionable modals focus the Primary CTA instead of Close.
        val emptyPref = LaunchPreference(null, null, null, 0L)
        val snap = LaunchChoiceSnapshot(
            generation = UUID.randomUUID(),
            epoch = 1L,
            gameId = "g-sega",
            platformId = "genesis",
            browseId = UUID.randomUUID(),
            browseRevision = 1L,
            game = emptyPref,
            system = emptyPref,
        )
        val option = RouteOption(
            routeId = "md.emu",
            label = "MD.emu",
            current = false,
            fingerprint = "fp-1",
            recommended = true,
            packageName = "com.explusalpha.MdEmu",
        )
        val ready = LibraryPlayWithState.Ready(
            RouteChoices(snap, listOf(option), RouteChoiceReason.Unchosen),
        )
        assertEquals(PlayWithFocusTarget.PrimaryAction, playWithInitialFocusTarget(ready))

        val review = LibraryPlayWithState.Review(
            option = option,
            choices = RouteChoices(snap, listOf(option), RouteChoiceReason.Unchosen),
            scope = LaunchChoiceScope.System,
            askEveryTime = false,
        )
        assertEquals(PlayWithFocusTarget.PrimaryAction, playWithInitialFocusTarget(review))
        assertEquals(PlayWithFocusTarget.Close, playWithInitialFocusTarget(LibraryPlayWithState.Loading))

        val emptyReady = LibraryPlayWithState.Ready(
            RouteChoices(snap, emptyList(), RouteChoiceReason.Unchosen),
        )
        assertEquals(PlayWithFocusTarget.Close, playWithInitialFocusTarget(emptyReady))

        assertTrue(gameSettingsInitialFocusIsPrimary(actionCount = 4))
        assertFalse(gameSettingsInitialFocusIsPrimary(actionCount = 0))
    }

    @Test
    fun onb03_competingFrontendsAndFileManagersExcludedFromAutoAndroidGames() {
        // INV-ONB-03: Dynamic Home launchers plus known frontends/file managers never pollute auto Android games.
        val dynamicLaunchers = setOf("com.retroid.launcher", "com.oem.future.home")
        assertTrue(isExcludedFromAutoAndroidGames("org.es_de.frontend", dynamicLaunchers))
        assertTrue(isExcludedFromAutoAndroidGames("com.magneticchen.daijishou", dynamicLaunchers))
        assertTrue(isExcludedFromAutoAndroidGames("com.retroid.launcher", dynamicLaunchers))
        assertTrue(isExcludedFromAutoAndroidGames("com.oem.future.home", dynamicLaunchers))
        assertTrue(isExcludedFromAutoAndroidGames("com.mixplorer.beta", dynamicLaunchers))
        assertTrue(isExcludedFromAutoAndroidGames("com.mixplorer.custom", dynamicLaunchers))
        assertFalse(isExcludedFromAutoAndroidGames("com.unciv.app", dynamicLaunchers))
        assertFalse(isExcludedFromAutoAndroidGames("com.goldenageretro.launcher"))
    }

    @Test
    fun onb04_quickScanPrefersNonEmptyRomFolderNamesFolderAndAutoOpensFirstScan() {
        // INV-ONB-04: Non-empty ROMs folder beats empty Games folder, button names folder, first scan auto-opens.
        val root = temp.newFolder("duo_internal")
        val drive = DetectedDrive("primary", "Internal Storage", isPrimary = true, rootDir = root)
        File(root, "Games").mkdirs()
        val romsDir = File(root, "ROMs").apply { mkdirs() }
        File(romsDir, "genesis").mkdirs()

        val hint = checkNotNull(DeviceStorageProbe.gameHint(drive))
        assertEquals("primary:ROMs", hint.documentId)
        assertEquals("\"ROMs\" (internal storage)", quickScanDriveTargetLabel(hint, "internal storage"))

        val fallbackCandidate = DetectedFolderCandidate("Internal Storage", "primary", "", isPrimaryDrive = true)
        assertEquals("internal storage", quickScanDriveTargetLabel(fallbackCandidate, "internal storage"))

        val published = LibraryScanStatus.Published(
            completeScope = true,
            gameCount = 62L,
            unavailableCount = 0L,
            reviewCount = 0L,
        )
        assertTrue(
            shouldAutoOpenFirstScanLibrary(
                sawFirstRunScan = true,
                alreadyAutoOpened = false,
                scanning = false,
                scanStatus = published,
                canOpen = true,
            ),
        )
        assertFalse(
            shouldAutoOpenFirstScanLibrary(
                sawFirstRunScan = true,
                alreadyAutoOpened = true,
                scanning = false,
                scanStatus = published,
                canOpen = true,
            ),
        )
        assertFalse(
            shouldAutoOpenFirstScanLibrary(
                sawFirstRunScan = false,
                alreadyAutoOpened = false,
                scanning = false,
                scanStatus = published,
                canOpen = true,
            ),
        )
    }

    @Test
    fun onb05_postScanFreeBoxArtOfferedOnceAfterQuickScanCompletes() {
        // INV-ONB-05: 1-tap background Free Box Art (Libretro) offered right after QuickScan finishes.
        assertTrue(
            shouldOfferQuickScanFreeArt(
                scanToken = "scan-1",
                scanOwner = null,
                freeArtRunning = false,
                freeArtStarted = false,
                dismissed = false,
            ),
        )
        assertFalse(
            shouldOfferQuickScanFreeArt(
                scanToken = "scan-1",
                scanOwner = "scan-1",
                freeArtRunning = false,
                freeArtStarted = false,
                dismissed = false,
            ),
        )
        assertFalse(
            shouldOfferQuickScanFreeArt(
                scanToken = "scan-1",
                scanOwner = null,
                freeArtRunning = false,
                freeArtStarted = true,
                dismissed = false,
            ),
        )
        assertFalse(
            shouldOfferQuickScanFreeArt(
                scanToken = "scan-1",
                scanOwner = null,
                freeArtRunning = false,
                freeArtStarted = false,
                dismissed = true,
            ),
        )
    }

    @Test
    fun onb06_noArtAndArtCardsBothShowGameTitleOnNumberedRow() {
        // INV-ONB-06: Numbered card title row consistently shows game title with platform/region subtitle.
        val sega = shelfCardFooterText("World Tournament Golf", "Sega Genesis", "USA")
        assertEquals("World Tournament Golf", sega.title)
        assertEquals("Sega Genesis · USA", sega.subtitle)

        val noRegion = shelfCardFooterText("Burnout Dominator", "PSP", null)
        assertEquals("Burnout Dominator", noRegion.title)
        assertEquals("PSP", noRegion.subtitle)
    }

    @Test
    fun onb07_healthyColdStartupShowsCalmSplashBeforeRecoveryEscapes() {
        // INV-ONB-07: Normal healthy startup shows calm branded splash; failures or stalls show RecoveryScreen.
        assertTrue(
            shouldShowStartupSplash(
                startupReady = false,
                startupFailed = false,
                restoring = false,
                upgrading = false,
                graceElapsed = false,
            ),
        )
        assertFalse(
            shouldShowStartupSplash(
                startupReady = false,
                startupFailed = true,
                restoring = false,
                upgrading = false,
                graceElapsed = false,
            ),
        )
        assertFalse(
            shouldShowStartupSplash(
                startupReady = false,
                startupFailed = false,
                restoring = false,
                upgrading = false,
                graceElapsed = true,
            ),
        )
        assertFalse(
            shouldShowStartupSplash(
                startupReady = false,
                startupFailed = false,
                restoring = true,
                upgrading = false,
                graceElapsed = false,
            ),
        )
    }

    @Test
    fun onb08_freshLaunchAutoFocusesPrimaryQuickScanCta() {
        // INV-ONB-08: Fresh launch pre-focuses Scan ROMs so pressing A starts setup in 1 click.
        assertTrue(
            shouldAutoFocusQuickScanCta(
                drivesAvailable = true,
                scanOwner = null,
                scanToken = null,
                retryPending = false,
                pickActive = false,
            ),
        )
        assertFalse(
            shouldAutoFocusQuickScanCta(
                drivesAvailable = false,
                scanOwner = null,
                scanToken = null,
                retryPending = false,
                pickActive = false,
            ),
        )
        assertFalse(
            shouldAutoFocusQuickScanCta(
                drivesAvailable = true,
                scanOwner = "scan-1",
                scanToken = "scan-1",
                retryPending = false,
                pickActive = false,
            ),
        )
    }

    @Test
    fun onb09_fullScanCompletionResetsGridAndFocusToCardOneOnce() {
        // INV-ONB-09: Full scan publication scrolls back to Card #1 once and never re-triggers for same sequence.
        val published = LibraryScanStatus.Published(
            completeScope = true,
            gameCount = 62L,
            unavailableCount = 0L,
            reviewCount = 0L,
        )
        val finished = ScanSession.Finished(status = published, files = 64L, sequence = 1L, platformId = null)
        assertTrue(shouldResetGridToFirstGameAfterScan(finished, lastHandledSequence = null))
        assertFalse(shouldResetGridToFirstGameAfterScan(finished, lastHandledSequence = 1L))
        assertFalse(
            shouldResetGridToFirstGameAfterScan(finished.copy(platformId = "dreamcast"), lastHandledSequence = null),
        )
    }

    @Test
    fun onb10_autoSetupTriggersFreeArtOnceAndAutoDefaultsUniqueRecommendedEmulator() {
        // INV-ONB-10: First full scan triggers background Free Box Art once, and unique recommended route auto-plays.
        val published = LibraryScanStatus.Published(
            completeScope = true,
            gameCount = 62L,
            unavailableCount = 0L,
            reviewCount = 0L,
        )
        assertTrue(
            FirstRunAutoSetup.shouldTriggerAutoFreeArt(
                platformScopedScan = false,
                status = published,
                alreadyTriggered = false,
                freeArtRunning = false,
            ),
        )
        assertFalse(
            FirstRunAutoSetup.shouldTriggerAutoFreeArt(
                platformScopedScan = false,
                status = published,
                alreadyTriggered = true,
                freeArtRunning = false,
            ),
        )
        assertFalse(
            FirstRunAutoSetup.shouldTriggerAutoFreeArt(
                platformScopedScan = true,
                status = published,
                alreadyTriggered = false,
                freeArtRunning = false,
            ),
        )

        val dolphinMain = RouteOption(
            routeId = "dolphin.autostart",
            label = "Dolphin Emulator",
            current = false,
            fingerprint = "fp-main",
            recommended = EmulatorRoutes.isRecommendedRoute("dolphin.autostart"),
            packageName = "org.dolphinemu.dolphinemu",
        )
        val dolphinLegacy = RouteOption(
            routeId = "dolphin-handheld.autostart",
            label = "Dolphin for Handheld",
            current = false,
            fingerprint = "fp-handheld",
            recommended = EmulatorRoutes.isRecommendedRoute("dolphin-handheld.autostart"),
            packageName = "org.dolphinemu.handheld",
        )
        assertTrue(dolphinMain.recommended)
        assertFalse(dolphinLegacy.recommended)
        assertEquals(dolphinMain, automaticEmulatorDefault(listOf(dolphinMain, dolphinLegacy)))

        val secondRecommended = dolphinLegacy.copy(recommended = true)
        assertEquals(null, automaticEmulatorDefault(listOf(dolphinMain, secondRecommended)))
    }

    @Test
    fun onb11_dolphinDevBuildsSupportAutomatedControllerGrant() {
        // INV-ONB-11: Modern Dolphin dev/beta builds (YYMM-NNN such as 2609-81) unlock 1-tap controller setup.
        val profiles = EmulatorMappingProfiles
        val dolphin = checkNotNull(profiles.specForPackage("org.dolphinemu.dolphinemu"))
        assertTrue(profiles.canRequestControllerTree(dolphin, "2609-81"))
        assertTrue(profiles.canRequestControllerTree(dolphin, "2512-1"))
        assertTrue(profiles.canRequestControllerTree(dolphin, "2512"))
        assertFalse(profiles.canRequestControllerTree(dolphin, "2511-99"))
        assertFalse(profiles.canRequestControllerTree(dolphin, "2606a-custom"))
        assertFalse(profiles.canRequestControllerTree(dolphin, "5.0-21383"))
    }

    @Test
    fun onb12_postScanFocusWaitsForFirstCardPlacementBeforeFocusing() {
        // INV-ONB-12: Focus handoff waits until newly scanned ROMs reload AND Card #1 is laid out.
        assertFalse(isFirstCardPlacedForFocus(emptySet(), "game-1"))
        assertFalse(isFirstCardPlacedForFocus(setOf("game-35", "game-36"), "game-1"))
        assertFalse(isFirstCardPlacedForFocus(setOf("game-1"), ""))
        assertTrue(isFirstCardPlacedForFocus(setOf("game-1", "game-2"), "game-1"))

        val finished = ScanSession.Finished(
            status = LibraryScanStatus.Published(
                completeScope = true,
                gameCount = 62L,
                unavailableCount = 0L,
                reviewCount = 0L,
            ),
            files = 64L,
            sequence = 1L,
            platformId = null,
        )
        // Race case: scanFinished arrives while grid still only holds 6 pre-scan Android apps.
        assertFalse(
            isGridReadyForPostScanReset(
                finished = finished,
                lastHandledSequence = null,
                loadedCardsCount = 6,
                publishedBrowseCount = 6L,
                pageLoading = false,
                hasNonAndroidCard = false,
            ),
        )
        // Still loading reloaded page -> wait.
        assertFalse(
            isGridReadyForPostScanReset(
                finished = finished,
                lastHandledSequence = null,
                loadedCardsCount = 48,
                publishedBrowseCount = 68L,
                pageLoading = true,
                hasNonAndroidCard = true,
            ),
        )
        // Reloaded 68 games (62 ROMs + 6 Android) and idle -> ready to scroll & focus Card #1!
        assertTrue(
            isGridReadyForPostScanReset(
                finished = finished,
                lastHandledSequence = null,
                loadedCardsCount = 48,
                publishedBrowseCount = 68L,
                pageLoading = false,
                hasNonAndroidCard = true,
            ),
        )
        // Already handled sequence -> do not re-trigger.
        assertFalse(
            isGridReadyForPostScanReset(
                finished = finished,
                lastHandledSequence = 1L,
                loadedCardsCount = 48,
                publishedBrowseCount = 68L,
                pageLoading = false,
                hasNonAndroidCard = true,
            ),
        )
    }

    @Test
    fun onb13_populatedMicroSdRomFolderPrioritizedOverEmptyInternalStorage() {
        // INV-ONB-13: Populated removable microSD ROM folders rank above empty Internal Storage fallbacks.
        val emptyInternal = DetectedFolderCandidate(
            driveLabel = "Internal Storage",
            volumeId = "primary",
            relativePath = "Games",
            isPrimaryDrive = true,
            hasVerifiedFiles = false,
        )
        val populatedSd = DetectedFolderCandidate(
            driveLabel = "SD Card",
            volumeId = "1234-5678",
            relativePath = "ROMs",
            isPrimaryDrive = false,
            hasVerifiedFiles = true,
        )
        val populatedInternal = emptyInternal.copy(relativePath = "ROMs", hasVerifiedFiles = true)

        assertEquals(
            listOf(populatedSd, emptyInternal),
            DeviceStorageProbe.sortGameHintsForQuickScan(listOf(emptyInternal, populatedSd)),
        )
        assertEquals(
            listOf(populatedInternal, populatedSd),
            DeviceStorageProbe.sortGameHintsForQuickScan(listOf(populatedSd, populatedInternal)),
        )
    }

    @Test
    fun onb14_mainlineStandaloneRoutesAutoDefaultAcrossMajorSystemsAndStayOverridable() {
        // INV-ONB-14: One mainline route per major 3D system auto-defaults over RetroArch or legacy forks.
        val routes = EmulatorRoutes
        val expectedRecommended = listOf(
            "dolphin.autostart",
            "ppsspp.view",
            "duckstation.boot",
            "nethersx2.boot",
            "flycast.view",
            "mupen64plusae.view",
            "melonds.launch",
            "azahar.view",
        )
        for (id in expectedRecommended) {
            assertTrue("Expected $id to be recommended", routes.isRecommendedRoute(id))
        }
        assertFalse(routes.isRecommendedRoute("dolphin-handheld.autostart"))
        assertFalse(routes.isRecommendedRoute("drastic.view"))

        val duckstation = RouteOption(
            routeId = "duckstation.boot",
            label = "DuckStation",
            current = false,
            fingerprint = "fp-duck",
            recommended = routes.isRecommendedRoute("duckstation.boot"),
            packageName = "com.github.stenzek.duckstation",
        )
        val retroArchPs1 = RouteOption(
            routeId = "retroarch.aarch64.playstation",
            label = "RetroArch · SwanStation",
            current = false,
            fingerprint = "fp-ra",
            recommended = routes.isRecommendedRoute("retroarch.aarch64.playstation"),
            packageName = "com.retroarch.aarch64",
        )
        assertEquals(duckstation, automaticEmulatorDefault(listOf(duckstation, retroArchPs1)))
    }
}
