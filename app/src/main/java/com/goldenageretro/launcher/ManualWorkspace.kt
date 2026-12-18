/*
 * Goldenage Retro
 * Copyright © 2026 Doug Trier
 *
 * Licensed under the Apache License, Version 2.0.
 * See the LICENSE file in the project root for license information.
 * SPDX-License-Identifier: Apache-2.0
 */

package com.goldenageretro.launcher

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.goldenageretro.theme.ColorRole
import com.goldenageretro.theme.MetricRole
import com.goldenageretro.theme.Theme

/** Dual-pane Manual + inline Settings workspace (IMP-13.02/13.03, baseline 801). */
@Composable
internal fun ManualWorkspace(
    theme: Theme,
    openHomeSettings: () -> Boolean,
    reading: ManualReading,
    request: ManualTopicRequest?,
    onRequestTaken: (ManualTopicRequest) -> Unit,
    onClose: () -> Unit = {},
    resources: Boolean = false,
    onResources: (Boolean) -> Unit = {},
    openSection: (String) -> Unit,
) {
    var workspaceBarHeight by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val chrome = with(density) { workspaceBarHeight.toDp() } +
        theme.metric(MetricRole.GAP).dp + theme.metric(MetricRole.PADDING).dp * 2
    ManualPageFloor(theme, chrome) {
        // IMP-13.02/13.03: the workspace's own state, its two independent histories and Follow settings (kept).
        val context = LocalContext.current
        val follow = remember { ManualFollow(context) }
        val followOn = remember { follow.peek() }
        val followSelection = remember(context.applicationContext) { ManualFollowSelection.open(context) }
        val followView by followSelection.state.collectAsState()
        val state = rememberSaveable(saver = ManualWorkspaceState.saver(followOn)) { ManualWorkspaceState(followOn) }
        ManualRequestedInstructions(request, state.followRequest, onResources)
        BackHandler(enabled = state.active == WorkspacePane.SETTINGS && state.settingsRoute.isNotEmpty()) {
            state.back()
        }
        val selectBook: (Boolean) -> Unit = { selected ->
            state.active = WorkspacePane.MANUAL
            onResources(selected)
        }
        val dualScreen = LocalCompanionSurface.current?.display != null
        val deckBus = LocalThorDeckBus.current
        var dualSettingsOpen by rememberSaveable { mutableStateOf(false) }
        BackHandler(enabled = state.active == WorkspacePane.SETTINGS && state.settingsRoute.isEmpty()) {
            state.active = WorkspacePane.MANUAL
            if (dualScreen) dualSettingsOpen = false
        }
        var deckChapterRequest by remember { mutableStateOf<ManualTopicRequest?>(null) }
        var openTopicTitle by remember { mutableStateOf<String?>(null) }
        var resourceCategories by remember { mutableStateOf<List<ManualDeckEntry>>(emptyList()) }
        var activeResourceCategory by remember { mutableStateOf<String?>(null) }
        var resourceBreadcrumb by remember { mutableStateOf<String?>(null) }
        var resourceCategoryNonce by remember { mutableIntStateOf(0) }
        var deckCategoryRequest by remember { mutableStateOf<HelpResourceCategoryRequest?>(null) }
        if (dualScreen) {
            LaunchedEffect(state.active) {
                if (state.active == WorkspacePane.SETTINGS) dualSettingsOpen = true
            }
        }
        val linkedSection = if (!resources) ManualSettingLinks.section(state.openTopic) else null
        val linkedSettingLabel = linkedSection?.let { stringResource(ManualSettingLinks.label(it)) }
        val toggleDualSettings: () -> Unit = {
            val next = !dualSettingsOpen
            dualSettingsOpen = next
            state.active = if (next) WorkspacePane.SETTINGS else WorkspacePane.MANUAL
        }
        val openLinkedSetting: (() -> Unit)? = linkedSection?.let { target ->
            {
                dualSettingsOpen = true
                state.goTo(target)
            }
        }
        val curatedChapters = rememberManualCuratedChapters()
        var chaptersDialogOpen by rememberSaveable { mutableStateOf(false) }
        if (chaptersDialogOpen && !dualScreen) {
            ManualChaptersDialog(theme, curatedChapters, state.openTopic, onSelect = { id ->
                chaptersDialogOpen = false
                onResources(false)
                state.active = WorkspacePane.MANUAL
                deckChapterRequest = ManualTopicRequest(id)
            }, onClose = { chaptersDialogOpen = false })
        }
        // Build snapshot in composition so Compose tracks followView, resourceCategories, and activeResourceCategory.
        val manualDeckState = ThorManualDeckState(
            showingResources = resources,
            followSettings = followView.desired,
            followLoaded = followView.loaded,
            settingsPaneOpen = dualSettingsOpen,
            activeTopicId = state.openTopic,
            activeResourceCategory = activeResourceCategory,
            linkedSettingLabel = linkedSettingLabel,
            chapters = curatedChapters,
            resourceCategories = resourceCategories,
            onSelectBook = selectBook,
            onToggleFollow = {
                followSelection.toggle(followView.id, follow::save)?.let(state::followChanged)
            },
            onToggleSettingsPane = toggleDualSettings,
            onGoToLinkedSetting = openLinkedSetting,
            onJumpChapter = { id ->
                onResources(false)
                state.active = WorkspacePane.MANUAL
                deckChapterRequest = ManualTopicRequest(id)
            },
            onSelectResourceCategory = { catId ->
                onResources(true)
                state.active = WorkspacePane.MANUAL
                val nextNonce = resourceCategoryNonce + 1
                resourceCategoryNonce = nextNonce
                deckCategoryRequest = HelpResourceCategoryRequest(nextNonce, catId)
            },
            onClose = onClose,
        )
        SideEffect { deckBus?.manual = manualDeckState }
        DisposableEffect(deckBus) { onDispose { deckBus?.manual = null } }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val inlineBookActions = when {
                maxWidth < MANUAL_SPLIT_WIDTH -> false
                usesDirectManualToolbar(theme, maxWidth, density.fontScale) -> true
                else -> {
                    val safe = WindowInsets.safeDrawing
                    val height = LocalWindowInfo.current.containerSize.height
                    val usable = with(density) { (height - safe.getTop(this) - safe.getBottom(this)).toDp() }
                    val area = manualBookArea(theme, usable, rememberKeyboardShown())
                    inlinesManualBookActions(theme, maxWidth, area, density.fontScale)
                }
            }
            ManualWorkspaceBody(
                theme = theme, state = state, follow = follow, reading = reading, request = request,
                onRequestTaken = onRequestTaken, onClose = onClose, resources = resources, onResources = onResources,
                openHomeSettings = openHomeSettings, openSection = openSection, dualScreen = dualScreen,
                dualSettingsOpen = dualSettingsOpen, onSetDualSettingsOpen = { dualSettingsOpen = it },
                inlineBookActions = inlineBookActions, selectBook = selectBook, narrow = maxWidth < MANUAL_SPLIT_WIDTH,
                onWorkspaceBarHeight = { workspaceBarHeight = it },
                onOpenChaptersDialog = { chaptersDialogOpen = true },
                linkedSettingLabel = linkedSettingLabel, openLinkedSetting = openLinkedSetting,
                toggleDualSettings = toggleDualSettings, openTopicTitle = openTopicTitle,
                onOpenTopicTitle = { openTopicTitle = it }, resourceBreadcrumb = resourceBreadcrumb,
                deckCategoryRequest = deckCategoryRequest,
                onCategoriesLoaded = { resourceCategories = it },
                onActiveCategoryChanged = { catId, title ->
                    activeResourceCategory = catId; resourceBreadcrumb = title
                },
                deckChapterRequest = deckChapterRequest,
                onConsumeDeckChapter = { deckChapterRequest = null },
            )
        }
    }
}

