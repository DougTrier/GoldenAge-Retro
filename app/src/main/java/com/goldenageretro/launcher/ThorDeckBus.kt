/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.goldenageretro.launcher.art.GameArt
import com.goldenageretro.launcher.art.MediaKind
import com.goldenageretro.launcher.hop.ThorHopDeckState

/** Active top-level modal that owns the companion Lower Deck (prevents stale lower-screen content). */
internal enum class ThorDeckModal { NONE, UPPER_ONLY, RANDOM, COLLECTIONS, DISCOVER, BROADCAST, TYPEWRITER, HOP }

internal fun ShellRouterState.deckModal(): ThorDeckModal = when {
    quickOpen || androidOpen || nativePortsOpen || shortcutsOpen -> ThorDeckModal.UPPER_ONLY
    hopOpen -> ThorDeckModal.HOP
    randomOpen -> ThorDeckModal.RANDOM
    collectionsOpen -> ThorDeckModal.COLLECTIONS
    discoverOpen -> ThorDeckModal.DISCOVER
    else -> ThorDeckModal.NONE
}

/** One platform pill shown on the Library Lower Command Deck. */
internal data class ThorDeckPlatform(val id: String?, val name: String, val count: Long?, val selected: Boolean)

/** Currently focused or highlighted game summary on the Library Lower Command Deck. */
internal data class ThorDeckHighlight(
    val gameKey: String,
    val title: String,
    val system: String,
    val subtitle: String?,
    val favorite: Boolean,
    val onOpen: () -> Unit,
    val onPlay: () -> Unit,
    val selecting: Boolean = false,
) {
    fun sameData(other: ThorDeckHighlight): Boolean =
        gameKey == other.gameKey && title == other.title && system == other.system &&
            subtitle == other.subtitle && favorite == other.favorite && selecting == other.selecting
}

internal enum class DeckLibraryView {
    ALL, FAVORITES, ANDROID, NATIVE_PORTS, PC_STEAM, OTHER;

    val inline: Boolean get() = this == NATIVE_PORTS || this == PC_STEAM
}

/** Read-only snapshot + callbacks owned by LibraryBrowser for the Thor Lower Command Deck (Library400). */
internal data class ThorLibraryDeckState(
    val viewName: String,
    val selectedView: DeckLibraryView,
    val libraryCount: Long?,
    val searchWords: String,
    val shownCount: Int,
    val totalCount: Long?,
    val favoritesCount: Long?,
    val lettersMode: Boolean,
    val platforms: List<ThorDeckPlatform>,
    val highlight: ThorDeckHighlight?,
    val onSelectAll: () -> Unit,
    val onSelectFavorites: () -> Unit,
    val onSelectPlatform: (String?) -> Unit,
    val onClearSearch: () -> Unit,
    val onToggleLetters: () -> Unit,
    val onOpenRandom: (() -> Unit)?,
    val onOpenCollections: (() -> Unit)?,
    val onOpenDiscover: (() -> Unit)?,
    val onOpenAndroidGames: (() -> Unit)?,
    val onOpenNativePorts: () -> Unit,
    val onOpenShortcuts: (() -> Unit)?,
    @StringRes val searchStatus: Int? = null,
    val androidCount: Long? = null,
    val nativePortsCount: Long? = null,
    val pcSteamCount: Long? = null,
) {
    fun sameData(other: ThorLibraryDeckState): Boolean =
        selectedView == other.selectedView && libraryCount == other.libraryCount &&
        viewName == other.viewName && searchWords == other.searchWords && shownCount == other.shownCount &&
            searchStatus == other.searchStatus && totalCount == other.totalCount &&
            favoritesCount == other.favoritesCount &&
            androidCount == other.androidCount &&
            nativePortsCount == other.nativePortsCount &&
            pcSteamCount == other.pcSteamCount &&
            lettersMode == other.lettersMode && platforms == other.platforms &&
            (onOpenRandom != null) == (other.onOpenRandom != null) &&
            (onOpenCollections != null) == (other.onOpenCollections != null) &&
            (onOpenDiscover != null) == (other.onOpenDiscover != null) &&
            (onOpenAndroidGames != null) == (other.onOpenAndroidGames != null) &&
            (onOpenShortcuts != null) == (other.onOpenShortcuts != null) &&
            ((highlight == null && other.highlight == null) ||
                (highlight != null && other.highlight != null && highlight.sameData(other.highlight)))
}

