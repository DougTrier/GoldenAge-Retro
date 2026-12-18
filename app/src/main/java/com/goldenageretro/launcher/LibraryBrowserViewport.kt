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
import android.view.KeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import com.goldenageretro.launcher.apps.liveStarted
import com.goldenageretro.persistence.LibraryShelf
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

private enum class PendingRailFocus { TO_COLLAPSED, TO_EXPANDED }

private class LibraryRailFocusController(
    val collapsedHandleFocus: FocusRequester,
    val railExpandFocus: FocusRequester,
    val railAwarePanelActions: LibraryPlatformPanelActions,
    val onRailFocusChanged: (Boolean) -> Unit,
    val onCollapsedHandleFocusChanged: (Boolean) -> Unit,
    val onExpandWithFocusTransfer: () -> Unit,
)

@Composable
private fun rememberLibraryRailFocusController(
    narrow: Boolean,
    railCollapsed: Boolean,
    platformPanelActions: LibraryPlatformPanelActions,
    onExpandRail: (() -> Unit)?,
): LibraryRailFocusController {
    val collapsedHandleFocus = remember { FocusRequester() }
    val railExpandFocus = remember { FocusRequester() }
    var railHadFocus by remember { mutableStateOf(false) }
    var collapsedHandleFocused by remember { mutableStateOf(false) }
    var pendingRailFocus by remember { mutableStateOf<PendingRailFocus?>(null) }
    LaunchedEffect(railCollapsed, narrow, pendingRailFocus) {
        if (narrow) {
            pendingRailFocus = null
            return@LaunchedEffect
        }
        when (pendingRailFocus) {
            PendingRailFocus.TO_COLLAPSED -> if (railCollapsed) {
                pendingRailFocus = null
                runCatching { collapsedHandleFocus.requestFocus() }
            }
            PendingRailFocus.TO_EXPANDED -> if (!railCollapsed) {
                pendingRailFocus = null
                runCatching { railExpandFocus.requestFocus() }
            }
            null -> Unit
        }
    }
    val railAwarePanelActions = remember(platformPanelActions) {
        platformPanelActions.onCollapseRail?.let { collapse ->
            platformPanelActions.copy(
                onCollapseRail = {
                    if (railHadFocus) pendingRailFocus = PendingRailFocus.TO_COLLAPSED
                    collapse()
                },
            )
        } ?: platformPanelActions
    }
    return LibraryRailFocusController(
        collapsedHandleFocus = collapsedHandleFocus,
        railExpandFocus = railExpandFocus,
        railAwarePanelActions = railAwarePanelActions,
        onRailFocusChanged = { railHadFocus = it },
        onCollapsedHandleFocusChanged = { collapsedHandleFocused = it },
        onExpandWithFocusTransfer = {
            if (collapsedHandleFocused) pendingRailFocus = PendingRailFocus.TO_EXPANDED
            onExpandRail?.invoke()
        },
    )
}

/**
 * Main responsive viewport chrome for [LibraryBrowser]: computes the page floor reserve, renders either
 * full-bleed first-run onboarding or the top/body/footer [ChromeViewports], and handles global Y/L1/R1
 * input plus secondary modal dialogs (intro video, favorite jobs, capture history, narrow platform sheet).
 */