@Composable
private fun ManualWorkspaceBody(
    theme: Theme,
    state: ManualWorkspaceState,
    follow: ManualFollow,
    reading: ManualReading,
    request: ManualTopicRequest?,
    onRequestTaken: (ManualTopicRequest) -> Unit,
    onClose: () -> Unit,
    resources: Boolean,
    onResources: (Boolean) -> Unit,
    openHomeSettings: () -> Boolean,
    openSection: (String) -> Unit,
    dualScreen: Boolean,
    dualSettingsOpen: Boolean,
    onSetDualSettingsOpen: (Boolean) -> Unit,
    inlineBookActions: Boolean,
    selectBook: (Boolean) -> Unit,
    narrow: Boolean,
    onWorkspaceBarHeight: (Int) -> Unit,
    onOpenChaptersDialog: () -> Unit,
    linkedSettingLabel: String?,
    openLinkedSetting: (() -> Unit)?,
    toggleDualSettings: () -> Unit,
    openTopicTitle: String?,
    onOpenTopicTitle: (String?) -> Unit,
    resourceBreadcrumb: String?,
    deckCategoryRequest: HelpResourceCategoryRequest?,
    onCategoriesLoaded: (List<ManualDeckEntry>) -> Unit,
    onActiveCategoryChanged: (String?, String?) -> Unit,
    deckChapterRequest: ManualTopicRequest?,
    onConsumeDeckChapter: () -> Unit,
) {
    // On a narrow screen the stacked controls can obscure even the search box. Keep every viewport
    // and the field mounted. Neither the query nor the height that the controls themselves change gates this.
    var searchTyping by remember(reading) { mutableStateOf(false) }
    var resourceHeaderSearch by remember { mutableStateOf<HelpResourceHeaderSearch?>(null) }
    // A landscape phone can fit two columns but lose most of its height to the IME.
    val short = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() < 430.dp }
    val compactInput = (narrow || short) && !resources && state.active == WorkspacePane.MANUAL &&
        searchTyping && rememberKeyboardShown()
    ManualViewport945(
        theme, "workspace", state.active,
        Modifier.fillMaxSize().onPreviewKeyEvent { event ->
            if (event.nativeKeyEvent.action != KeyEvent.ACTION_UP) return@onPreviewKeyEvent false
            when (event.nativeKeyEvent.keyCode) {
                KeyEvent.KEYCODE_BUTTON_L1 -> { state.active = WorkspacePane.MANUAL; true }
                KeyEvent.KEYCODE_BUTTON_R1 -> {
                    if (dualScreen) onSetDualSettingsOpen(true)
                    state.active = WorkspacePane.SETTINGS
                    true
                }
                else -> false
            }
        },
        spaceAfterHeader = !compactInput,
        header = {
            Box(Modifier.onSizeChanged { onWorkspaceBarHeight(it.height) }) {
                ManualWorkspaceBar(
                    theme, state, followSaved = follow::save, showTopicActions = !resources,
                    bookActions = {
                        if (inlineBookActions) ManualBookActions(theme, resources, selectBook)
                        if (!dualScreen && !resources) {
                            Action(
                                stringResource(R.string.manual_chapters_button), theme,
                                compact = true, action = onOpenChaptersDialog,
                            )
                        }
                    },
                    onClose = onClose, statusOnly = dualScreen || compactInput, glassStrip = !dualScreen,
                )
            }
        },
    ) {
        Box(Modifier.fillMaxSize()) {
            ManualWorkspacePanels(
                theme,
                manual = { onInputActive ->
                    ManualGlassCard(theme, Modifier.fillMaxSize()) {
                        if (dualScreen && !compactInput) {
                            ManualDualScreenHeader(
                                theme = theme, resources = resources, resourceBreadcrumb = resourceBreadcrumb,
                                openTopicTitle = openTopicTitle, linkedSettingLabel = linkedSettingLabel,
                                openLinkedSetting = openLinkedSetting, state = state,
                                dualSettingsOpen = dualSettingsOpen, toggleDualSettings = toggleDualSettings,
                                resourceSearch = if (resources) resourceHeaderSearch else null,
                            )
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            ManualBookSection(
                                theme, resources, onResources, state.active == WorkspacePane.MANUAL,
                                onActive = { state.active = WorkspacePane.MANUAL }, onInputActive = onInputActive,
                                showHeader = !dualScreen && !inlineBookActions, embedded = true,
                                compactInput = compactInput,
                                categoryRequest = deckCategoryRequest, onCategoriesLoaded = onCategoriesLoaded,
                                onActiveCategoryChanged = onActiveCategoryChanged,
                                inlineHeaderSearch = dualScreen,
                                onHeaderSearchChanged = { next ->
                                    if (resourceHeaderSearch !== next) resourceHeaderSearch = next
                                },
                            ) {
                                val horizPad = if (dualScreen) 24.dp else 18.dp
                                Column(
                                    Modifier.fillMaxSize().manualReading(reading)
                                        .padding(horizontal = horizPad, vertical = 14.dp),
                                ) {
                                    ManualPanel(
                                        theme, reading, deckChapterRequest ?: request ?: state.followRequest,
                                        { taken ->
                                            if (deckChapterRequest === taken) onConsumeDeckChapter()
                                            else if (state.followRequest === taken) state.followRequest = null
                                            else onRequestTaken(taken)
                                        },
                                        embedded = true, onOpenTopicTitle = onOpenTopicTitle,
                                        onTyping = { searchTyping = it },
                                    ) { state.openTopic = it }
                                }
                            }
                        }
                        if (!dualScreen && !compactInput) {
                            GamepadHintBar(
                                theme, stringResource(R.string.hint_manual_bar),
                                Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                },
                settings = {
                    val section = state.section
                    ManualSettingsViewport(theme, section, { state.back() }, glassFrame = true) {
                        if (section.isEmpty()) {
                            ManualWorkspaceSettingsPanel(theme, openHomeSettings, onSection = { chosen ->
                                if (chosen in ManualSettingLinks.IN_PLACE) state.opened(chosen)
                                else openSection(chosen)
                            })
                        } else {
                            ManualContextHelpHost(theme, state) {
                                WorkspaceSection(theme, section, openHomeSettings) { next -> state.opened(next) }
                            }
                        }
                    }
                },
                active = state.active, onActive = { state.active = it },
                dualScreen = dualScreen, showSettingsPane = !dualScreen || dualSettingsOpen,
                hidePaneSwitch = compactInput,
            )
        }
    }
}

@Composable
private fun ManualDualScreenHeader(
    theme: Theme,
    resources: Boolean,
    resourceBreadcrumb: String?,
    openTopicTitle: String?,
    linkedSettingLabel: String?,
    openLinkedSetting: (() -> Unit)?,
    state: ManualWorkspaceState,
    dualSettingsOpen: Boolean,
    toggleDualSettings: () -> Unit,
    resourceSearch: HelpResourceHeaderSearch? = null,
) {
    val badgeLabel = stringResource(if (resources) R.string.manual_badge_resources else R.string.manual_badge_guide)
    val breadcrumb = if (resources) resourceBreadcrumb ?: stringResource(R.string.help_resources)
    else openTopicTitle ?: stringResource(R.string.help_instructions)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ManualGlassBadge(theme, badgeLabel, accent = resources)
        if (resourceSearch != null) {
            Box(Modifier.widthIn(max = 180.dp)) {
                Copy(breadcrumb, theme, MetricRole.CAPTION, ColorRole.MUTED, weight = 600, maxLines = 1)
            }
            SearchBand(
                theme = theme,
                query = resourceSearch.query,
                status = resourceSearch.status,
                reading = resourceSearch.reading,
                onQuery = resourceSearch.onQuery,
                onClear = resourceSearch.onClear,
                label = R.string.help_resources_search,
                hint = R.string.help_resources_search_hint,
                modifier = Modifier.weight(1f),
                onTyping = resourceSearch.onTyping,
            )
        } else {
            Box(Modifier.weight(1f)) {
                Copy(breadcrumb, theme, MetricRole.CAPTION, ColorRole.MUTED, weight = 600, maxLines = 1)
            }
        }
        if (linkedSettingLabel != null && openLinkedSetting != null) {
            ManualGlassChip(
                theme, stringResource(R.string.manual_open_setting, linkedSettingLabel), accent = true,
                onClick = openLinkedSetting,
            )
        }
        if (!resources && state.fromGoTo && state.active == WorkspacePane.SETTINGS) {
            ManualGlassChip(theme, stringResource(R.string.deck_return)) { state.returnToInstructions() }
        }
        ManualGlassChip(
            theme,
            stringResource(if (dualSettingsOpen) R.string.manual_hide_settings else R.string.manual_split_settings),
            selected = dualSettingsOpen, onClick = toggleDualSettings,
        )
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(theme.ink(ColorRole.FOCUS).copy(alpha = 0.22f)))
}