/** Full-screen media promoted from the Lower Game Dossier to the larger 6.0" Upper Display on dual screen. */
internal data class ThorCinemaMedia(
    val title: String,
    val kind: MediaKind,
    val kindLabel: String,
    val uri: Uri,
    val tabs: List<Pair<MediaKind, String>>,
    val art: GameArt,
    val gameFileName: String? = null,
    val pictureRevision: Int = 0,
    val soundOn: Boolean = true,
    val onToggleSound: (() -> Unit)? = null,
    val onSelectKind: (MediaKind) -> Unit,
    val onStep: (Int) -> Unit,
    val onClose: () -> Unit,
) {
    fun sameData(other: ThorCinemaMedia): Boolean =
        title == other.title && kind == other.kind && kindLabel == other.kindLabel &&
            uri == other.uri && tabs == other.tabs && art === other.art &&
            gameFileName == other.gameFileName && pictureRevision == other.pictureRevision &&
            soundOn == other.soundOn && (onToggleSound != null) == (other.onToggleSound != null)
}

/** Read-only snapshot + callbacks owned by RandomGamePanel for the Lower Nostalgia Jackpot Console. */
internal data class ThorRandomDeckState(
    val poolSize: Int,
    val activeSystemsText: String,
    val spinning: Boolean,
    val winnerGameId: String?,
    val winnerPlatformId: String?,
    val winnerTitle: String?,
    val winnerSystem: String?,
    val winnerMeta: String?,
    val art: GameArt,
    val onSpin: () -> Unit,
    val onPlayWinner: (() -> Unit)?,
    val onExit: () -> Unit,
) {
    fun sameData(other: ThorRandomDeckState): Boolean =
        poolSize == other.poolSize && activeSystemsText == other.activeSystemsText &&
            spinning == other.spinning && winnerGameId == other.winnerGameId &&
            winnerPlatformId == other.winnerPlatformId && winnerTitle == other.winnerTitle &&
            winnerSystem == other.winnerSystem && winnerMeta == other.winnerMeta &&
            (onPlayWinner != null) == (other.onPlayWinner != null) && art === other.art
}

/** Read-only snapshot + callbacks owned by CollectionsPanel for the Lower Collection Builder Deck. */
internal data class ThorCollectionsDeckState(
    val activeCount: Int,
    val openCollectionName: String?,
    val onCreateTemplate: (String) -> Unit,
    val onClose: () -> Unit,
) {
    fun sameData(other: ThorCollectionsDeckState): Boolean =
        activeCount == other.activeCount && openCollectionName == other.openCollectionName
}

/** Read-only snapshot + callbacks owned by DiscoverPanel for the Lower Era & Catalog Deck. */
internal data class ThorDiscoverDeckState(
    val selectedPlatformName: String?,
    val activeEra: String,
    val eras: List<String>,
    val onSelectEra: (String) -> Unit,
    val onAllPlatforms: () -> Unit,
    val onClose: () -> Unit,
    val timeMachinePanel: (@Composable (androidx.compose.ui.Modifier) -> Unit)? = null,
) {
    fun sameData(other: ThorDiscoverDeckState): Boolean =
        selectedPlatformName == other.selectedPlatformName && activeEra == other.activeEra && eras == other.eras &&
            (timeMachinePanel != null) == (other.timeMachinePanel != null)
}

/** Read-only snapshot + callbacks owned by AppsPage for the Lower App Category & Inspector Deck. */
internal data class ThorAppsDeckState(
    val totalCount: Int,
    val activeCategory: String,
    val categories: List<String>,
    val focusedAppName: String?,
    val onSelectCategory: (String) -> Unit,
    val onOpenFocused: (() -> Unit)?,
    val onInfoFocused: (() -> Unit)?,
    val onRefresh: () -> Unit,
    val onOpenSources: () -> Unit,
) {
    fun sameData(other: ThorAppsDeckState): Boolean =
        totalCount == other.totalCount && activeCategory == other.activeCategory &&
            categories == other.categories && focusedAppName == other.focusedAppName &&
            (onOpenFocused != null) == (other.onOpenFocused != null) &&
            (onInfoFocused != null) == (other.onInfoFocused != null)
}

/** Read-only snapshot + callbacks for the Lower Midnight-CRT Modem Deck. */
internal data class ThorBbsDeckState(
    val online: Boolean,
    val boardName: String,
    val number: String?,
    val friendsOn: Int,
    val limit: Int,
    val missed: Int,
    val activeSection: String,
    val onTogglePower: () -> Unit,
    val onOpenSection: (String) -> Unit,
    val modemPanel: (@Composable (androidx.compose.ui.Modifier) -> Unit)? = null,
    val waitingCount: Int = 0,
    val devicesCount: Int = 0,
) {
    fun sameData(other: ThorBbsDeckState): Boolean =
        online == other.online && boardName == other.boardName && number == other.number &&
            friendsOn == other.friendsOn && limit == other.limit && missed == other.missed &&
            activeSection == other.activeSection &&
            waitingCount == other.waitingCount && devicesCount == other.devicesCount &&
            (modemPanel != null) == (other.modemPanel != null)
}