@Composable
internal fun LibraryBrowserViewportShell(
    theme: Theme,
    narrow: Boolean,
    gap: Dp,
    chromeGap: Dp,
    keyboardShown: Boolean,
    activeOffer: Offer?,
    publishedEmptyLibrary: Boolean,
    wordsBlank: Boolean,
    lettersMode: Boolean,
    selecting: Boolean,
    picking: Boolean,
    hasActiveBatchStrip: Boolean,
    offeredHeight: Int,
    platformTall: Int,
    cardFooterHeights: HeaderUnits,
    sidebarPinnedHeights: HeaderUnits,
    sidebarRowHeights: HeaderUnits,
    sidebarCountHeights: HeaderUnits,
    anchor: LibraryGridAnchor,
    anchorSettled: Boolean,
    anchorFocusKey: String?,
    anchorPrimary: FocusRequester,
    pageInput: InputTurn,
    anchorInput: InputTurn,
    hasPlayWith: () -> Boolean,
    onDismissProofPreview: () -> Unit,
    onVoiceDown: () -> Unit,
    onVoiceUp: () -> Unit,
    onStepLetter: (Int) -> Unit,
    onOpenFolders: () -> Unit,
    onOpenEmulators: (() -> Unit)?,
    onOpenSettings: (() -> Unit)?,
    platformPanelData: LibraryPlatformPanelData,
    platformPanelActions: LibraryPlatformPanelActions,
    cardsData: LibraryCardsData,
    cardsActions: LibraryCardsActions,
    topChrome: @Composable () -> Unit,
    footerChrome: @Composable () -> Unit,
    nativePortsSelected: Boolean = false,
    nativePortsContent: (@Composable () -> Unit)? = null,
    railCollapsed: Boolean = false,
    collapsedRailLabel: String = "",
    onExpandRail: (() -> Unit)? = null,
) {
    val reserve = theme.metric(MetricRole.ACTION).dp
    val reportFloor = LocalPageFloor.current
    val density = LocalDensity.current
    val enlargedLabels = usesEnlargedLabels(theme)
    val railFocus = rememberLibraryRailFocusController(narrow, railCollapsed, platformPanelActions, onExpandRail)
    // Leave room for the count badge without splitting "platforms" at the largest caption size.
    val sidebarWidth = if (enlargedLabels) SIDEBAR + 24.dp else SIDEBAR
    val topUnit = if (narrow) maxOf(reserve, with(density) { platformTall.toDp() }) else reserve
    val quick = LocalQuickScan.current
    val quickInProgress = quick != null && (quick.plan.pick != null || quick.plan.retry != null ||
        (quick.plan.token != null && quick.plan.token == ScanSession.folders.collectAsState().value.owner))
    val needsFirstFolder = activeOffer == Offer.ADD_FOLDERS && !publishedEmptyLibrary
    val fullBleedOnboarding = (needsFirstFolder || quickInProgress) &&
        onOpenEmulators != null && wordsBlank && !lettersMode && !selecting && !picking
    val footerNeeded = !fullBleedOnboarding && (narrow || activeOffer != null || selecting ||
        hasActiveBatchStrip || (!narrow && !keyboardShown))
    val footerUnit = if (!footerNeeded) 0.dp else if (activeOffer != null) {
        maxOf(reserve, with(density) { offeredHeight.toDp() })
    } else reserve
    val bodyReserve = with(density) {
        val cardFloor = cardFooterHeights.tallest + (theme.tight() / 1.5f).roundToPx() * 3
        val sidebarRow = maxOf(reserve.roundToPx(), sidebarPinnedHeights.tallest, sidebarRowHeights.tallest)
        val footerHeight = maxOf(sidebarCountHeights.tallest, 52.dp.roundToPx())
        val sidebarFloor = sidebarPinnedHeights.tallest + footerHeight + sidebarRow +
            8.dp.roundToPx() * 2 + 5.dp.roundToPx() * 2
        maxOf(reserve, cardFloor.toDp(), if (narrow || railCollapsed) 0.dp else sidebarFloor.toDp())
    }
    val floor = topUnit + bodyReserve + footerUnit + chromeGap * (if (footerNeeded) 2 else 1)
    SideEffect { reportFloor(floor) }

    val openInstalled: @Composable () -> Unit = {
        InstalledShelfLinks(
            theme, platformPanelData, platformPanelActions,
            onSetup = if (publishedEmptyLibrary && !fullBleedOnboarding) LocalOpenDeviceSetup.current else null,
        )
    }
    CompositionLocalProvider(
        LocalPrimary provides (
            if (!fullBleedOnboarding && (!anchorSettled || anchorFocusKey != null)) anchorPrimary
            else LocalPrimary.current
        ),
    ) {
        ChromeViewports(
            if (fullBleedOnboarding) Modifier.fillMaxSize() else Modifier.fillMaxSize().countsInput(pageInput)
                .onPreviewKeyEvent {
                    if (it.type == KeyEventType.KeyDown) {
                        anchorInput.bump(); onDismissProofPreview()
                    }
                    false
                }
                .pointerInput(anchorInput) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Initial)
                            anchorInput.bump(); onDismissProofPreview()
                        }
                    }
                }
                .onFocusChanged { anchor.pageFocused = it.hasFocus }
                .onPreviewKeyEvent { event ->
                    if (nativePortsSelected) return@onPreviewKeyEvent false
                    if (event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BUTTON_Y) {
                        if (hasPlayWith()) return@onPreviewKeyEvent true
                        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                            onVoiceDown()
                        }
                        if (event.type == KeyEventType.KeyUp) onVoiceUp()
                        return@onPreviewKeyEvent true
                    }
                    val by = when (event.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_BUTTON_L1 -> -1
                        KeyEvent.KEYCODE_BUTTON_R1 -> 1
                        else -> return@onPreviewKeyEvent false
                    }
                    if (event.type == KeyEventType.KeyDown) onStepLetter(by)
                    true
                },
            chromeGap, if (keyboardShown) 0.dp else bodyReserve,
            top = {
                // Mount the field once. Changing the body or the quick-scan strip must not restart the IME.
                Column {
                    topChrome()
                    if (!fullBleedOnboarding && quick != null && platformPanelActions.onDeviceSetup != null &&
                        wordsBlank && !lettersMode && !picking && !selecting && !nativePortsSelected) {
                        QuickScanActions(
                            theme, quick, onOpenFolders, compact = true, wrapDrives = narrow || enlargedLabels,
                        )
                    }
                }
            },
            body = {
                if (fullBleedOnboarding) {
                    LibraryBrowserOnboardingPane(
                        theme = theme,
                        quick = quick,
                        quickInProgress = quickInProgress,
                        onOpenFolders = onOpenFolders,
                        onOpenEmulators = onOpenEmulators,
                        onOpenSettings = onOpenSettings,
                        openInstalled = openInstalled,
                    )
                } else if (narrow) Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
                    if (nativePortsSelected && nativePortsContent != null) nativePortsContent()
                    else LibraryCardsArea(theme, cardsData, cardsActions, openInstalled)
                } else Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    if (railCollapsed && onExpandRail != null) {
                        CollapsedLibraryRailHandle(
                            theme = theme,
                            activeLabel = collapsedRailLabel,
                            focusRequester = railFocus.collapsedHandleFocus,
                            onFocusStateChanged = railFocus.onCollapsedHandleFocusChanged,
                            onExpand = railFocus.onExpandWithFocusTransfer,
                        )
                    } else {
                        LibraryPlatformPanel(
                            theme, platformPanelData, railFocus.railAwarePanelActions,
                            Modifier
                                .width(sidebarWidth)
                                .fillMaxHeight()
                                .onFocusChanged { railFocus.onRailFocusChanged(it.hasFocus) },
                            expandFocusRequester = railFocus.railExpandFocus,
                        )
                    }
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                        if (nativePortsSelected && nativePortsContent != null) nativePortsContent()
                        else LibraryCardsArea(theme, cardsData, cardsActions, openInstalled)
                    }
                }
            },
            footer = when {
                fullBleedOnboarding -> {
                    {
                        val hint = if (quick != null) R.string.quick_scan_hint else R.string.hint_onboarding_bar
                        GamepadHintBar(theme, stringResource(hint))
                    }
                }
                footerNeeded -> footerChrome
                else -> null
            },
        )
    }
}

