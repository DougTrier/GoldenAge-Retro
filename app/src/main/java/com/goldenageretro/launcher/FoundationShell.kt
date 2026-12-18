/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.content.Context
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.goldenageretro.launcher.appearance.LocalThemeContextHost
import com.goldenageretro.launcher.appearance.Scanlines
import com.goldenageretro.launcher.appearance.ScreenScope
import com.goldenageretro.launcher.appearance.ThemeContext
import com.goldenageretro.launcher.appearance.ThemeContextHost
import com.goldenageretro.launcher.appearance.ThemeViewSurface
import com.goldenageretro.launcher.appearance.appearanceBackdrop
import com.goldenageretro.launcher.appearance.rememberThemeContextRoot
import com.goldenageretro.launcher.appearance.themeContextForRoot
import com.goldenageretro.launcher.apps.AndroidGamesPanel
import com.goldenageretro.launcher.apps.AppsPage
import com.goldenageretro.launcher.apps.NativePortsPanel
import com.goldenageretro.launcher.capture.Capture
import com.goldenageretro.launcher.capture.CaptureShortcut
import com.goldenageretro.launcher.catalog.DiscoverPanel
import com.goldenageretro.launcher.hop.HopHost
import com.goldenageretro.launcher.hop.HopPlayer
import com.goldenageretro.launcher.hop.LocalHopPlayer
import com.goldenageretro.launcher.launch.GameLauncher
import com.goldenageretro.launcher.shortcuts.GameShortcutsPanel
import com.goldenageretro.launcher.typewriter.PrimaryTypewriterOverlay
import com.goldenageretro.launcher.typewriter.TypewriterController
import com.goldenageretro.launcher.typewriter.TypewriterTextInputInterceptor
import com.goldenageretro.launcher.typewriter.rememberTypewriterConfig
import com.goldenageretro.launcher.typewriter.rememberTypewriterController
import com.goldenageretro.launcher.typewriter.shouldUseSecondaryTypewriter
import com.goldenageretro.launcher.update.DeviceSetupStore
import com.goldenageretro.launcher.update.UpdateController
import com.goldenageretro.launcher.update.UpdateFeed
import com.goldenageretro.launcher.update.UpdateNoticeHeader
import com.goldenageretro.launcher.update.UpdateNoticeObserver
import com.goldenageretro.launcher.update.UpdateNoticeState
import com.goldenageretro.launcher.update.UpdateNotices
import com.goldenageretro.launcher.update.rememberUpdateNoticeForeground
import com.goldenageretro.persistence.LaunchRecord
import com.goldenageretro.persistence.LibraryFolderSelection
import com.goldenageretro.persistence.LibraryScanController
import com.goldenageretro.persistence.NeedsReviewService
import com.goldenageretro.persistence.SearchGame
import com.goldenageretro.persistence.SearchLibraryRead
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.ImageRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme
import com.goldenageretro.theme.ThemeElement
import com.goldenageretro.theme.ThemeLabel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class Page { BBS, LIBRARY, APPS, SETTINGS, MANUAL }

/**
 * Whether the header (wordmark and tabs) is shown (INV-556): always, except on the BBS while the on-screen keyboard is
 * open, where the BBS's input and its choices need the height. Every tab is back the moment the keyboard closes.
 */
internal fun headerKept(onBbs: Boolean, keyboardOpen: Boolean): Boolean = !(onBbs && keyboardOpen)

/**
 * Wiring-test hooks for the shell's voice return only (baseline 116): in place of the launch journal's once-only
 * return, the library read and the launch call. Production passes none and uses the real ones.
 */
internal class VoiceShellHooks(
    val returns: suspend () -> LaunchRecord?,
    val library: suspend () -> SearchLibraryRead,
    val onChosen: (SearchGame, String?) -> Unit,
    /** Fixture words searched once when Voice search opens, held in memory only (baseline 118 shell test). */
    val restoreQuery: String? = null,
    /** The Library's and Voice search's holds, for a local navigation shell test (baseline 537); none by default. */
    val talk: TalkHooks? = null,
)

/**
 * The shell's side of coming back from a game (same task, home screen, or a cold start after the app was killed).
 * Each time the app resumes, the last dispatched launch is marked returned once (INV-21).
 */
