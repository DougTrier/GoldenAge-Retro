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
import com.goldenageretro.launcher.setup.GetMoreFilter
import com.goldenageretro.launcher.setup.OfficialPageReachability
import com.goldenageretro.launcher.setup.classifyOfficialPageResult
import com.goldenageretro.launcher.setup.emulatorCatalogEntries
import com.goldenageretro.launcher.update.EmulatorUpdateCatalog
import com.goldenageretro.security.http.Failure
import com.goldenageretro.security.http.HttpsResult
import com.goldenageretro.security.http.Refusal
import com.goldenageretro.persistence.LaunchChoiceScope
import com.goldenageretro.persistence.LaunchChoiceSnapshot
import com.goldenageretro.persistence.LaunchPreference
import com.goldenageretro.persistence.LibraryGamePreview
import com.goldenageretro.persistence.LibraryScanStatus
import com.goldenageretro.persistence.LibraryTitleSource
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
        assertTrue(isExcludedFromAutoAndroidGames("net.kdt.pojavlaunch", dynamicLaunchers))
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
    fun onb10_autoSetupOffersPlatformArtPickerOnceAndAutoDefaultsUniqueRecommendedEmulator() {
        // INV-ONB-10: First full scan offers explicit platform art picker once, and unique recommended route plays.
        val published = LibraryScanStatus.Published(
            completeScope = true,
            gameCount = 62L,
            unavailableCount = 0L,
            reviewCount = 0L,
        )
        assertTrue(
            FirstRunAutoSetup.shouldOfferPostScanArtPicker(
                platformScopedScan = false,
                status = published,
                alreadyOffered = false,
                freeArtRunning = false,
            ),
        )
        assertFalse(
            FirstRunAutoSetup.shouldOfferPostScanArtPicker(
                platformScopedScan = false,
                status = published,
                alreadyOffered = true,
                freeArtRunning = false,
            ),
        )
        assertFalse(
            FirstRunAutoSetup.shouldOfferPostScanArtPicker(
                platformScopedScan = true,
                status = published,
                alreadyOffered = false,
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

    @Test
    fun onb15_postScanArtPickerRequiresExplicitSelectionOnLargeLibrariesAndFiltersByPlatform() {
        // INV-ONB-15: Post-scan Free Box Art never silently dumps gigabytes for a 7,500-game library.
        // Small libraries pre-select eligible platforms; large libraries (> 150) start unchecked, and
        // downloading only touches explicitly chosen platforms while ignoring unsupported systems.
        fun preview(id: Int, platformId: String) = LibraryGamePreview(
            gameId = UUID(0L, id.toLong()),
            platformId = platformId,
            title = "Game $id",
            titleSource = LibraryTitleSource.SOURCE_LABEL,
            unavailable = false,
            favorite = false,
            hidden = false,
            favoriteRevision = 0L,
            hiddenRevision = 0L,
            identityLinkRevision = 0L,
            editable = true,
        )

        val small = listOf(
            preview(1, "psp"),
            preview(2, "dreamcast"),
            preview(3, "android"),
        )
        val smallOffer = checkNotNull(
            FirstRunAutoSetup.buildPostScanArtOffer(
                games = small,
                freeSpaceBytes = 12_000_000_000L,
                currentArtLimitBytes = null,
                nameForPlatform = { it.uppercase() },
            ),
        )
        assertEquals(2, smallOffer.totalEligibleGames)
        assertFalse(smallOffer.isLargeLibrary)
        assertEquals(setOf("psp", "dreamcast"), smallOffer.initialSelectedPlatformIds)

        val huge = (1..200).map { preview(it, "arcade") } + listOf(preview(201, "psp"))
        val hugeOffer = checkNotNull(
            FirstRunAutoSetup.buildPostScanArtOffer(
                games = huge,
                freeSpaceBytes = 4_000_000_000L,
                currentArtLimitBytes = null,
                nameForPlatform = { it.uppercase() },
            ),
        )
        assertEquals(201, hugeOffer.totalEligibleGames)
        assertTrue(hugeOffer.isLargeLibrary)
        assertEquals(emptySet<String>(), hugeOffer.initialSelectedPlatformIds)

        val pspOnly = FirstRunAutoSetup.filterGamesForSelectedPlatforms(huge, setOf("psp"))
        assertEquals(1, pspOnly.size)
        assertEquals("psp", pspOnly.single().platformId)
        assertTrue(FirstRunAutoSetup.filterGamesForSelectedPlatforms(huge, emptySet()).isEmpty())

        // Layout clipping regression guard: platform checklist must use flex weight inside bounded height
        // so Download Art and Skip for now footer actions always stay visible on landscape handhelds.
        val dialogSrc = SourceRule.structural(
            "src/main/java/com/goldenageretro/launcher/setup/PostScanArtPickerDialog.kt",
            rule = "PostScanArtPickerDialog keeps footer buttons visible on compact landscape screens",
        )
        assertTrue("Dialog must bound height", dialogSrc.contains("fillMaxHeight("))
        assertTrue("Platform list must flex with weight(1f)", dialogSrc.contains(".weight(1f"))
    }

    @Test
    fun onb16_emulatorCatalogFiltersToScannedPlatformsAndRanksRetroArchAndStartersFirst() {
        // INV-ONB-16: Emulator list covers only scanned platforms (when present) with RetroArch #1,
        // followed by top standalone emulators for those platforms, and already-installed last.
        val scoped = emulatorCatalogEntries(
            installed = emptySet(),
            scannedPlatforms = setOf("psp", "gamecube"),
        ).getValue(GetMoreFilter.NOT_INSTALLED)
        assertEquals("retroarch", scoped.first().id)
        val ids = scoped.map { it.id }
        assertTrue("Expected Dolphin for GameCube", "dolphin" in ids)
        assertTrue("Expected PPSSPP for PSP", "ppsspp" in ids)
        assertFalse("Unscanned Vita3K should not clutter PSP/GC list", "vita3k" in ids)
        assertFalse("Unscanned aPS3e should not clutter PSP/GC list", "aps3e" in ids)

        // Installed emulators move cleanly out of Not Installed and sort after uninstalled in All.
        val afterInstall = emulatorCatalogEntries(
            installed = setOf("com.retroarch.aarch64"),
            scannedPlatforms = setOf("psp", "gamecube"),
        )
        assertFalse(afterInstall.getValue(GetMoreFilter.NOT_INSTALLED).any { it.id == "retroarch" })
        assertEquals("retroarch", afterInstall.getValue(GetMoreFilter.ALL).last().id)
    }

    @Test
    fun onb17_zeroEmulatorsAfterScanTriggersScannedPlatformEmulatorSetupOffer() {
        // INV-ONB-17: Fresh scan with zero installed emulators covering scanned ROMs offers Emulator Setup;
        // once any emulator covering a scanned platform is installed, offer does not interrupt.
        val scanned = setOf("psp", "dreamcast")
        assertTrue(FirstRunAutoSetup.shouldOfferPostScanEmulatorCatalog(scanned, emptySet()))
        assertTrue(
            FirstRunAutoSetup.shouldOfferPostScanEmulatorCatalog(scanned, setOf("org.dolphinemu.dolphinemu")),
        )
        assertFalse(
            FirstRunAutoSetup.shouldOfferPostScanEmulatorCatalog(scanned, setOf("org.ppsspp.ppsspp")),
        )
        assertFalse(
            FirstRunAutoSetup.shouldOfferPostScanEmulatorCatalog(scanned, setOf("com.retroarch.aarch64")),
        )
        assertFalse(FirstRunAutoSetup.shouldOfferPostScanEmulatorCatalog(emptySet(), emptySet()))
    }

    @Test
    fun onb18_failureFirstEmulatorLinkProbeFlagsBrokenLinksAndOfflineWithoutOpeningDeadPage() {
        // INV-ONB-18: Runtime probe distinguishes reachable pages/WAF/redirects from 404/410 dead links and offline.
        assertEquals(
            OfficialPageReachability.OfflineOrUnreachable,
            classifyOfficialPageResult(HttpsResult.Failed(Failure.Unresolved, "UnknownHostException")),
        )
        assertEquals(
            OfficialPageReachability.OfflineOrUnreachable,
            classifyOfficialPageResult(HttpsResult.Failed(Failure.Timeout, "SocketTimeoutException")),
        )
        assertEquals(
            OfficialPageReachability.Reachable,
            classifyOfficialPageResult(HttpsResult.Failed(Failure.TooLarge, "BodyTooLarge")),
        )
        assertEquals(
            OfficialPageReachability.OfflineOrUnreachable,
            classifyOfficialPageResult(HttpsResult.Refused(Refusal.Destination)),
        )
        assertEquals(
            OfficialPageReachability.Reachable,
            classifyOfficialPageResult(HttpsResult.Paused(12345L)),
        )
    }

    @Test
    fun onb19_starterPackEmulatorsSupportDirectVerifiedApkFeeds() {
        // INV-ONB-19: RetroArch, Dolphin, and PPSSPP expose direct cert-pinned official feeds so users never
        // have to hunt through confusing web download pages on handhelds, and new upstream builds auto-resolve.
        val direct = emulatorCatalogEntries(
            installed = emptySet(),
            scannedPlatforms = setOf("nes", "gamecube", "psp"),
        ).getValue(GetMoreFilter.DIRECT_ONLY)
        assertEquals("retroarch", direct.first().id)
        val ids = direct.map { it.id }
        assertTrue("RetroArch must be 1-tap direct install", "retroarch" in ids)
        assertTrue("Dolphin must be 1-tap direct install", "dolphin" in ids)
        assertTrue("PPSSPP must be 1-tap direct install", "ppsspp" in ids)
        for (id in listOf("retroarch", "dolphin", "ppsspp")) {
            val entry = direct.first { it.id == id }
            assertTrue("Missing direct feed URL for $id", !entry.releaseApiUrl.isNullOrBlank())
            assertTrue("Missing pinned cert for $id", entry.directCertSha256Allowlist.isNotEmpty())
        }
    }

    @Test
    fun onb20_recommendedConsensusEmulatorsSortAboveAlternativesAndDelistedClassicBoyRemoved() {
        // INV-ONB-20: Consensus #1 emulators per platform always sort above secondary forks, and delisted
        // Play Store entries (ClassicBoy Lite) stay excluded from the catalog.
        assertEquals(null, EmulatorUpdateCatalog.entryForPackage("com.portableandroid.classicboyLite"))
        val available = emulatorCatalogEntries(
            installed = emptySet(),
            scannedPlatforms = setOf("nintendo-3ds", "ps2", "xbox", "ps-vita", "psp", "gamecube", "dreamcast"),
        ).getValue(GetMoreFilter.NOT_INSTALLED)
        val recCount = available.count { it.id in EmulatorUpdateCatalog.RECOMMENDED_IDS }
        assertTrue("Expected consensus recommended picks at top", recCount >= 6)
        assertTrue(
            "Every recommended pick must appear before all secondary alternatives",
            available.take(recCount).all { it.id in EmulatorUpdateCatalog.RECOMMENDED_IDS },
        )
        assertEquals("retroarch", available.first().id)
        val topIds = available.take(recCount).map { it.id }
        assertTrue("Azahar must be the consensus 3DS pick", "azahar" in topIds)
        assertFalse("Borked3DS must stay below Recommended divider", "borked3ds" in topIds)
        assertFalse("Citra MMJ must stay below Recommended divider", "citra_mmj" in topIds)
        assertFalse("ARMSX2 must stay below Recommended divider", "armsx2" in topIds)
    }
}