/** Full-bleed first-run onboarding body extracted from [LibraryBrowserViewportShell]. */
@Composable
private fun LibraryBrowserOnboardingPane(
    theme: Theme,
    quick: QuickScan?,
    quickInProgress: Boolean,
    onOpenFolders: () -> Unit,
    onOpenEmulators: () -> Unit,
    onOpenSettings: (() -> Unit)?,
    openInstalled: @Composable () -> Unit,
) {
    val emptyScroll = rememberScrollState()
    Box(
        Modifier.fillMaxSize().fadeWhenMoreBelow(emptyScroll).verticalScroll(emptyScroll),
        contentAlignment = Alignment.Center,
    ) {
        Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Keep the primary folder action above optional shelf links on short displays.
            if (quick != null) {
                QuickScanActions(theme, quick, onOpenFolders) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        LocalOpenDeviceSetup.current?.let {
                            Action(stringResource(R.string.device_setup_title), theme, compact = true, action = it)
                        }
                        Action(stringResource(R.string.onboarding_step2_action), theme, compact = true,
                            action = onOpenEmulators)
                        onOpenSettings?.let {
                            Action(stringResource(R.string.onboarding_step3_action), theme, compact = true, action = it)
                        }
                    }
                }
            } else LibraryEmptyOnboarding(
                theme = theme,
                onOpenFolders = onOpenFolders,
                onOpenEmulators = onOpenEmulators,
                onOpenSettings = onOpenSettings,
            )
            if (!quickInProgress) openInstalled()
        }
    }
}