/** Read-only snapshot + callbacks owned by ManualWorkspace for the Lower Dual-Screen Manual Deck. */
internal data class ThorManualDeckState(
    val showingResources: Boolean,
    val followSettings: Boolean,
    val followLoaded: Boolean,
    val settingsPaneOpen: Boolean,
    val activeTopicId: String?,
    val activeResourceCategory: String?,
    val linkedSettingLabel: String?,
    val chapters: List<ManualDeckEntry>,
    val resourceCategories: List<ManualDeckEntry>,
    val onSelectBook: (Boolean) -> Unit,
    val onToggleFollow: () -> Unit,
    val onToggleSettingsPane: () -> Unit,
    val onGoToLinkedSetting: (() -> Unit)?,
    val onJumpChapter: (String) -> Unit,
    val onSelectResourceCategory: (String?) -> Unit,
    val onClose: () -> Unit,
) {
    fun sameData(other: ThorManualDeckState): Boolean =
        showingResources == other.showingResources && followSettings == other.followSettings &&
            followLoaded == other.followLoaded && settingsPaneOpen == other.settingsPaneOpen &&
            activeTopicId == other.activeTopicId && activeResourceCategory == other.activeResourceCategory &&
            linkedSettingLabel == other.linkedSettingLabel && chapters == other.chapters &&
            resourceCategories == other.resourceCategories &&
            (onGoToLinkedSetting != null) == (other.onGoToLinkedSetting != null)
}

/** Read-only snapshot + callbacks owned by FoundationShell/SettingsTiles for the Persistent Settings Navigator. */
internal data class ThorSettingsDeckState(
    val selectedCategory: String,
    val activeSection: String,
    val onSelectCategory: (String) -> Unit,
    val onBackToSettings: () -> Unit,
    val onOpenUpdates: (() -> Unit)?,
    val onOpenEmulators: (() -> Unit)? = null,
) {
    fun sameData(other: ThorSettingsDeckState): Boolean =
        selectedCategory == other.selectedCategory && activeSection == other.activeSection &&
            (onOpenUpdates != null) == (other.onOpenUpdates != null) &&
            (onOpenEmulators != null) == (other.onOpenEmulators != null)
}

/** Read-only snapshot + callbacks owned by RecordDot for the Lower Broadcast Studio Deck. */
internal data class ThorBroadcastDeckState(
    val recording: Boolean,
    val onRecord: () -> Unit,
    val onGoLive: () -> Unit,
    val onStop: () -> Unit,
    val onOpenRecordings: () -> Unit,
    val onClose: () -> Unit,
) {
    fun sameData(other: ThorBroadcastDeckState): Boolean = recording == other.recording
}

/**
 * Data-deduplicated Compose slot for companion deck snapshots.
 * Always keeps the freshest callbacks in [latest] while only writing [snapshot] when display data actually changes,
 * eliminating per-recomposition companion-display invalidation churn caused by fresh lambda instances.
 */
internal class ThorDeckSlot<T : Any>(
    private val canAct: () -> Boolean = { true },
    private val sameData: (T, T) -> Boolean,
) {
    private var snapshot by mutableStateOf<T?>(null)
    @Volatile private var latest: T? = null
    internal var writeCount: Int = 0
        private set

    var value: T?
        get() = snapshot
        set(next) {
            latest = next
            val prev = snapshot
            if (prev == null || next == null || !sameData(prev, next)) {
                if (prev !== next) {
                    snapshot = next
                    writeCount++
                }
            }
        }

    /** A tap can arrive before the companion display redraws after a dialog opens or closes. */
    fun act(block: (T) -> Unit) {
        if (canAct()) latest?.let(block)
    }
}

/**
 * In-memory, main-thread dual-screen deck coordinator owned by FoundationShell.
 * Strictly read-only snapshots + caller-owned callbacks: no database reads, no persisted state, no launch authority.
 */
internal class ThorDeckBus(private val shellModal: () -> ThorDeckModal = { ThorDeckModal.NONE }) {
    var activePage by mutableStateOf(Page.LIBRARY)
    var typewriterController by mutableStateOf<com.goldenageretro.launcher.typewriter.TypewriterController?>(null)
    val activeModal: ThorDeckModal get() = when {
        typewriterController?.let { it.active && it.hostedOnSecondary } == true -> ThorDeckModal.TYPEWRITER
        broadcast != null -> ThorDeckModal.BROADCAST
        else -> shellModal()
    }

    private fun <T : Any> slot(sameData: (T, T) -> Boolean, owner: ThorDeckModal = ThorDeckModal.NONE) =
        ThorDeckSlot({ activeModal == owner }, sameData)

