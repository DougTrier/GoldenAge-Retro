/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.goldenageretro.hardware.NavigationRoute
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryScanController
import com.goldenageretro.persistence.NeedsReviewService

/** The page a page destination opens (baseline 248); null for a setting. A closed map: nothing else is reachable. */
internal fun pageOf(destination: LocalNavigationDestination): Page? = when (destination) {
    LocalNavigationDestination.BBS_PAGE -> Page.BBS
    LocalNavigationDestination.LIBRARY_PAGE -> Page.LIBRARY
    LocalNavigationDestination.APPS_PAGE -> Page.APPS
    LocalNavigationDestination.SETTINGS_PAGE -> Page.SETTINGS
    LocalNavigationDestination.MANUAL_PAGE -> Page.MANUAL
    else -> null
}

/** A destination's exact route, as 128's catalog resolves it. */
private val LocalNavigationDestination.route: NavigationRoute get() = NavigationRoute(kind, key)

/** Grouped platform/service dependencies for [ShellSettingsHost], eliminating 21-parameter prop drilling. */
internal class ShellSettingsDeps(
    val openHomeSettings: () -> Boolean,
    val review: NeedsReviewService?,
    val folders: LibraryFolderSelection?,
    val scans: LibraryScanController?,
    val libraryPaused: Boolean,
    val reviewRead880: (suspend () -> NeedsReviewService.Load)?,
)

/** Records the exact landing page/section and origin for a single-shot local-navigation Back return. */
internal data class LocalLandingReturn(val page: Page, val section: String, val origin: LocalReturn)

/**
 * Single source of truth for [FoundationShell] tab, section, overlay, and local-navigation state.
 * Persists user-facing page/section/tile/group selections across recreation via [Saver] while keeping
 * ephemeral overlays, voice/search handbacks, and local-navigation returns strictly in memory.
 */