@Composable
private fun rememberVoiceReturn(
    hooks: VoiceShellHooks?,
    occupation: CompanionOccupation,
    showingVoice: () -> Boolean,
    openVoice: () -> Unit,
): VoiceReturn? {
    var voiceReturn by rememberSaveable(stateSaver = VoiceReturnSaver) { mutableStateOf<VoiceReturn?>(null) }
    val context = LocalContext.current
    val journal = remember { GameLauncher.open(context) }
    DisposableEffect(journal) { onDispose { journal.close() } }
    val returnedOnce: suspend () -> LaunchRecord? = hooks?.returns ?: { journal.returned() }
    val owner by rememberUpdatedState(occupation)
    val showing by rememberUpdatedState(showingVoice)
    val open by rememberUpdatedState(openVoice)
    val lifecycle = (context as? ComponentActivity)?.lifecycle
    val scope = rememberCoroutineScope()
    DisposableEffect(lifecycle, scope) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) scope.launch {
                val returned = returnedOnce()
                // INV-770: A return restores the Library without a prompt. It says nothing about emulator exit.
                if (returned != null) owner.onGameReturned?.invoke()
                returned?.takeIf { it.returnSurface == RETURN_VOICE }?.let { back ->
                    voiceReturn = VoiceReturn(back.launchId, back.gameId, back.platformId)
                    if (!showing()) open()
                }
            }
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    val shown = showingVoice()
    LaunchedEffect(shown) { if (!showing()) voiceReturn = null }
    return voiceReturn
}