/** An empty ROM library does not imply there are no installed games. Keep setup and shelves in reach together. */
@Composable
private fun InstalledShelfLinks(
    theme: Theme,
    data: LibraryPlatformPanelData,
    actions: LibraryPlatformPanelActions,
    onSetup: (() -> Unit)?,
) {
    val ports = data.nativePortsCount?.takeIf { it > 0 && actions.onOpenNativePorts != null }
    val pc = data.pcSteamCount?.takeIf { it > 0 && actions.onOpenPcSteam != null }
    if (onSetup == null && ports == null && pc == null) return
    WrapRow(gap = 8.dp, lineGap = 6.dp) {
        if (onSetup != null) {
            Action(stringResource(R.string.device_setup_title), theme, compact = true, action = onSetup)
        }
        if (ports != null && actions.onOpenNativePorts != null) {
            Action(
                stringResource(R.string.inline_shelf_count, stringResource(R.string.native_ports_title),
                    data.numbers.format(ports)),
                theme, compact = true, action = actions.onOpenNativePorts,
            )
        }
        if (pc != null && actions.onOpenPcSteam != null) {
            Action(
                stringResource(R.string.inline_shelf_count, stringResource(R.string.shortcuts_title),
                    data.numbers.format(pc)),
                theme, compact = true, action = actions.onOpenPcSteam,
            )
        }
    }
}

/** Secondary modal overlays for [LibraryBrowser]: intro video, favorite jobs, capture history, narrow picker. */
@Composable
internal fun LibrarySecondaryModalsHost(
    theme: Theme,
    shelf: LibraryShelf,
    lifecycle: Lifecycle,
    intro: Uri?,
    onDismissIntro: () -> Unit,
    favoriteOpening: FavoriteJobsOpening?,
    captureOpening: CaptureHistoryOpening?,
    liveFavoriteAllowed: (FavoriteJobsOpening) -> Boolean,
    liveCaptureAllowed: (CaptureHistoryOpening) -> Boolean,
    onCloseFavorite: (FavoriteJobsOpening) -> Unit,
    onCloseCapture: (CaptureHistoryOpening) -> Unit,
    narrow: Boolean,
    picking: Boolean,
    pickerEpoch: PickerEpochToken,
    platformPanelData: LibraryPlatformPanelData,
    platformPanelActions: LibraryPlatformPanelActions,
    onDismissPicker: () -> Unit,
) {
    intro?.let { video ->
        Dialog(
            onDismissRequest = onDismissIntro,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) { PlatformIntroVideo(video, onDismissIntro) }
    }
    favoriteOpening?.let { opening ->
        FavoriteJobsPanel(
            theme, shelf, opening.token, opening.job,
            allowed = { liveStarted(lifecycle) && liveFavoriteAllowed(opening) },
            onClose = { onCloseFavorite(opening) },
        )
    }
    captureOpening?.let { opening ->
        CaptureHistoryPanel(
            theme, shelf, opening.owner.query, opening.token,
            allowed = { liveStarted(lifecycle) && liveCaptureAllowed(opening) },
            onClose = { onCloseCapture(opening) },
        )
    }
    if (narrow && picking) Dialog(
        onDismissRequest = onDismissPicker,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        key(pickerEpoch) {
            LibraryPlatformPanel(
                theme, platformPanelData, platformPanelActions,
                Modifier.fillMaxWidth().fillMaxHeight(PICKER_HEIGHT).padding(horizontal = 12.dp),
                    sheet = true, dismissSheet = onDismissPicker,
            )
        }
    }
}