@Stable
internal class ShellRouterState(
    initialPageName: String = Page.LIBRARY.name,
    initialSection: String = "",
    initialManualResources: Boolean = false,
    initialSettingsTile: String? = null,
    initialSettingsGroup: String? = null,
    initialReturnToDeviceSetup: Boolean = false,
    initialOfferedSetupScreens: Boolean = false,
) {
    var pageName by mutableStateOf(initialPageName)
    var section by mutableStateOf(initialSection)
    var manualResources by mutableStateOf(initialManualResources)
    var returnToDeviceSetup by mutableStateOf(initialReturnToDeviceSetup)
    // Returning via Back skips the optional screen question for this setup session.
    var offeredSetupScreens by mutableStateOf(
        initialOfferedSetupScreens || (initialReturnToDeviceSetup && initialSection == "arrange"),
    )

    // Back returns to the screen it came from (INV-639): the Settings tile last opened and the group last chosen.
    var settingsTile by mutableStateOf(initialSettingsTile)
    var settingsGroup by mutableStateOf(initialSettingsGroup)
    var settingsGroupNonce by mutableIntStateOf(0)

    // Look up details (baseline 118) opens Settings with Artwork first; kept within Settings, forgotten once left.
    var artFirst by mutableStateOf(false)

    // Controller quick actions (WF-10) and top-level modal overlays.
    var quickOpen by mutableStateOf(false)
    var randomOpen by mutableStateOf(false)
    var androidOpen by mutableStateOf(false)
    var nativePortsOpen by mutableStateOf(false)
    var collectionsOpen by mutableStateOf(false)
    var discoverOpen by mutableStateOf(false)
    // Save only the visit token. Never replay a song, a URI or a warp request after recreation.
    var hopVisit by mutableStateOf<Long?>(null)
        private set
    var discoverLaunch by mutableStateOf<com.goldenageretro.launcher.catalog.timemachine.TimeMachineLaunchRequest?>(null)
    var shortcutsOpen by mutableStateOf(false)
    var hopOpen by mutableStateOf(false)
    var hopInitialTrack by mutableStateOf<com.goldenageretro.launcher.hop.HopTrack?>(null)
    var hopInitialDeckMode by mutableStateOf<com.goldenageretro.launcher.hop.HopDeckMode?>(null)

    // In-memory local-navigation return, tile highlight, Manual topic, and Library handback/platform landing.
    var returnTo by mutableStateOf<LocalLandingReturn?>(null)
    var highlight by mutableStateOf<String?>(null)
    var manualRequest by mutableStateOf<ManualTopicRequest?>(null)
    var handedBack by mutableStateOf<LocalReturn?>(null)
    var platformRequest by mutableStateOf<PlatformLibraryRequest?>(null)
    var navigationTurn by mutableIntStateOf(0)

    val page: Page get() = Page.entries.firstOrNull { it.name == pageName } ?: Page.LIBRARY

    val liveSettingsCategory: String
        get() = when {
            highlight != null -> SettingsTileKey.entries.firstOrNull { it.key == highlight }?.category882()?.name
            artFirst -> SettingsTileKey.SCRAPER.category882().name
            settingsTile != null -> SettingsTileKey.entries.firstOrNull { it.key == settingsTile }?.category882()?.name
            settingsGroup != null -> settingsGroup
            else -> null
        } ?: SettingsCategory882.LIBRARY.name

    /** Applies a category chosen inside SettingsTiles, clearing stale return/art overrides. */
    fun selectSettingsGroup(cat: String) {
        settingsGroup = cat
        settingsTile = null
        artFirst = false
    }

    /** Applies an explicit category tap from the Thor Lower Deck, forcing SettingsTiles to sync. */
    fun selectSettingsCategoryFromDeck(cat: String): String {
        settingsGroup = cat
        settingsGroupNonce++
        settingsTile = null
        artFirst = false
        highlight = null
        val nextSection = when (cat) {
            SettingsCategory882.SHARE.name -> "share"
            SettingsCategory882.SETUP.name -> "device-setup"
            else -> ""
        }
        returnToDeviceSetup = false
        openSettingsSection(nextSection)
        return nextSection
    }

    fun overlayFlags(): List<Boolean> = listOf(
        quickOpen, randomOpen, androidOpen, nativePortsOpen, collectionsOpen, discoverOpen, shortcutsOpen, hopOpen,
    )

    fun dismissOverlays() {
        quickOpen = false
        randomOpen = false
        androidOpen = false
        nativePortsOpen = false
        collectionsOpen = false
        discoverOpen = false
        discoverLaunch = null
        hopVisit = null
        shortcutsOpen = false
        hopOpen = false
        hopInitialTrack = null
        hopInitialDeckMode = null
    }

    fun openMusicEdition(focus: com.goldenageretro.launcher.hop.MusicFocus) {
        if (!hopOpen) return
        val request = focus.request()
        dismissOverlays()
        discoverLaunch = request
        hopVisit = request.requestId
        discoverOpen = true
    }

    /** Ignore a late companion click after the original newspaper has already closed. */
    fun finishDiscover(visit: Long?, returnToHop: Boolean = false) {
        if (!discoverOpen || hopVisit != visit) return
        discoverOpen = false
        discoverLaunch = null
        hopVisit = null
        if (returnToHop && visit != null) openHop()
    }

    /** Opens The Hop overlay cleanly, optionally selecting the matching physical deck (Vinyl/CD/Cassette) and playing [track]. */
    fun openHop(
        track: com.goldenageretro.launcher.hop.HopTrack? = null,
        deckMode: com.goldenageretro.launcher.hop.HopDeckMode? = null,
    ) {
        dismissOverlays()
        hopInitialTrack = track
        hopInitialDeckMode = deckMode
        hopOpen = true
    }

    fun selectTab(target: Page, targetSection: String = "") {
        val leavingPage = pageName != target.name
        navigationTurn++
        returnTo = null
        handedBack = null
        platformRequest = null
        highlight = null
        manualRequest = null
        if (leavingPage) artFirst = false
        returnToDeviceSetup = false
        pageName = target.name
        section = targetSection
    }

    fun openSettingsSection(targetSection: String) {
        if (pageName != Page.SETTINGS.name) artFirst = false
        if (targetSection !in DEVICE_SETUP_SUBSECTIONS) returnToDeviceSetup = false
        pageName = Page.SETTINGS.name
        section = targetSection
    }

    /** Opens a Settings sub-section from the Device Setup wizard so Back returns directly to the wizard. */
    fun openFromDeviceSetup(targetSection: String) {
        if (targetSection == "arrange") offeredSetupScreens = true
        returnToDeviceSetup = targetSection in DEVICE_SETUP_SUBSECTIONS
        pageName = Page.SETTINGS.name
        section = targetSection
    }

    /** Handles Back inside Settings sections, returning to Device Setup when launched from the wizard. */
    fun handleSettingsSectionBack() {
        if (returnToDeviceSetup && section in DEVICE_SETUP_SUBSECTIONS) {
            returnToDeviceSetup = false
            section = "device-setup"
        } else {
            returnToDeviceSetup = false
            section = ""
        }
    }

    fun openLibraryRoot() {
        dismissOverlays()
        if (pageName != Page.LIBRARY.name) artFirst = false
        pageName = Page.LIBRARY.name
        section = ""
    }

    fun openBbsTab() {
        dismissOverlays()
        if (pageName != Page.BBS.name) artFirst = false
        pageName = Page.BBS.name
    }

    fun openManualTopic(topic: String) {
        randomOpen = false
        if (pageName != Page.MANUAL.name) artFirst = false
        pageName = Page.MANUAL.name
        section = ""
        manualRequest = ManualTopicRequest(topic)
    }

    fun openVoiceReturn() {
        if (pageName != Page.SETTINGS.name) artFirst = false
        pageName = Page.SETTINGS.name
        section = "voice"
    }

    fun lookUpDetails() {
        artFirst = true
        section = ""
        settingsGroup = null
    }

    fun openGlobalVoiceSearch(heard: String) {
        navigationTurn++
        returnTo = null
        platformRequest = null
        highlight = null
        manualRequest = null
        if (pageName != Page.LIBRARY.name) artFirst = false
        handedBack = LocalReturn(
            Page.LIBRARY.name, "", heard, heard = true,
            scope = LocalSearchScope.ALL, libraryView = null, libraryViewPresent = true,
        )
        pageName = Page.LIBRARY.name
        section = ""
    }

    /** Clears ephemeral landing artifacts once navigation moves away from the landing page/section. */
    fun reconcileLanding() {
        val currentPage = page
        if (currentPage != Page.SETTINGS) artFirst = false
        if (returnTo?.let { it.page == currentPage && it.section == section } != true) returnTo = null
        if (currentPage != Page.SETTINGS || section.isNotEmpty()) highlight = null
        if (currentPage != Page.MANUAL) manualRequest = null
        if (currentPage != Page.LIBRARY) platformRequest = null
        if (handedBack?.let { it.page == currentPage.name && it.section == section } != true) handedBack = null
    }

    fun isOnLocalReturnLanding(): Boolean = returnTo?.let { it.page == page && it.section == section } == true

    /**
     * One closed transition for a place found in [from], revalidated against [liveProjection].
     * Returns true if navigation occurred, false if stale or not exposed.
     */
    fun openLocalPlace(
        place: LocalPlace,
        from: LocalProjection,
        liveProjection: LocalProjection?,
        query: String?,
        heard: Boolean,
        scope: LocalSearchScope,
    ): Boolean {
        if (liveProjection == null || liveProjection !== from) return false
        val tile = (place as? LocalPlace.Setting)?.destination?.let(SettingsTileKey::of)
        val landing = when (place) {
            is LocalPlace.Page ->
                place.destination.takeIf { liveProjection.places.resolve(it.route) == it }?.let(::pageOf)
            is LocalPlace.Setting -> Page.SETTINGS.takeIf {
                liveProjection.places.resolve(place.destination.route) == place.destination && tile != null
            }
            is LocalPlace.Help -> Page.MANUAL.takeIf { liveProjection.topicTitle(place.topicId) != null }
        } ?: return false
        val landingSection = tile?.landingSection ?: ""
        val origin = LocalReturn(pageName, section, query, heard, scope)
        highlight = tile?.landingHighlight
        manualRequest = (place as? LocalPlace.Help)?.let { ManualTopicRequest(it.topicId) }
        handedBack = null
        returnTo = if (origin.page == landing.name && origin.section == landingSection) null
            else LocalLandingReturn(landing, landingSection, origin)
        if (pageName != landing.name) artFirst = false
        pageName = landing.name
        section = landingSection
        return true
    }

    /** Opens a Library platform view from local navigation, rejecting stale turns or paused library. */
    fun openPlatform(
        view: PlatformLibraryView,
        query: String?,
        heard: Boolean,
        scope: LocalSearchScope,
        supplied: LocalReturn?,
        libraryAvailable: Boolean,
        issuedTurn: Int,
        issuedPage: String,
        issuedSection: String,
    ): Boolean {
        if (!libraryAvailable || issuedTurn != navigationTurn || issuedPage != pageName ||
            issuedSection != section) return false
        val origin = LocalReturn(
            pageName, section, query, heard, scope,
            supplied?.libraryView.takeIf { pageName == Page.LIBRARY.name },
            supplied?.libraryPlatform.takeIf { pageName == Page.LIBRARY.name },
            libraryViewPresent = pageName == Page.LIBRARY.name && supplied?.libraryViewPresent == true,
        )
        returnTo = LocalLandingReturn(Page.LIBRARY, "", origin)
        handedBack = null
        highlight = null
        manualRequest = null
        platformRequest = PlatformLibraryRequest(view)
        if (pageName != Page.LIBRARY.name) artFirst = false
        pageName = Page.LIBRARY.name
        section = ""
        return true
    }

    /** Handles Back on a local-navigation landing, restoring origin page/section/query once. */
    fun handleLocalBack(): Boolean {
        val landing = returnTo ?: return false
        if (landing.page.name != pageName || landing.section != section) return false
        val origin = landing.origin
        navigationTurn++
        returnTo = null
        handedBack = origin
        if (pageName != origin.page) artFirst = false
        pageName = origin.page
        section = origin.section
        return true
    }

    fun consumeHandedBack(taken: LocalReturn) {
        if (handedBack === taken) handedBack = null
    }

    fun consumeManualRequest(taken: ManualTopicRequest) {
        if (manualRequest === taken) manualRequest = null
    }

    fun consumePlatformRequest(taken: PlatformLibraryRequest) {
        if (platformRequest === taken) platformRequest = null
    }

    companion object {
        val DEVICE_SETUP_SUBSECTIONS = setOf("folders", "bios", "emulators", "arrange")

        val Saver: Saver<ShellRouterState, Any> = listSaver(
            save = {
                listOf(
                    it.pageName, it.section, it.manualResources,
                    it.settingsTile, it.settingsGroup, it.returnToDeviceSetup,
                    it.offeredSetupScreens, it.discoverOpen, it.hopOpen,
                    it.randomOpen, it.androidOpen, it.nativePortsOpen, it.collectionsOpen, it.shortcutsOpen, it.hopVisit,
                )
            },
            restore = { saved ->
                ShellRouterState(
                    initialPageName = saved[0] as String,
                    initialSection = saved[1] as String,
                    initialManualResources = saved[2] as Boolean,
                    initialSettingsTile = saved[3] as String?,
                    initialSettingsGroup = saved[4] as String?,
                    initialReturnToDeviceSetup = saved.getOrNull(5) as? Boolean ?: false,
                    initialOfferedSetupScreens = saved.getOrNull(6) as? Boolean ?: false,
                ).apply {
                    discoverOpen = saved.getOrNull(7) as? Boolean ?: false
                    // Restore the destination only. A prior play request is a one-shot action.
                    hopOpen = saved.getOrNull(8) as? Boolean ?: false
                    randomOpen = saved.getOrNull(9) as? Boolean ?: false
                    androidOpen = saved.getOrNull(10) as? Boolean ?: false
                    nativePortsOpen = saved.getOrNull(11) as? Boolean ?: false
                    collectionsOpen = saved.getOrNull(12) as? Boolean ?: false
                    shortcutsOpen = saved.getOrNull(13) as? Boolean ?: false
                    if (discoverOpen) hopVisit = saved.getOrNull(14) as? Long
                }
            },
        )
    }
}

@Composable
internal fun rememberShellRouterState(): ShellRouterState =
    rememberSaveable(saver = ShellRouterState.Saver) { ShellRouterState() }