/**
 * The launcher shell (concept R001, IMPLEMENTATION-BASELINE-50): a header row with the title on the left and the other
 * pages on the right, and the page below it. Settings and the Manual are always one action away (INV-23).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FoundationShell(
    theme: Theme,
    folders: LibraryFolderSelection? = null,
    scans: LibraryScanController? = null,
    review: NeedsReviewService? = null,
    onLibraryExit: () -> Unit = {},
    libraryPaused: Boolean = false,
    openBbs: Int = 0,
    homeReturn: Int = 0,
    voiceHooks: VoiceShellHooks? = null,
    reviewRead880: (suspend () -> NeedsReviewService.Load)? = null,
    openHomeSettings: () -> Boolean,
) {
    val router = rememberShellRouterState()
    val settingsDeps = remember(openHomeSettings, review, folders, scans, libraryPaused, reviewRead880) {
        ShellSettingsDeps(openHomeSettings, review, folders, scans, libraryPaused, reviewRead880)
    }
    val appContext = LocalContext.current.applicationContext
    val shellActivity = LocalActivity.current as? MainActivity
    val captureShortcutStore = remember(appContext) { CaptureShortcut(appContext) }
    val captureShortcut by captureShortcutStore.flow.collectAsState()
    LaunchedEffect(captureShortcutStore) {
        withContext(Dispatchers.IO) { captureShortcutStore.sync() }
    }
    val librarySession = rememberSaveableStateHolder()
    val page = router.page
    val setupStore = remember(appContext) { DeviceSetupStore(appContext) }
    var previousSection by remember { mutableStateOf(router.section) }
    LaunchedEffect(Unit) {
        val pending = withContext(Dispatchers.IO) { setupStore.pendingResumeCheckpoint() }
        if (pending != null) {
            router.openSettingsSection("device-setup")
        }
    }
    LaunchedEffect(page, router.section) {
        val inSetupFlow = page == Page.SETTINGS && (
            router.section == "device-setup" ||
                (router.returnToDeviceSetup && router.section in ShellRouterState.DEVICE_SETUP_SUBSECTIONS)
            )
        if (previousSection == "device-setup" && !inSetupFlow) {
            withContext(Dispatchers.IO) { setupStore.clearResumeCheckpoint() }
        }
        previousSection = if (inSetupFlow) "device-setup" else if (page == Page.SETTINGS) router.section else ""
    }
    LaunchedEffect(openBbs) { if (openBbs > 0) router.openBbsTab() }
    LaunchedEffect(homeReturn) { if (homeReturn > 0) router.openLibraryRoot() }
    var previousPage by remember { mutableStateOf(page) }
    BackHandler(enabled = page != Page.LIBRARY) { router.pageName = Page.LIBRARY.name }
    BackHandler(enabled = page == Page.SETTINGS && router.section.isNotEmpty()) { router.handleSettingsSectionBack() }
    LaunchedEffect(page) {
        if (previousPage == Page.LIBRARY && page != Page.LIBRARY) onLibraryExit()
        previousPage = page
    }
    val resources = LocalResources.current
    val configuration = LocalConfiguration.current
    val availability = LocalNavigationAvailability(libraryAvailable = !libraryPaused, reviewAvailable = review != null)
    val projection = remember(resources, configuration, availability) {
        (LocalProjection.build(resources, availability) as? LocalProjectionBuild.Ready)?.projection
    }
    val liveProjection by rememberUpdatedState(projection)
    val liveLibraryAvailable by rememberUpdatedState(!libraryPaused)
    val navigationView = LocalView.current
    val typewriter = rememberTypewriterController(
        onRequestVoice = { if (!libraryPaused) router.openSettingsSection("voice") },
    )
    LaunchedEffect(page, router.section) { router.reconcileLanding() }
    val navigation = remember(projection, router.navigationTurn, router.pageName, router.section) {
        val issuedTurn = router.navigationTurn
        val issuedPage = router.pageName
        val issuedSection = router.section
        ShellNavigation(
            projection,
            current = { liveProjection },
            open = { place, from, query, heard, scope ->
                router.openLocalPlace(place, from, liveProjection, query, heard, scope).also { opened ->
                    if (opened) {
                        if (typewriter.active) typewriter.dismiss(restoreHostFocus = false)
                        putKeyboardAway(navigationView)
                    }
                }
            },
            openSettings = { router.openSettingsSection("") },
            openManual = { router.pageName = Page.MANUAL.name },
            openPlatform = { view, query, heard, scope, supplied ->
                router.openPlatform(
                    view, query, heard, scope, supplied,
                    liveLibraryAvailable, issuedTurn, issuedPage, issuedSection,
                )
            },
        )
    }
    BackHandler(enabled = router.isOnLocalReturnLanding()) { router.handleLocalBack() }
    val gap = theme.metric(MetricRole.GAP).dp
    val padding = theme.metric(MetricRole.PADDING).dp
    val companion = rememberCompanionSurface()
    val voiceReturn = rememberVoiceReturn(
        voiceHooks, companion.occupation,
        showingVoice = { router.pageName == Page.SETTINGS.name && router.section == "voice" },
        openVoice = { router.openVoiceReturn() },
    )
    val primary = remember { FocusRequester() }
    var steered by remember(page, router.section) { mutableStateOf(false) }
    val input = LocalInputModeManager.current
    val steer = rememberCoroutineScope()
    val thorDeckBus = remember(router) { ThorDeckBus(router::deckModal) }
    DisposableEffect(shellActivity, thorDeckBus) {
        val handler: () -> Unit = {
            if (router.overlayFlags().none { it } && thorDeckBus.cinemaMedia == null) {
                router.quickOpen = true
            }
        }
        shellActivity?.unhandledMenu = handler
        onDispose { if (shellActivity?.unhandledMenu === handler) shellActivity.unhandledMenu = null }
    }
    SideEffect {
        thorDeckBus.activePage = page
        thorDeckBus.settings = ThorSettingsDeckState(
            selectedCategory = router.liveSettingsCategory,
            activeSection = router.section,
            onSelectCategory = { cat ->
                val nextSection = router.selectSettingsCategoryFromDeck(cat)
                thorDeckBus.settings = thorDeckBus.settings?.copy(
                    selectedCategory = cat,
                    activeSection = nextSection,
                )
            },
            onBackToSettings = { router.handleSettingsSectionBack() },
            onOpenUpdates = if (UpdateFeed.available) {
                { router.openSettingsSection("updates") }
            } else null,
            onOpenEmulators = { router.openSettingsSection("emulators") },
        )
    }
    // Apps and Android settings open on this companion screen, games on the Library's own (INV-613).
    SideEffect { if (companion.resolved) CompanionLaunches.publish(companion.display?.displayId) }
    // Games and emulators opened from the Apps page start on this, the Library's own screen (INV-620).
    val shellView = LocalView.current
    SideEffect { CompanionLaunches.publishLibrary(shellView.display?.displayId) }
    val reducedMotion = rememberReducedMotion(appContext)
    val typewriterConfig = rememberTypewriterConfig()
    val companionWallOn = CompanionWall.rememberOn()
    val secondaryTypewriterUsable = isCompanionDeckInteractiveReady(
        hasDisplay = companion.display != null,
        reservedForGames = companion.reservedForGames,
        coverWallOn = companionWallOn,
        detailsCount = companion.occupation.details,
        restingShown = companion.occupation.restingShown,
        restingRefused = companion.occupation.restingRefused,
    ) && router.section != "arrange"
    SideEffect {
        typewriter.hostedOnSecondary = shouldUseSecondaryTypewriter(
            placement = typewriterConfig.placement,
            secondaryAvailable = secondaryTypewriterUsable,
        )
        thorDeckBus.typewriterController = typewriter
    }
    CompositionLocalProvider(
        LocalThorDeckBus provides thorDeckBus,
        LocalReducedMotion provides reducedMotion,
    ) {
        if (router.section != "arrange") CompanionRestingScreen(theme, companion)
    }
    val globalVoice = rememberGlobalSettingsVoice(router.pageName + ":" + router.section)
    val themeContext = themeContextForRoot(page, router.section, libraryPaused, router.overlayFlags())
    val themeNavigation = rememberThemeContextRoot(themeContext) { target ->
        router.selectTab(target.page, target.section)
    }
    val openTimeMachineForGame = rememberOpenTimeMachineForGame(appContext, router, steer)
    CompositionLocalProvider(
        LocalHopPlayer provides remember(router) { HopPlayer(router) },
        LocalPrimary provides primary,
        LocalShellNavigation provides navigation,
        LocalCompanionSurface provides companion,
        LocalGlobalVoiceCommand provides globalVoice.command,
        LocalThemeContextHost provides themeNavigation,
        LocalThorDeckBus provides thorDeckBus,
        LocalReducedMotion provides reducedMotion,
        com.goldenageretro.launcher.catalog.timemachine.LocalOpenTimeMachineForGame provides openTimeMachineForGame,
        com.goldenageretro.launcher.hop.LocalOpenHopForTrack provides { track -> router.openHop(track) },
        com.goldenageretro.launcher.hop.LocalOpenHopWithDeck provides { track, mode -> router.openHop(track, mode) },
    ) {
        TypewriterTextInputInterceptor(typewriter) {
            FoundationShellSurface(
                theme = theme, page = page, router = router, settingsDeps = settingsDeps,
                librarySession = librarySession, appContext = appContext, shellActivity = shellActivity,
                captureShortcut = captureShortcut, gap = gap, padding = padding, primary = primary,
                steered = steered, onSteered = { steered = true }, input = input, steer = steer,
                thorDeckBus = thorDeckBus, typewriter = typewriter, globalVoice = globalVoice,
                themeContext = themeContext, themeNavigation = themeNavigation, libraryPaused = libraryPaused,
                voiceReturn = voiceReturn, voiceHooks = voiceHooks, openHomeSettings = openHomeSettings,
            )
        }
    }
}

@Composable
private fun rememberOpenTimeMachineForGame(
    appContext: Context,
    router: ShellRouterState,
    scope: CoroutineScope,
): (com.goldenageretro.persistence.LibraryGamePreview, String?) -> Unit {
    val pendingJob = remember { java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.Job?>(null) }
    DisposableEffect(router.pageName, router.discoverOpen) {
        if (router.discoverOpen) pendingJob.getAndSet(null)?.cancel()
        onDispose { pendingJob.getAndSet(null)?.cancel() }
    }
    return remember(appContext, router, scope) {
        { game, mediaYearRaw ->
            pendingJob.getAndSet(null)?.cancel()
            val startTurn = router.navigationTurn
            val job = scope.launch {
                val req = com.goldenageretro.launcher.catalog.timemachine.resolveGameHistoricalTargetAsync(
                    context = appContext,
                    game = game,
                    mediaYearRaw = mediaYearRaw,
                )
                // Never hijack a later manual Discover session, overlay, or another navigation turn (ASTRA-T09).
                val clearShell = router.page == Page.LIBRARY &&
                    router.overlayFlags().none { it } &&
                    router.navigationTurn == startTurn
                if (clearShell) {
                    router.discoverLaunch = req
                    router.discoverOpen = true
                }
            }
            pendingJob.set(job)
        }
    }
}

// A focusable shell can strand a D-pad start on the whole viewport before the first game loads.
// Leave the group itself out of traversal, including while the cinema is closed.
internal fun Modifier.shellFocusGroup(cinemaOpen: Boolean): Modifier =
    focusProperties { onEnter = { if (cinemaOpen) cancelFocusChange() } }.focusGroup()

@Composable
private fun FoundationShellSurface(
    theme: Theme,
    page: Page,
    router: ShellRouterState,
    settingsDeps: ShellSettingsDeps,
    librarySession: SaveableStateHolder,
    appContext: Context,
    shellActivity: MainActivity?,
    captureShortcut: Int?,
    gap: Dp,
    padding: Dp,
    primary: FocusRequester,
    steered: Boolean,
    onSteered: () -> Unit,
    input: InputModeManager,
    steer: CoroutineScope,
    thorDeckBus: ThorDeckBus,
    typewriter: TypewriterController,
    globalVoice: GlobalSettingsVoice,
    themeContext: ThemeContext?,
    themeNavigation: ThemeContextHost,
    libraryPaused: Boolean,
    voiceReturn: VoiceReturn?,
    voiceHooks: VoiceShellHooks?,
    openHomeSettings: () -> Boolean,
) {
    val pageOwnsCapture = when (page) {
        Page.LIBRARY, Page.APPS -> true
        Page.SETTINGS -> router.section == "voice"
        else -> false
    }
    val globalHold = if (!pageOwnsCapture) {
        key(router.pageName, router.section) {
            rememberTalkHold(enabled = globalVoice.allowed) { heard ->
                if (heard.isNotBlank() && !libraryPaused) router.openGlobalVoiceSearch(heard)
            }
        }
    } else null
    DisposableEffect(shellActivity) {
        val dismiss: () -> Unit = { router.dismissOverlays() }
        shellActivity?.onGlobalVoiceStart = dismiss
        onDispose { if (shellActivity?.onGlobalVoiceStart === dismiss) shellActivity.onGlobalVoiceStart = null }
    }
    ThemeViewSurface(
        theme, ScreenScope.MAIN, "library", stringResource(R.string.library),
        Modifier.fillMaxSize().background(theme.ink(ColorRole.BACKGROUND)),
        enabled = themeNavigation.recordsLibrary(themeContext), privacy = themeNavigation.libraryPrivacy,
    ) { _ ->
        val (updateForeground, updateResumed) = rememberUpdateNoticeForeground()
        UpdateNoticeObserver(updateForeground)
        val updateNotice by UpdateNotices.state.collectAsState()
        if (!appearanceBackdrop(theme, ScreenScope.MAIN) && theme.image(ImageRole.BACKDROP) == "arcade") {
            val window = LocalWindowInfo.current.containerSize
            // A narrow center crop shows the blank aisle. Keep the lit shelves on the right in any locale.
            val narrow = window.width < window.height * 0.8f
            Image(
                painterResource(R.drawable.backdrop_arcade), contentDescription = null,
                alignment = if (narrow) BiasAbsoluteAlignment(0.7f, 0f) else Alignment.Center,
                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
            )
            theme.overlay().let { (shade, strength) ->
                Box(Modifier.fillMaxSize().background(Color(shade).copy(alpha = strength)))
            }
        }
        ShellModalsHost(theme, router, appContext)
        val cinemaOpen = thorDeckBus.cinemaMedia != null
        val focusManager = LocalFocusManager.current
        val shellHostView = LocalView.current
        SideEffect { typewriter.registerDismissFallback { focusManager.clearFocus() } }
        LaunchedEffect(cinemaOpen) { if (cinemaOpen) focusManager.clearFocus(force = true) }
        // The safe drawing insets already reserve system bars. Protect reading space on short phones.
        val compactManual = page == Page.MANUAL && with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.height.toDp() < 430.dp
        }
        val pageInset = shellPageInset(page, padding)
        Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
        ShellViewports(
            Modifier.fillMaxSize()
                .then(if (cinemaOpen) Modifier.clearAndSetSemantics { hideFromAccessibility() } else Modifier)
                .onPreviewKeyEvent {
                    if (typewriter.active) {
                        val native = it.nativeKeyEvent
                        if (typewriter.handleControllerKey(native, typewriter.currentRows, shellHostView)) {
                            return@onPreviewKeyEvent true
                        }
                    }
                    val code = it.nativeKeyEvent.keyCode
                    if (code == captureShortcut) {
                        if (it.nativeKeyEvent.action == KeyEvent.ACTION_UP) {
                            if (Capture.busy) Capture.stop(appContext) else router.openSettingsSection("recordings")
                        }
                        return@onPreviewKeyEvent true
                    }
                    if (code != KeyEvent.KEYCODE_BUTTON_START && code != KeyEvent.KEYCODE_MENU) {
                        return@onPreviewKeyEvent false
                    }
                    if (it.nativeKeyEvent.action == KeyEvent.ACTION_UP &&
                        router.overlayFlags().none { open -> open } &&
                        thorDeckBus.cinemaMedia == null
                    ) {
                        router.quickOpen = true
                    }
                    true
                }
                .globalVoiceKeys(globalHold)
                .onFocusChanged {
                    if (it.hasFocus && !steered && input.inputMode == InputMode.Keyboard) {
                        onSteered()
                        steer.launch {
                            repeat(10) {
                                withFrameNanos { }
                                if (runCatching { primary.requestFocus() }.getOrDefault(false)) return@launch
                            }
                        }
                    }
                }
                .shellFocusGroup(cinemaOpen)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(
                    start = pageInset, end = pageInset,
                    bottom = if (page == Page.MANUAL) 0.dp else 2.dp,
                    top = 0.dp,
                ),
            gap = shellPageGap(page, gap, compactManual),
            least = theme.metric(MetricRole.ACTION).dp,
            key = page,
            wholePageWhenTight = mainWholePageWhenTight(page, router.section),
            topPadding = if (page == Page.MANUAL && !compactManual) padding / 2 else 0.dp,
            bottomPadding = if (page == Page.MANUAL && !compactManual) padding else 0.dp,
            header = {
                val keyboardOpen = rememberKeyboardShown()
                if (headerKept(page == Page.BBS, keyboardOpen)) {
                    ShellHeaderBar(
                        theme, page, router, gap,
                        if (page == Page.BBS) padding - pageInset else 0.dp,
                        updateForeground, updateResumed, updateNotice, appContext,
                    )
                }
                GlobalVoiceFeedback(theme, globalHold, globalVoice.message)
            },
            page = {
                Box(Modifier.fillMaxSize()) {
                    when (page) {
                        Page.BBS -> OpenPrivateBoard(theme)
                        Page.LIBRARY -> if (libraryPaused) PausedLibrary(theme) else {
                            librarySession.SaveableStateProvider(Page.LIBRARY.name) {
                                CompositionLocalProvider(
                                    LocalQuickScan provides rememberQuickScan(theme,
                                        settingsDeps.folders?.takeIf { settingsDeps.scans != null }),
                                    LocalOpenDeviceSetup provides { router.openSettingsSection("device-setup") },
                                    LocalOpenNativePorts provides { router.nativePortsOpen = true },
                                ) {
                                    LibraryBrowser(
                                        theme,
                                        onRandomGame = { router.randomOpen = true },
                                        onAndroidGames = { router.androidOpen = true },
                                        onCollections = { router.collectionsOpen = true },
                                        onDiscover = { router.discoverOpen = true },
                                        onShortcuts = { router.shortcutsOpen = true },
                                        restore = router.handedBack?.takeIf { it.page == Page.LIBRARY.name },
                                        landing = router.platformRequest,
                                        onLandingTaken = router::consumePlatformRequest,
                                        talkHooks = voiceHooks?.talk,
                                        onRestoreTaken = router::consumeHandedBack,
                                        onOpenEmulators = { router.openSettingsSection("emulators") },
                                        onOpenSettings = { router.openSettingsSection("") },
                                    ) { router.openSettingsSection("folders") }
                                }
                            }
                        }
                        Page.APPS -> AppsPage(theme)
                        Page.SETTINGS -> ShellSettingsHost(theme, router, settingsDeps, voiceReturn, voiceHooks)
                        Page.MANUAL -> {
                            val reading = rememberManualReading()
                            ManualWorkspace(
                                theme, openHomeSettings, reading, router.manualRequest,
                                onRequestTaken = router::consumeManualRequest,
                                resources = router.manualResources,
                                onResources = { router.manualResources = it },
                                onClose = { router.selectTab(Page.LIBRARY) },
                            ) { router.openSettingsSection(it) }
                        }
                    }
                    ShowIncomingBoard(theme)
                }
            },
        )
        }
        PrimaryTypewriterOverlay(controller = typewriter, modifier = Modifier.fillMaxWidth())
        }
        Scanlines(theme)
        BackHandler(enabled = typewriter.active) { typewriter.dismiss() }
        BackHandler(enabled = cinemaOpen) { thorDeckBus.cinemaSlot.act { it.onClose() } }
        ThorUpperCinemaOverlay(theme, thorDeckBus)
    }
}

@Composable
private fun ShellModalsHost(
    theme: Theme,
    router: ShellRouterState,
    appContext: android.content.Context,
) {
    if (router.quickOpen) QuickActionsPanel(theme, onAction = { action ->
        router.quickOpen = false
        when (action) {
            QuickAction.RandomGame -> router.randomOpen = true
            QuickAction.TheHop -> router.openHop(null)
            QuickAction.Library -> router.openLibraryRoot()
            QuickAction.VoiceSearch -> router.openSettingsSection("voice")
            QuickAction.Apps -> router.selectTab(Page.APPS)
            QuickAction.Manual -> router.selectTab(Page.MANUAL)
            QuickAction.Settings -> router.openSettingsSection("")
            QuickAction.Recording -> if (Capture.busy) {
                Capture.stop(appContext)
            } else {
                router.openSettingsSection("recordings")
            }
        }
    }, onClose = { router.quickOpen = false })
    if (router.randomOpen) RandomGamePanel(theme, onHelp = router::openManualTopic) { router.randomOpen = false }
    if (router.androidOpen) AndroidGamesPanel(theme) { router.androidOpen = false }
    if (router.nativePortsOpen) NativePortsPanel(theme) { router.nativePortsOpen = false }
    if (router.collectionsOpen) CollectionsPanel(theme) { router.collectionsOpen = false }
    if (router.discoverOpen) {
        val visit = router.hopVisit
        val backToHop: (() -> Unit)? = remember(router, visit) {
            visit?.let { id -> { router.finishDiscover(id, returnToHop = true) } }
        }
        CompositionLocalProvider(
            com.goldenageretro.launcher.catalog.timemachine.LocalReturnToHop provides backToHop,
        ) {
            DiscoverPanel(
                theme = theme,
                initialLaunch = router.discoverLaunch,
                onClearInitialLaunch = { router.discoverLaunch = null },
            ) { router.finishDiscover(visit) }
        }
    }
    if (router.shortcutsOpen) GameShortcutsPanel(theme) { router.shortcutsOpen = false }
    LocalHopPlayer.current?.let { HopHost(theme, router, it) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShellHeaderBar(
    theme: Theme,
    page: Page,
    router: ShellRouterState,
    gap: androidx.compose.ui.unit.Dp,
    horizontalPadding: androidx.compose.ui.unit.Dp,
    updateForeground: Boolean,
    updateResumed: Boolean,
    updateNotice: UpdateNoticeState,
    appContext: android.content.Context,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = horizontalPadding)) {
        val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        // Large type can force the wordmark onto its own row above the tabs on short handhelds.
        val headerScale = with(LocalDensity.current) {
            maxOf(theme.metric(MetricRole.BODY).sp.toDp() / 18.dp, theme.metric(MetricRole.BRAND).sp.toDp() / 32.dp)
        }
        val narrow = maxWidth < NARROW || (windowHeight < NARROW && maxWidth < NARROW * headerScale)
        val short = !narrow && windowHeight < SHORT_WINDOW
        val brandUnit = rememberHeaderUnit(BRAND_UNIT)
        val polishedTabs = useButtonArtwork(theme) && !theme.hasElementOverride(ThemeElement.TAB)
        val brandScale = when {
            narrow -> NARROW_BRAND
            polishedTabs && maxWidth < 680.dp -> 0.46f
            polishedTabs && maxWidth < 800.dp -> 0.54f
            polishedTabs && maxWidth < 960.dp -> 0.60f
            polishedTabs -> 0.70f
            short -> SHORT_BRAND
            else -> 1f
        }
        val tabLayout = if (!narrow && polishedTabs) {
            val brandEst = (365f * brandScale).dp
            val tabGap = 6.dp
            val availForTabs = (maxWidth - brandEst - 56.dp - tabGap * 6).coerceAtLeast(320.dp)
            val pillW = (availForTabs / 5f).coerceIn(66.dp, 128.dp)
            val pillH = (pillW / 2.85f).coerceIn(28.dp, 38.dp)
            HeaderTabLayout(pillW, pillH)
        } else null
        CompositionLocalProvider(LocalHeaderTabLayout provides tabLayout) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(if (narrow) 4.dp else if (polishedTabs) 6.dp else gap),
                verticalArrangement = Arrangement.spacedBy(if (narrow) 4.dp else gap),
            ) {
                Box(Modifier.align(Alignment.CenterVertically).onSizeChanged { brandUnit(it.height) }) {
                    BrandTitle(stringResource(R.string.brand_wordmark), theme, scale = brandScale)
                }
                Spacer(Modifier.weight(1f))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(if (narrow) 4.dp else if (polishedTabs) 6.dp else gap),
                    verticalArrangement = Arrangement.spacedBy(if (narrow) 4.dp else gap),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    // The record dot, left of the BBS (INV-559): recording is one press away.
                    RecordDot(theme) { router.openSettingsSection("recordings") }
                    HeaderTab(stringResource(R.string.bbs_tab), theme, Page.BBS, page, narrow, ThemeLabel.TAB_BBS) {
                        router.openBbsTab()
                    }
                    HeaderTab(stringResource(R.string.library), theme, Page.LIBRARY, page, narrow, ThemeLabel.TAB_LIBRARY) {
                        router.selectTab(Page.LIBRARY)
                    }
                    HeaderTab(stringResource(R.string.apps), theme, Page.APPS, page, narrow, ThemeLabel.TAB_APPS) {
                        router.selectTab(Page.APPS)
                    }
                    HeaderTab(stringResource(R.string.manual), theme, Page.MANUAL, page, narrow, ThemeLabel.TAB_MANUAL) {
                        router.selectTab(Page.MANUAL)
                    }
                    UpdateNoticeHeader(
                        theme, updateForeground, updateResumed, updateNotice,
                        onUpdate = { release ->
                            router.selectTab(Page.SETTINGS, "updates")
                            UpdateController.fromNotice(appContext, release)
                        },
                        onDismiss = { release, never ->
                            UpdateNotices.dismiss(appContext, release.version.code, never)
                        },
                    ) {
                        HeaderTab(
                            stringResource(R.string.settings), theme, Page.SETTINGS, page, narrow, ThemeLabel.TAB_SETTINGS,
                        ) { router.selectTab(Page.SETTINGS) }
                    }
                }
            }
        }
    }
}

private const val BRAND_UNIT = "brand"
private const val NARROW_BRAND = 0.4f
internal const val NARROW_TAB = 13f / 18f
private const val SHORT_BRAND = 0.55f
private val SHORT_WINDOW = 420.dp

private fun shellPageInset(page: Page, padding: Dp): Dp = when (page) {
    Page.BBS -> padding / 3
    Page.LIBRARY -> (padding / 4).coerceAtMost(6.dp)
    else -> (padding / 2).coerceAtMost(10.dp)
}

private fun shellPageGap(page: Page, gap: Dp, compactManual: Boolean): Dp = when (page) {
    Page.LIBRARY -> gap / 2
    Page.BBS -> gap / 3
    Page.MANUAL -> if (compactManual) minOf(4.dp, gap) else gap
    else -> gap
}