    internal val cinemaSlot = ThorDeckSlot<ThorCinemaMedia> { a, b -> a.sameData(b) }
    // Library sheets belong to their display. They must not be treated as shell navigation,
    // which closes an already open game dossier. Block both the visible controls and queued taps.
    var libraryDialog by mutableStateOf<(() -> Boolean)?>(null)
    val libraryActionsAvailable: Boolean get() =
        activePage == Page.LIBRARY && activeModal == ThorDeckModal.NONE && libraryDialog?.invoke() != true
    internal val librarySlot = ThorDeckSlot({ libraryActionsAvailable }, ThorLibraryDeckState::sameData)

    // A Settings decision can outlive its window focus, for example while the system folder picker is up.
    // Keep the opening request and each displayed dialog independent so neither can release another's guard.
    private val settingsDialogs = mutableStateMapOf<Any, () -> Boolean>()
    val settingsActionsAvailable: Boolean get() =
        activePage == Page.SETTINGS && activeModal == ThorDeckModal.NONE && settingsDialogs.values.none { it() }

    fun registerSettingsDialog(blocked: () -> Boolean): () -> Unit {
        val owner = Any()
        settingsDialogs[owner] = blocked
        return { settingsDialogs.remove(owner) }
    }

    fun actOnHighlight(shown: ThorDeckHighlight, action: (ThorDeckHighlight) -> Unit) {
        if (!shown.selecting) librarySlot.act { data -> data.highlight?.takeIf(shown::sameData)?.let(action) }
    }

    /** The upper page can publish a different chip before the lower display redraws. A null ID is a real row. */
    fun selectDisplayedPlatform(index: Int, id: String?) {
        librarySlot.act { page ->
            val current = page.platforms.getOrNull(index) ?: return@act
            if (current.id == id) page.onSelectPlatform(id)
        }
    }

    internal val randomSlot = slot(ThorRandomDeckState::sameData, ThorDeckModal.RANDOM)
    internal val collectionsSlot = slot(ThorCollectionsDeckState::sameData, ThorDeckModal.COLLECTIONS)
    internal val discoverSlot = slot(ThorDiscoverDeckState::sameData, ThorDeckModal.DISCOVER)
    internal val appsSlot = ThorDeckSlot(
        { activePage == Page.APPS && activeModal == ThorDeckModal.NONE },
        ThorAppsDeckState::sameData,
    )
    internal val bbsSlot = ThorDeckSlot(
        { activePage == Page.BBS && activeModal == ThorDeckModal.NONE },
        ThorBbsDeckState::sameData,
    )
    internal val manualSlot = ThorDeckSlot(
        { activePage == Page.MANUAL && activeModal == ThorDeckModal.NONE },
        ThorManualDeckState::sameData,
    )
    internal val settingsSlot = ThorDeckSlot({ settingsActionsAvailable }, ThorSettingsDeckState::sameData)
    internal val broadcastSlot = slot(ThorBroadcastDeckState::sameData, ThorDeckModal.BROADCAST)
    internal val hopSlot = slot(ThorHopDeckState::sameData, ThorDeckModal.HOP)

    var cinemaMedia: ThorCinemaMedia?
        get() = cinemaSlot.value
        set(v) { cinemaSlot.value = v }
    var library: ThorLibraryDeckState?
        get() = librarySlot.value
        set(v) { librarySlot.value = v }
    var random: ThorRandomDeckState?
        get() = randomSlot.value
        set(v) { randomSlot.value = v }
    var collections: ThorCollectionsDeckState?
        get() = collectionsSlot.value
        set(v) { collectionsSlot.value = v }
    var discover: ThorDiscoverDeckState?
        get() = discoverSlot.value
        set(v) { discoverSlot.value = v }
    var apps: ThorAppsDeckState?
        get() = appsSlot.value
        set(v) { appsSlot.value = v }
    var bbs: ThorBbsDeckState?
        get() = bbsSlot.value
        set(v) { bbsSlot.value = v }
    var manual: ThorManualDeckState?
        get() = manualSlot.value
        set(v) { manualSlot.value = v }
    var settings: ThorSettingsDeckState?
        get() = settingsSlot.value
        set(v) { settingsSlot.value = v }
    var broadcast: ThorBroadcastDeckState?
        get() = broadcastSlot.value
        set(v) { broadcastSlot.value = v }
    var hop: ThorHopDeckState?
        get() = hopSlot.value
        set(v) { hopSlot.value = v }
}

internal val LocalThorDeckBus = compositionLocalOf<ThorDeckBus?> { null }

/** The resting Settings deck checks the same live condition when drawing and when dispatching a queued tap. */
@Composable
internal fun BindSettingsDeckDialog(blocked: () -> Boolean = { true }) {
    val bus = LocalThorDeckBus.current ?: return
    val current by rememberUpdatedState(blocked)
    DisposableEffect(bus) {
        val release = bus.registerSettingsDialog { current() }
        onDispose { release() }
    }
}

